#define _GNU_SOURCE
#include "install.h"

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <unistd.h>

#include "addon.h"
#include "biosboot.h"
#include "bootmenu.h"
#include "carry.h"
#include "disks.h"
#include "efiboot.h"
#include "efifiles.h"
#include "grubcfg.h"
#include "layout.h"
#include "treecopy.h"
#include "util.h"

#define DATA_WEIGHT (64ULL << 20)
#define BOOT_WEIGHT (16ULL << 20)
#define BIOS_DIR "pc-grub"
#define BOOT_DESCRIPTION "LineageOS"
/* shim starts our signed GRUB with Secure Boot on or off; older installs pointed at GRUB itself. */
#define EFI_LOADER "\\EFI\\LineageOS\\shimx64.efi"
#define OLD_EFI_LOADER "\\EFI\\LineageOS\\grubx64.efi"
/* 32-bit UEFI (#762) starts our GRUB for i386-efi itself: there is no 32-bit shim (efifiles.h). */
#define EFI_IA32_LOADER "\\EFI\\LineageOS\\" EFI_IA32_GRUB
static const char *const EFI_LOADERS[] = { EFI_LOADER, EFI_IA32_LOADER };

struct run {
	const struct install_job *job;
	install_progress progress;
	void *ctx;
	char target[PATH_MAX / 4], folder[PATH_MAX / 2], esp[PATH_MAX / 4], image[PATH_MAX / 4];
	int target_mounted, esp_mounted, image_mounted, rotated;
	int had_system;  /* an update: the kernel and initrd it replaces stay as kernel.old, initrd.old.img */
	int kept_kernel; /* this run moved them there */
	char removed_id[64]; /* uninstall: the id read from the folder */
	struct machine_scan scan;
	unsigned long long total, done_before, step_weight, step_total, step_done;
	const char *step;
	int percent;
};

/* ---- progress ------------------------------------------------------------------------- */

static void report(struct run *r)
{
	unsigned long long step_part = r->step_total ? r->step_weight * r->step_done / r->step_total : 0;
	int percent = (int)((r->done_before + step_part) * 100 / r->total);
	if (percent == r->percent)
		return;
	r->percent = percent;
	r->progress(r->ctx, r->step, percent);
}

static void on_bytes(void *ctx, unsigned long long bytes)
{
	struct run *r = ctx;
	r->step_done += bytes;
	r->step_done = r->step_done < r->step_total ? r->step_done : r->step_total;
	report(r);
}

/* ---- paths ---------------------------------------------------------------------------- */

static void build_in(char *out, size_t cap, const char *dir, const char *name) { snprintf(out, cap, "%s/%s", dir, name); }

static const char *in_folder(const struct run *r, const char *name)
{
	static char out[4][PATH_MAX];
	static int next;
	char *p = out[next++ % 4];
	build_in(p, PATH_MAX, r->folder, name);
	return p;
}

static const char *in_source(const struct run *r, const char *name)
{
	static char out[4][PATH_MAX];
	static int next;
	char *p = out[next++ % 4];
	build_in(p, PATH_MAX, r->job->src->dir, name);
	return p;
}

static void build_device(char *out, size_t cap, const struct run *r, const char *name)
{
	snprintf(out, cap, "%s/%s", r->job->env->dev_dir, name);
}

/* ---- install state -------------------------------------------------------------------- */

static int exists(const char *path)
{
	struct stat st;
	return !lstat(path, &st);
}

static unsigned long long measure_path(const char *path)
{
	struct stat st;
	return lstat(path, &st) ? 0 : S_ISDIR(st.st_mode) ? measure_tree(path) : (unsigned long long)st.st_size;
}

static int is_id_file(const char *name)
{
	size_t n = strlen(name);
	return !strncmp(name, "install-", 8) && n > 11 && !strcmp(name + n - 3, ".id");
}

void read_install_state(const char *dir, struct install_state *out)
{
	char a[PATH_MAX], b[PATH_MAX];
	build_in(a, sizeof a, dir, "system.img");
	build_in(b, sizeof b, dir, "system");
	out->has_system = exists(a) || exists(b);
	build_in(a, sizeof a, dir, "data.img");
	build_in(b, sizeof b, dir, "userdata");
	out->has_data = exists(a) || exists(b);
	build_in(a, sizeof a, dir, "system.old.img");
	build_in(b, sizeof b, dir, "system.old");
	out->old_system_bytes = measure_path(a) + measure_path(b);
	build_in(a, sizeof a, dir, "system.img");
	out->is_image = exists(a);
	out->id[0] = 0;
	DIR *d = opendir(dir);
	for (struct dirent *e; d && (e = readdir(d));)
		if (is_id_file(e->d_name) && strlen(e->d_name) - 11 < sizeof out->id)
			snprintf(out->id, sizeof out->id, "%.*s", (int)strlen(e->d_name) - 11, e->d_name + 8);
	if (d)
		closedir(d);
}

/* ---- steps ---------------------------------------------------------------------------- */

static int mount_at(struct run *r, const char *name, const char *dir, const char *fs, int *mounted)
{
	char dev[PATH_MAX];
	build_device(dev, sizeof dev, r, name);
	make_dirs(dir, 0700);
	*mounted = !r->job->ops->mount(r->job->env, dev, dir, find_mount_type(fs), 0);
	return *mounted ? 0 : -1;
}

static unsigned long long read_free_bytes(const char *dir, unsigned long long *cluster)
{
	struct statvfs st;
	if (statvfs(dir, &st))
		return 0;
	*cluster = st.f_frsize;
	return (unsigned long long)st.f_bavail * st.f_frsize;
}

static int is_ia32(const struct run *r) { return is_efi_ia32(r->job->env->sysfs); }

/* A boot partition without room for our loaders (a full 100 MB Windows ESP, #574) stops the install here, before
 * anything is copied. One that does not mount now is left to the boot step, as before. */
static const char *check_esp_room(struct run *r)
{
	const struct partition *esp = r->job->esp;
	char dev[PATH_MAX];
	unsigned long long cluster = 0;
	if (!r->job->is_uefi || !esp)
		return NULL;
	build_device(dev, sizeof dev, r, esp->name);
	make_dirs(r->esp, 0700);
	if (r->job->ops->mount(r->job->env, dev, r->esp, find_mount_type(esp->fs), 1)) {
		log_line("boot partition %s does not mount to check its room: %s", esp->name, strerror(errno));
		return NULL;
	}
	unsigned long long free = read_free_bytes(r->esp, &cluster);
	unsigned long long need = find_efi_need(r->job->src->dir, r->esp, is_fallback_free(r->esp), cluster) +
				  (is_ia32(r) ? find_ia32_need(r->job->src->dir, r->esp, is_ia32_fallback_free(r->esp), cluster) : 0);
	r->job->ops->umount(r->job->env, r->esp);
	return cluster && free < need ? "esp_full" : NULL;
}

/* What the system being replaced had on top: patches for its build and an update staged for it. */
static const char *step_prepare(struct run *r)
{
	const char *esp_error = check_esp_room(r);
	if (esp_error)
		return esp_error;
	if (mount_at(r, r->job->target->name, r->target, r->job->target->fs, &r->target_mounted))
		return find_mount_error(r->job->target->fs);
	if (make_dirs(r->folder, 0755))
		return "io_error";
	r->had_system = exists(in_folder(r, "system.img")) || exists(in_folder(r, "system"));
	return remove_staged_update(r->folder) || remove_patches(r->folder) ? "io_error" : NULL;
}

/* Writes name.tmp then renames it, so a cut-off copy never looks like a finished one. */
static int copy_into_folder(struct run *r, const char *name)
{
	char tmp[PATH_MAX];
	snprintf(tmp, sizeof tmp, "%s.tmp", in_folder(r, name));
	if (copy_file(in_source(r, name), tmp, on_bytes, r)) {
		remove_tree(tmp);
		return -1;
	}
	return rename(tmp, in_folder(r, name));
}

static int copy_to_tmp(struct run *r, const char *name)
{
	char tmp[PATH_MAX];
	snprintf(tmp, sizeof tmp, "%s.tmp", in_folder(r, name));
	if (!copy_file(in_source(r, name), tmp, on_bytes, r))
		return 0;
	remove_tree(tmp);
	return -1;
}

/* An update keeps the kernel and initrd it replaces for the previous system; an install drops stale ones. */
static int swap_in_kernel(struct run *r)
{
	const char *kernel_old = r->had_system ? KERNEL_OLD : NULL, *initrd_old = r->had_system ? INITRD_OLD : NULL;
	if (!r->had_system && (remove_tree(in_folder(r, KERNEL_OLD)) || remove_tree(in_folder(r, INITRD_OLD))))
		return -1;
	r->kept_kernel = r->had_system;
	return swap_in_file(r->folder, KERNEL_FILE, kernel_old) || swap_in_file(r->folder, INITRD_FILE, initrd_old);
}

static const char *step_kernel(struct run *r)
{
	return copy_to_tmp(r, KERNEL_FILE) || copy_to_tmp(r, INITRD_FILE) || swap_in_kernel(r) ||
	       copy_into_folder(r, UPDATE_KEY) ? "copy_failed" : NULL;
}

/* ---- system: rotate, write, roll back ------------------------------------------------- */

static const char *const SYSTEM_NAMES[][2] = { { "system.img", "system.old.img" }, { "system", "system.old" } };

static int rotate_system(struct run *r)
{
	for (size_t i = 0; i < 2; i++)
		if (remove_tree(in_folder(r, SYSTEM_NAMES[i][1])))
			return -1;
	for (size_t i = 0; i < 2; i++)
		if (exists(in_folder(r, SYSTEM_NAMES[i][0])) && rename(in_folder(r, SYSTEM_NAMES[i][0]), in_folder(r, SYSTEM_NAMES[i][1])))
			return -1;
	r->rotated = 1;
	return 0;
}

/* The previous system goes back with its own kernel and initrd. */
static void restore_system(struct run *r)
{
	for (size_t i = 0; i < 2; i++)
		remove_tree(in_folder(r, SYSTEM_NAMES[i][0]));
	for (size_t i = 0; r->rotated && i < 2; i++)
		if (exists(in_folder(r, SYSTEM_NAMES[i][1])))
			rename(in_folder(r, SYSTEM_NAMES[i][1]), in_folder(r, SYSTEM_NAMES[i][0]));
	if (r->kept_kernel) {
		restore_old_file(r->folder, KERNEL_FILE, KERNEL_OLD);
		restore_old_file(r->folder, INITRD_FILE, INITRD_OLD);
	}
}

static int write_system_image(struct run *r) { return copy_into_folder(r, "system.img"); }

static int mount_system_image(struct run *r)
{
	make_dirs(r->image, 0700);
	r->image_mounted = !r->job->ops->mount_image(r->job->env, in_source(r, "system.img"), r->image);
	return r->image_mounted ? 0 : -1;
}

static int write_system_folder(struct run *r)
{
	char tmp[PATH_MAX];
	snprintf(tmp, sizeof tmp, "%s.tmp", in_folder(r, "system"));
	if (mount_system_image(r))
		return -1;
	r->step_total = measure_tree(r->image);
	remove_tree(tmp);
	int failed = copy_tree(r->image, tmp, on_bytes, r) || rename(tmp, in_folder(r, "system"));
	r->job->ops->umount(r->job->env, r->image);
	r->image_mounted = 0;
	if (failed)
		remove_tree(tmp);
	return failed ? -1 : 0;
}

static const struct {
	const char *form;
	int (*write)(struct run *);
} SYSTEM_WRITERS[] = { { "image", write_system_image }, { "folder", write_system_folder } };

static int write_system(struct run *r)
{
	for (size_t i = 0; i < sizeof SYSTEM_WRITERS / sizeof *SYSTEM_WRITERS; i++)
		if (!strcmp(SYSTEM_WRITERS[i].form, r->job->req.system_form))
			return SYSTEM_WRITERS[i].write(r);
	return -1;
}

static const char *step_system(struct run *r)
{
	if (rotate_system(r))
		return "io_error";
	if (!write_system(r))
		return NULL;
	restore_system(r);
	return "copy_failed";
}

/* ---- the add-on chosen with the install ------------------------------------------------- */

/* It never fails the install: the system then starts without it, as the live one did, and the first start setup or
 * System updates > Add-ons can add it. The app tells the person (the reply's addon= field). */
static const char *step_addon(struct run *r)
{
	const struct install_job *job = r->job;
	struct addon_stage st = { 0 };
	if (!job->addon)
		return NULL;
	const char *error = stage_addon(r->folder, job->addon, on_bytes, r, &st);
	error = error ? error : commit_addon(&st);
	if (error && st.is_staged)
		drop_addon(&st);
	if (error)
		log_line("the add-on %s was not added: %s", job->addon->name, error);
	snprintf(job->addon_result, ADDON_RESULT_MAX, "%s", error ? error : "added");
	return NULL;
}

/* ---- data ----------------------------------------------------------------------------- */

static int write_data_image(struct run *r)
{
	char tmp[PATH_MAX];
	snprintf(tmp, sizeof tmp, "%s.tmp", in_folder(r, "data.img"));
	int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
	int failed = fd < 0 || ftruncate(fd, (off_t)r->job->req.data_size);
	if (fd >= 0)
		close(fd);
	failed = failed || r->job->ops->make_ext4(r->job->env, tmp) || rename(tmp, in_folder(r, "data.img"));
	if (failed)
		remove_tree(tmp);
	return failed ? -1 : 0;
}

/* Android installs apps with fs-verity (Play updates with a v4 signature need it), and ext4 offers it only when the
 * partition has the verity feature; the data image the installer makes has it. A userdata/ folder on an ext4 made
 * without it gets it here, and the encrypt feature too when the person asked for encrypted data (it holds encrypted
 * files only on ext4 with the feature, #186). The features are switched on with the partition unmounted (tune2fs
 * writes the superblock the kernel keeps in memory while it is mounted), then the partition is mounted again for the
 * steps that follow. Without verity a failure is not fatal (the system then installs apps without fs-verity, #311); without encrypt it
 * is, as encrypted data cannot be made. */
static int enable_folder_features(struct run *r)
{
	char dev[PATH_MAX];
	build_device(dev, sizeof dev, r, r->job->target->name);
	if (r->job->ops->umount(r->job->env, r->target))
		return -1;
	r->target_mounted = 0;
	const char *features = r->job->req.encrypt ? "verity,encrypt" : "verity";
	int failed = r->job->ops->enable_features(r->job->env, dev, features);
	if (failed)
		log_line("could not turn on the ext4 features of the partition");
	int remount_failed = mount_at(r, r->job->target->name, r->target, r->job->target->fs, &r->target_mounted);
	return remount_failed || (failed && r->job->req.encrypt) ? -1 : 0;
}

/* Android's init gives /data its owner and label on boot. */
static int write_data_folder(struct run *r)
{
	const char *dir = in_folder(r, "userdata");
	if (mkdir(dir, 0771) || chmod(dir, 0771))
		return -1;
	return strcmp(r->job->target->fs, "ext4") ? 0 : enable_folder_features(r);
}

static int keep_data(struct run *r)
{
	(void)r;
	return 0;
}

static const struct {
	const char *form;
	int (*write)(struct run *);
} DATA_WRITERS[] = { { "image", write_data_image }, { "folder", write_data_folder }, { "keep", keep_data } };

static int is_encryptable_data(const struct run *r)
{
	return !strcmp(r->job->req.data_form, "image") ||
	       (!strcmp(r->job->req.data_form, "folder") && !strcmp(r->job->target->fs, "ext4"));
}

/* The person's choice to encrypt new data: pc-init exposes metadata/ as /metadata and pc-crypto.sh reads the marker
 * there. Without it new data stays unencrypted; data already encrypted stays so either way. */
static int write_encrypt_marker(struct run *r)
{
	const char *dir = in_folder(r, "metadata");
	char marker[PATH_MAX];
	snprintf(marker, sizeof marker, "%s/%s", dir, ENCRYPT_MARKER);
	/* The data image is made to hold encrypted files and an ext4 partition is given the feature (write_data_folder); any other file
	 * system cannot, so a marker left by an earlier install is removed for it. */
	if (!r->job->req.encrypt || !is_encryptable_data(r))
		return unlink(marker) && errno != ENOENT ? -1 : 0;
	/* pc-installd runs with init's umask 077: without the chmod the folder was 0700, closed to aconfigd (#275). */
	if ((mkdir(dir, 0755) && errno != EEXIST) || chmod(dir, 0755))
		return -1;
	int fd = open(marker, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
	if (fd < 0)
		return -1;
	return close(fd);
}

/* An update keeps its data, so its marker (or the lack of one) is not touched. */
static int write_data_marker(struct run *r)
{
	return !strcmp(r->job->req.data_form, "keep") ? 0 : write_encrypt_marker(r);
}

/* The new data holds the session's settings: a data image is mounted read-write for it, a folder is written as it is.
 * Existing data (an update) is never written. */
static int write_carry_data(struct run *r)
{
	const struct sys_ops *ops = r->job->ops;
	const char *form = r->job->req.data_form;
	if (!strcmp(form, "folder"))
		return save_carry_files(in_folder(r, "userdata"), r->job->req.carry, LIVE_WIFI_STORE);
	if (!ops->mount_image_rw)
		return -1;
	make_dirs(r->image, 0700);
	if (ops->mount_image_rw(r->job->env, in_folder(r, "data.img"), r->image))
		return -1;
	r->image_mounted = 1;
	int failed = save_carry_files(r->image, r->job->req.carry, LIVE_WIFI_STORE);
	ops->umount(r->job->env, r->image);
	r->image_mounted = 0;
	return failed;
}

/* Never fails the install: without the settings the first start asks the person as usual. */
static void apply_carry(struct run *r)
{
	if (!r->job->req.keep_settings || !strcmp(r->job->req.data_form, "keep"))
		return;
	if (write_carry_data(r))
		log_line("the session's settings were not kept");
}

/* /metadata on FAT, exFAT and NTFS: an ext4 image in the folder, as the data is. Those keep no owners (FAT, exFAT) or no
 * SELinux labels (NTFS), and Android's init gives /metadata's folders both: on exFAT the chown of /metadata/aconfig
 * failed and the system never finished starting (#410). Made for an install and for an update that has none; pc-init
 * (device/pc/pc_x86_64) makes it too, and binds the folder's metadata/ (boot logs, firmware) into it. */
#define METADATA_IMAGE "metadata.img"
#define METADATA_IMAGE_SIZE (64ULL << 20)

static const char *const METADATA_IMAGE_FS[] = { "vfat", "exfat", "ntfs" };

static int needs_metadata_image(const struct run *r)
{
	for (size_t i = 0; i < sizeof METADATA_IMAGE_FS / sizeof *METADATA_IMAGE_FS; i++)
		if (!strcmp(METADATA_IMAGE_FS[i], r->job->target->fs))
			return !exists(in_folder(r, METADATA_IMAGE));
	return 0;
}

static int write_metadata_image(struct run *r)
{
	if (!needs_metadata_image(r))
		return 0;
	char tmp[PATH_MAX];
	snprintf(tmp, sizeof tmp, "%s.tmp", in_folder(r, METADATA_IMAGE));
	int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
	int failed = fd < 0 || ftruncate(fd, (off_t)METADATA_IMAGE_SIZE);
	if (fd >= 0)
		close(fd);
	failed = failed || r->job->ops->make_ext4(r->job->env, tmp) || rename(tmp, in_folder(r, METADATA_IMAGE));
	if (failed)
		remove_tree(tmp);
	return failed ? -1 : 0;
}

/* pc-init's bootloader message (misc.img, device/pc/pc_x86_64 README "Factory reset"): Erase all data leaves a wipe for
 * the next boot there. It belongs to the data it was asked for, so new data starts without the old system's message;
 * kept data keeps it. pc-init makes the file again on the next boot. */
#define MISC_IMAGE "misc.img"

static int drop_misc_message(struct run *r)
{
	return !strcmp(r->job->req.data_form, "keep") ? 0 : remove_tree(in_folder(r, MISC_IMAGE));
}

static const char *step_data(struct run *r)
{
	for (size_t i = 0; i < sizeof DATA_WRITERS / sizeof *DATA_WRITERS; i++) {
		if (strcmp(DATA_WRITERS[i].form, r->job->req.data_form))
			continue;
		if (DATA_WRITERS[i].write(r) || write_metadata_image(r) || write_data_marker(r) || drop_misc_message(r))
			return "data_failed";
		apply_carry(r);
		return NULL;
	}
	return "bad_request";
}

/* ---- boot: id file, GRUB on the ESP, UEFI entry --------------------------------------- */


static int save_id_file(struct run *r)
{
	DIR *d = opendir(r->folder);
	for (struct dirent *e; d && (e = readdir(d));)
		if (is_id_file(e->d_name))
			unlink(in_folder(r, e->d_name));
	if (d)
		closedir(d);
	char name[PATH_MAX], path[PATH_MAX * 2];
	build_id_file(name, sizeof name, r->job->req.folder, r->job->id);
	snprintf(path, sizeof path, "%s/%s", r->target, name);
	int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
	int failed = fd < 0 || dprintf(fd, "%s\n", r->job->id) < 0;
	return (fd >= 0 && close(fd)) || failed ? -1 : 0;
}

/* Our entry goes into every GRUB menu on the computer. An update over an installed system keeps the old one as the
 * previous system: GRUB counts the starts of the new one (the start check, grubcfg.h). */
static int save_menu_entries(struct run *r)
{
	if (apply_install_entry(r->job->env, r->job->ops, &r->scan, r->job->target, r->job->req.folder, r->folder,
				r->job->id))
		return -1;
	if (r->had_system)
		apply_install_tries(r->job->env, r->job->ops, &r->scan, r->job->id, TRIES_ARMED);
	return 0;
}

/* ---- UEFI: shim and GRUB in EFI/LineageOS on the ESP, and a boot entry ----------------- */

static int save_boot_entry(struct run *r)
{
	struct part_table t;
	struct efi_disk_location loc;
	uint8_t option[1024], old[1024];
	uint16_t number;
	if (r->job->ops->mount_efivars(r->job->env))
		return -1;
	if (read_part_table(r->job->env, r->job->esp->disk, &t) || find_efi_location(&t, r->job->esp->number, &loc))
		return -1;
	size_t n = build_load_option(option, sizeof option, BOOT_DESCRIPTION, &loc, EFI_LOADERS[is_ia32(r)]);
	size_t old_n = build_load_option(old, sizeof old, BOOT_DESCRIPTION, &loc, OLD_EFI_LOADER);
	if (!n || !old_n || remove_boot_option(r->job->env->efivars, old, old_n) < 0)
		return -1;
	return apply_boot_entry(r->job->env->efivars, option, n, &number) ? -1 : 0;
}

/* Firmware that ignores boot entries starts EFI/BOOT/BOOTX64.EFI (BOOTIA32.EFI on 32-bit UEFI); we fill it only when
 * free or ours. */
static int save_esp_loaders(struct run *r)
{
	int is_free = is_fallback_free(r->esp), is_ia32_free = is_ia32_fallback_free(r->esp);
	if (save_efi_files(r->job->src->dir, r->esp) || (is_free && save_fallback_files(r->job->src->dir, r->esp)))
		return -1;
	return is_ia32(r) ? save_ia32_files(r->job->src->dir, r->esp, is_ia32_free) : 0;
}

/* Less than this left after a copy that failed: it ran out of room. */
#define ESP_FULL_BYTES (1ull << 20)

static const char *find_esp_error(struct run *r, int error)
{
	unsigned long long cluster = 0;
	unsigned long long free = r->esp_mounted ? read_free_bytes(r->esp, &cluster) : 0;
	log_line("boot partition %s (%s, disk %s): %s failed: %s, %llu bytes free", r->job->esp->name, r->job->esp->fs,
		 r->job->esp->disk, r->esp_mounted ? "copying the loaders" : "mounting it", strerror(error), free);
	return cluster && free < ESP_FULL_BYTES ? "esp_full" : "esp_failed";
}

static const char *setup_efi_boot(struct run *r)
{
	const struct partition *esp = r->job->esp;
	log_line("boot partition %s on disk %s, install on disk %s", esp->name, esp->disk, r->job->target->disk);
	if (mount_at(r, esp->name, r->esp, esp->fs, &r->esp_mounted) || save_esp_loaders(r))
		return find_esp_error(r, errno);
	if (save_boot_entry(r))
		return "efi_failed";
	add_menu_place(&r->scan, esp, 1);
	return NULL;
}

/* ---- BIOS: core.img before the first partition, boot.img in sector 0 ------------------ */

static int find_core_start(struct run *r, uint64_t *start)
{
	const struct partition *target = r->job->target;
	struct part_table t;
	uint64_t sectors = (r->job->src->sizes.core + 511) / 512;
	return read_part_table(r->job->env, target->disk, &t) ||
	       find_core_place(&t, read_block_size(r->job->env, target->disk), sectors, start);
}

static int save_bios_loader(struct run *r, uint64_t start)
{
	const struct partition *target = r->job->target;
	char dir[PATH_MAX], modules[PATH_MAX * 2], disk[PATH_MAX], backup[PATH_MAX * 2];
	build_in(dir, sizeof dir, r->target, BIOS_DIR);
	snprintf(modules, sizeof modules, "%s/i386-pc", dir);
	snprintf(backup, sizeof backup, "%s/mbr-%s.bak", dir, target->disk);
	build_device(disk, sizeof disk, r, target->disk);
	if (make_dirs(modules, 0755) || copy_flat_dir(in_source(r, "grub-pc/i386-pc"), modules))
		return -1;
	return write_bios_boot(disk, in_source(r, "grub-pc/boot.img"), in_source(r, "grub-pc/core.img"), start, backup);
}

static const char *setup_bios_boot(struct run *r)
{
	uint64_t start = 0;
	if (find_core_start(r, &start))
		return "no_boot_room";
	if (save_bios_loader(r, start))
		return "boot_failed";
	add_menu_place(&r->scan, r->job->target, 0);
	return NULL;
}

/* ---- UEFI and BIOS: GRUB for BIOS next to the UEFI one (#237) --------------------------- */

/* Firmware that lists the UEFI entry but cannot read the disk in UEFI (SATA in ATA mode) starts the same install in
 * Legacy mode. Only where nothing else is in the way; any doubt leaves the disk's first sectors as they are. */
struct bios_check {
	struct part_table t;
	uint8_t sector[512], boot[512];
	uint64_t start;
};

static void build_bios_dir(const struct run *r, char *out, size_t cap) { build_in(out, cap, r->target, BIOS_DIR); }

/* The kernel will not mount the target read-only for a scan while it is mounted here, so its menu comes from here. */
static void add_target_bios_menu(struct run *r)
{
	char dir[PATH_MAX];
	build_bios_dir(r, dir, sizeof dir);
	if (r->target_mounted && is_dir(dir))
		add_menu_place(&r->scan, r->job->target, 0);
}

/* GRUB's code in the first sector is ours when one of our BIOS menus is on that disk. */
static int has_our_bios_menu(struct run *r)
{
	char dir[PATH_MAX];
	build_bios_dir(r, dir, sizeof dir);
	for (int i = 0; i < r->scan.place_count; i++)
		if (!r->scan.places[i].is_efi && !strcmp(r->scan.places[i].part->disk, r->job->target->disk))
			return 1;
	return is_dir(dir);
}

static int is_on_removable_disk(struct run *r, struct bios_check *c)
{
	(void)c;
	return is_removable_disk(r->job->env, r->job->target->disk);
}

static int is_not_gpt(struct run *r, struct bios_check *c)
{
	(void)r;
	return !c->t.is_gpt;
}

static int has_foreign_boot_code(struct run *r, struct bios_check *c)
{
	enum boot_code code = read_boot_code(c->sector, c->boot);
	return code == BOOT_CODE_OTHER || (code == BOOT_CODE_GRUB && !has_our_bios_menu(r));
}

/* Our own GRUB goes back where it is; otherwise the gap only while nothing is written in it. */
static int has_no_core_place(struct run *r, struct bios_check *c)
{
	const char *name = r->job->target->disk;
	char disk[PATH_MAX];
	unsigned lbs = read_block_size(r->job->env, name);
	uint64_t sectors = (r->job->src->sizes.core + 511) / 512;
	build_device(disk, sizeof disk, r, name);
	return read_boot_code(c->sector, c->boot) == BOOT_CODE_GRUB ? find_core_place(&c->t, lbs, sectors, &c->start) != 0
		: find_unused_core_place(disk, &c->t, lbs, sectors, &c->start) != 0;
}

static const struct {
	const char *reason;
	int (*is_refused)(struct run *, struct bios_check *);
} BIOS_NEXT_TO_UEFI_RULES[] = {
	{ "the disk is removable", is_on_removable_disk },
	{ "the disk is not GPT", is_not_gpt },
	{ "another system's boot code is in the first sector", has_foreign_boot_code },
	{ "no BIOS boot partition and no unused gap before the first partition", has_no_core_place },
};

static const char *find_bios_refusal(struct run *r, struct bios_check *c)
{
	const char *name = r->job->target->disk;
	char disk[PATH_MAX];
	build_device(disk, sizeof disk, r, name);
	if (read_part_table(r->job->env, name, &c->t) ||
	    read_boot_sectors(disk, in_source(r, "grub-pc/boot.img"), c->sector, c->boot))
		return "the disk or boot.img cannot be read";
	for (size_t i = 0; i < sizeof BIOS_NEXT_TO_UEFI_RULES / sizeof *BIOS_NEXT_TO_UEFI_RULES; i++)
		if (BIOS_NEXT_TO_UEFI_RULES[i].is_refused(r, c))
			return BIOS_NEXT_TO_UEFI_RULES[i].reason;
	return NULL;
}

/* Never fails the install: the UEFI boot is already in place. */
static void save_bios_next_to_uefi(struct run *r)
{
	struct bios_check c;
	char dir[PATH_MAX];
	build_bios_dir(r, dir, sizeof dir);
	int had_menu = is_dir(dir);
	const char *reason = find_bios_refusal(r, &c);
	reason = reason || !save_bios_loader(r, c.start) ? reason : "writing it failed";
	if (reason && !had_menu)
		remove_tree(dir);
	log_line("BIOS boot next to UEFI on %s: %s (core.img sector %llu)", r->job->target->disk,
		 reason ? reason : "added", reason ? 0ULL : (unsigned long long)c.start);
	add_target_bios_menu(r);
}

static const char *setup_efi_and_bios_boot(struct run *r)
{
	const char *error = setup_efi_boot(r);
	if (!error)
		save_bios_next_to_uefi(r);
	return error;
}

static const char *step_boot(struct run *r)
{
	static const char *(*const SETUPS[])(struct run *) = { setup_bios_boot, setup_efi_and_bios_boot };
	if (save_id_file(r))
		return "io_error";
	scan_machine_with(r->job->env, r->job->ops, r->job->parts, r->job->count, r->job->running_part, &r->scan);
	const char *error = SETUPS[r->job->is_uefi != 0](r);
	if (error)
		return error;
	return save_menu_entries(r) ? "menu_failed" : NULL;
}

static const char *step_finish(struct run *r)
{
	sync();
	checkpoint_fs(r->folder);
	return NULL;
}

/* ---- the run -------------------------------------------------------------------------- */

static unsigned long long weight_none(const struct run *r) { (void)r; return 0; }
static unsigned long long weight_kernel(const struct run *r) { return r->job->src->sizes.kernel + r->job->src->sizes.initrd; }
static unsigned long long weight_system(const struct run *r) { return r->job->src->sizes.system; }
static unsigned long long weight_addon(const struct run *r) { return r->job->addon ? r->job->addon->image_size : 0; }
static unsigned long long weight_data(const struct run *r) { (void)r; return DATA_WEIGHT; }
static unsigned long long weight_boot(const struct run *r) { (void)r; return BOOT_WEIGHT; }

struct step {
	const char *name;
	const char *(*run)(struct run *);
	unsigned long long (*weight)(const struct run *);
};

static const struct step INSTALL_STEPS[] = {
	{ "prepare", step_prepare, weight_none },  { "kernel", step_kernel, weight_kernel },
	{ "system", step_system, weight_system }, { "addon", step_addon, weight_addon },
	{ "data", step_data, weight_data },
	{ "boot", step_boot, weight_boot },	   { "finish", step_finish, weight_none },
};

static void release_mounts(struct run *r)
{
	const struct sys_ops *ops = r->job->ops;
	if (r->image_mounted)
		ops->umount(r->job->env, r->image);
	if (r->esp_mounted)
		ops->umount(r->job->env, r->esp);
	if (r->target_mounted)
		ops->umount(r->job->env, r->target);
	r->image_mounted = r->esp_mounted = r->target_mounted = 0;
}

static void init_run(struct run *r, const struct install_job *job, install_progress progress, void *ctx)
{
	memset(r, 0, sizeof *r);
	r->job = job;
	r->progress = progress;
	r->ctx = ctx;
	r->percent = -1;
	build_in(r->target, sizeof r->target, job->env->work, "target");
	build_in(r->esp, sizeof r->esp, job->env->work, "esp");
	build_in(r->image, sizeof r->image, job->env->work, "image");
	build_in(r->folder, sizeof r->folder, r->target, job->req.folder);
}

static const char *run_step(struct run *r, const struct step *step)
{
	r->step = step->name;
	r->step_weight = step->weight(r);
	r->step_total = r->step_weight;
	r->step_done = 0;
	report(r);
	const char *error = step->run(r);
	r->done_before += r->step_weight;
	return error;
}

static int run_steps(struct run *r, const struct step *steps, size_t count, const char **error)
{
	for (size_t i = 0; i < count; i++)
		r->total += steps[i].weight(r);
	r->total = r->total ? r->total : 1;
	*error = NULL;
	for (size_t i = 0; i < count && !*error; i++)
		*error = run_step(r, &steps[i]);
	release_mounts(r);
	if (!*error)
		report(r);
	return *error ? -1 : 0;
}

int run_install(const struct install_job *job, install_progress progress, void *ctx, const char **error)
{
	struct run *r = malloc(sizeof *r);
	if (!r) {
		*error = "io_error";
		return -1;
	}
	init_run(r, job, progress, ctx);
	int failed = run_steps(r, INSTALL_STEPS, sizeof INSTALL_STEPS / sizeof *INSTALL_STEPS, error);
	free(r);
	return failed;
}

/* ---- uninstall ------------------------------------------------------------------------ */

/* What an install and its system wrote into its folder (pc-init adds metadata/, addons/ and misc.img); anything else
 * there is the user's and stays. */
static const char *const INSTALL_FILES[] = {
	"kernel",     "kernel.tmp",	"initrd.img",	  "initrd.img.tmp", "system.img", "system.img.tmp", "system",
	"system.tmp", "system.old.img", "system.old",	  "data.img",	    "data.img.tmp", "userdata",
	METADATA_IMAGE, METADATA_IMAGE ".tmp", MISC_IMAGE,	  MISC_IMAGE ".tmp",
	KERNEL_OLD,   INITRD_OLD,	SYSTEM_NEW_IMAGE, SYSTEM_NEW_IMAGE ".tmp", SYSTEM_NEW_DIR, SYSTEM_NEW_DIR ".tmp",
	UPDATE_LOCALE, UPDATE_LOCALE ".tmp", PATCHES_DIR, UPDATE_KEY, UPDATE_KEY ".tmp", "metadata", "addons",
};

static void read_install_id(struct run *r)
{
	DIR *d = opendir(r->folder);
	for (struct dirent *e; d && (e = readdir(d));)
		if (is_id_file(e->d_name))
			snprintf(r->removed_id, sizeof r->removed_id, "%.*s", (int)strlen(e->d_name) - 11, e->d_name + 8);
	if (d)
		closedir(d);
}

static const char *step_open(struct run *r)
{
	struct install_state state;
	if (mount_at(r, r->job->target->name, r->target, r->job->target->fs, &r->target_mounted))
		return "mount_failed";
	read_install_id(r);
	read_install_state(r->folder, &state);
	return state.has_system || *r->removed_id ? NULL : "not_installed";
}

static const char *step_remove(struct run *r)
{
	char id_file[128];
	for (size_t i = 0; i < sizeof INSTALL_FILES / sizeof *INSTALL_FILES; i++)
		if (remove_tree(in_folder(r, INSTALL_FILES[i])))
			return "io_error";
	snprintf(id_file, sizeof id_file, "install-%s.id", r->removed_id);
	if (*r->removed_id && remove_tree(in_folder(r, id_file)))
		return "io_error";
	rmdir(r->folder);
	return NULL;
}

/* With no ESP menu left, the UEFI boot entry would start nothing. */
static const char *remove_efi_entry(struct run *r)
{
	scan_machine_with(r->job->env, r->job->ops, r->job->parts, r->job->count, r->job->running_part, &r->scan);
	if (!r->job->is_uefi || count_efi_menus(&r->scan))
		return NULL;
	int failed = r->job->ops->mount_efivars(r->job->env) ||
		     remove_boot_entries(r->job->env->efivars, BOOT_DESCRIPTION) < 0;
	return failed ? "efi_failed" : NULL;
}

static const char *step_unregister(struct run *r)
{
	if (!*r->removed_id)
		return NULL;
	scan_machine_with(r->job->env, r->job->ops, r->job->parts, r->job->count, r->job->running_part, &r->scan);
	add_target_bios_menu(r);
	if (drop_menu_entry(r->job->env, r->job->ops, &r->scan, r->removed_id))
		return "menu_failed";
	return remove_efi_entry(r);
}

static unsigned long long weight_one(const struct run *r) { (void)r; return 1; }
static unsigned long long weight_remove(const struct run *r) { (void)r; return 6; }
static unsigned long long weight_unregister(const struct run *r) { (void)r; return 2; }

static const struct step UNINSTALL_STEPS[] = {
	{ "prepare", step_open, weight_one },	{ "remove", step_remove, weight_remove },
	{ "boot", step_unregister, weight_unregister }, { "finish", step_finish, weight_one },
};

int run_uninstall(const struct install_job *job, install_progress progress, void *ctx, const char **error)
{
	struct run *r = malloc(sizeof *r);
	if (!r) {
		*error = "io_error";
		return -1;
	}
	init_run(r, job, progress, ctx);
	int failed = run_steps(r, UNINSTALL_STEPS, sizeof UNINSTALL_STEPS / sizeof *UNINSTALL_STEPS, error);
	free(r);
	return failed;
}

static void ignore_progress(void *ctx, const char *step, int percent)
{
	(void)ctx;
	(void)step;
	(void)percent;
}

int run_forget(const struct install_job *job, const char *id, const char **error)
{
	struct run *r = malloc(sizeof *r);
	if (!r) {
		*error = "io_error";
		return -1;
	}
	init_run(r, job, ignore_progress, NULL);
	snprintf(r->removed_id, sizeof r->removed_id, "%s", id);
	*error = step_unregister(r);
	free(r);
	return *error ? -1 : 0;
}
