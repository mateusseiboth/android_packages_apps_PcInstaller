#define _GNU_SOURCE
#include "apply.h"
#include "addon.h"

#include <ctype.h>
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

#include "bootfiles.h"
#include "bootmenu.h"
#include "layout.h"
#include "plan.h"
#include "treecopy.h"
#include "unzstd.h"
#include "util.h"

#define PATCH_MARGIN (32ULL << 20)
#define BOOT_WEIGHT (8ULL << 20)
#define MAX_PATCHES 32
#define PATCH_JSON_EXTRA 128
#define BOOT_BUNDLE_TMP "boot-bundle.tmp"
/* What Android parsed from each app's manifest. A patch keeps the build's fingerprint, so Android would go on
 * with the manifest (and the resource numbers in it) of the app that was there before. Made again on boot. */
#define PACKAGE_CACHE "/data/system/package_cache"

struct apply_run {
	const struct apply_job *job;
	struct package *pkg;
	const struct manifest *m;
	install_progress progress;
	void *ctx;
	char target[PATH_MAX / 4], folder[PATH_MAX / 2], image[PATH_MAX / 4];
	int target_mounted;
	struct install_state state;
	int fd;               /* the member being written */
	struct unzstd z;
	int is_unzstd_open;
	const char *sink_error;
	int is_menu_changed;  /* kernel, initrd or system changed: the GRUB entry follows */
	int is_loaders_carried; /* the package has a bootloader member: the ESP gets it after the commit */
	int is_loaders_reinstalled; /* the loaders kept in the install folder go to the ESP again */
	int is_update_staged; /* GRUB counts the starts of the new system (the start check, grubcfg.h) */
	struct addon_set addons; /* the add-ons that come with an update, staged until the commit */
	const char *step, *reported_step;
	unsigned long long total, done;
	int percent;
};

/* ---- paths ---------------------------------------------------------------------------- */

static const char *in_folder(const struct apply_run *r, const char *name)
{
	static char out[4][PATH_MAX];
	static int next;
	char *p = out[next++ % 4];
	snprintf(p, PATH_MAX, "%s/%s", r->folder, name);
	return p;
}

/* patches/NAME<suffix> */
static const char *in_patches(const struct apply_run *r, const char *name, const char *suffix)
{
	char rel[PATH_MAX / 2];
	snprintf(rel, sizeof rel, PATCHES_DIR "/%s%s", name, suffix);
	return in_folder(r, rel);
}

static int exists(const char *path)
{
	struct stat st;
	return !lstat(path, &st);
}

static const char *find_io_error(void) { return errno == ENOSPC ? "no_room" : "io"; }

/* ---- progress ------------------------------------------------------------------------- */

static void report(struct apply_run *r)
{
	int percent = (int)(r->done * 100 / r->total);
	if (percent == r->percent && r->step == r->reported_step)
		return;
	r->percent = percent;
	r->reported_step = r->step;
	r->progress(r->ctx, r->step, percent);
}

static void enter_step(struct apply_run *r, const char *step)
{
	r->step = step;
	report(r);
}

static void add_done(struct apply_run *r, unsigned long long bytes)
{
	r->done = r->done + bytes < r->total ? r->done + bytes : r->total;
	report(r);
}

static void on_copied(void *ctx, unsigned long long bytes) { add_done(ctx, bytes); }

/* ---- the install folder --------------------------------------------------------------- */

static const char *open_folder(struct apply_run *r)
{
	const struct apply_job *job = r->job;
	char dev[PATH_MAX];
	snprintf(dev, sizeof dev, "%s/%s", job->env->dev_dir, job->target->name);
	make_dirs(r->target, 0700);
	/* Read-write like pc-init's mount of it: the kernel refuses a second mount with another mode. */
	if (job->ops->mount(job->env, dev, r->target, find_mount_type(job->target->fs), 0))
		return "mount_failed";
	r->target_mounted = 1;
	read_install_state(r->folder, &r->state);
	return r->state.has_system ? NULL : "not_installed";
}

static void close_folder(struct apply_run *r)
{
	if (r->target_mounted)
		r->job->ops->umount(r->job->env, r->target);
	r->target_mounted = 0;
}

/* Every ESP with our menu gets the bundle in dir; the result goes to the job. The update stands whatever happens
 * here: the loaders already there still start it, and the result tells the app. */
static void apply_loaders_from(struct apply_run *r, const struct machine_scan *scan, const char *dir, int is_dir_valid)
{
	enum boot_refresh result = BOOT_REFRESH_FAILED;
	if (!is_dir_valid || apply_bootloader(r->job->env, r->job->ops, scan, dir, &result))
		result = BOOT_REFRESH_FAILED;
	if (r->job->loaders)
		snprintf(r->job->loaders, 16, "%s", find_refresh_name(result));
}

/* The package's bundle: extracted, kept in the install folder (only the latest copy), then applied. */
static void refresh_loaders(struct apply_run *r, const struct machine_scan *scan)
{
	char bundle[PATH_MAX];
	int fd = open(in_folder(r, BOOT_BUNDLE_TMP), O_RDONLY | O_CLOEXEC);
	snprintf(bundle, sizeof bundle, "%s/bootloader", r->job->env->work);
	remove_tree(bundle);
	int is_extracted = fd >= 0 && !extract_boot_bundle(fd, bundle);
	if (is_extracted)
		keep_boot_bundle(bundle, in_folder(r, BOOT_KEPT_DIR));
	apply_loaders_from(r, scan, bundle, is_extracted);
	if (fd >= 0)
		close(fd);
	remove_tree(bundle);
	remove_tree(in_folder(r, BOOT_BUNDLE_TMP));
}

/* The copy kept from an earlier package, applied again. */
static void reinstall_loaders(struct apply_run *r, const struct machine_scan *scan)
{
	apply_loaders_from(r, scan, in_folder(r, BOOT_KEPT_DIR), 1);
}

/* The entry of this install in every GRUB menu, with the previous system's kernel when kept. */
static const char *save_entry(struct apply_run *r)
{
	const struct apply_job *job = r->job;
	const char *id = *r->state.id ? r->state.id : job->id;
	char grub[PATH_MAX];
	int is_needed = r->is_menu_changed || r->is_loaders_carried;
	struct machine_scan *scan = is_needed ? malloc(sizeof *scan) : NULL;
	if (!is_needed)
		return NULL;
	if (!scan || !*id) {
		free(scan);
		return "menu_failed";
	}
	scan_machine(job->env, job->ops, job->parts, job->count, scan);
	/* The kernel refuses the read-only scan of the mounted install partition; BIOS keeps its menu there. */
	snprintf(grub, sizeof grub, "%s/%s", r->target, find_menu_dir(0));
	if (is_dir(grub))
		add_menu_place(scan, job->target, 0);
	/* Before the menus: they read what the GRUB on the ESP can do (remembering, font sizes). */
	if (r->is_loaders_carried)
		refresh_loaders(r, scan);
	if (r->is_loaders_reinstalled)
		reinstall_loaders(r, scan);
	int failed = apply_install_entry(job->env, job->ops, scan, job->target, job->folder, r->folder, id);
	/* Without the count the update still starts; only the fallback to the previous system is missing. */
	if (!failed && r->is_update_staged)
		apply_install_tries(job->env, job->ops, scan, id, TRIES_ARMED);
	free(scan);
	return failed ? "menu_failed" : NULL;
}

/* ---- patches/ ------------------------------------------------------------------------- */

static int is_json_name(const char *name)
{
	size_t n = strlen(name);
	return n > 5 && !strcmp(name + n - 5, ".json");
}

static int compare_names(const void *a, const void *b) { return strcmp(a, b); }

static int read_patch(const char *path, struct manifest *out)
{
	unsigned char *data = NULL;
	size_t len = 0;
	if (load_file(path, MANIFEST_MAX_BYTES + PATCH_JSON_EXTRA, &data, &len))
		return -1;
	int failed = parse_manifest((const char *)data, len, out);
	free(data);
	return failed;
}

/* Every readable patches/NAME.json, in name order. */
static void each_patch(const struct apply_run *r, patch_listener each, void *ctx)
{
	static char names[MAX_PATCHES][NAME_MAX + 1];
	static struct manifest patch;
	char path[PATH_MAX * 2];
	int count = 0;
	DIR *d = opendir(in_folder(r, PATCHES_DIR));
	for (struct dirent *e; d && count < MAX_PATCHES && (e = readdir(d));)
		if (is_json_name(e->d_name))
			snprintf(names[count++], NAME_MAX + 1, "%s", e->d_name);
	if (d)
		closedir(d);
	qsort(names, (size_t)count, sizeof *names, compare_names);
	for (int i = 0; i < count; i++) {
		snprintf(path, sizeof path, "%s/" PATCHES_DIR "/%.255s", r->folder, names[i]);
		if (!read_patch(path, &patch))
			each(ctx, &patch);
	}
}

struct replaced {
	int kernel, initrd;
};

static void add_replaced(void *ctx, const struct manifest *patch)
{
	struct replaced *rep = ctx;
	rep->kernel |= patch->replaced_kernel;
	rep->initrd |= patch->replaced_initrd;
}

static struct replaced find_replaced(const struct apply_run *r)
{
	struct replaced rep = { 0, 0 };
	each_patch(r, add_replaced, &rep);
	return rep;
}

/* The kernel and initrd kept from before the patches come back when no patch left replaced them. */
static int drop_patch(struct apply_run *r, const char *name)
{
	struct manifest patch = { 0 };
	read_patch(in_patches(r, name, ".json"), &patch);
	if (remove_tree(in_patches(r, name, ".img")) || remove_tree(in_patches(r, name, ".json")))
		return -1;
	struct replaced left = find_replaced(r);
	int restore_kernel = patch.replaced_kernel && !left.kernel, restore_initrd = patch.replaced_initrd && !left.initrd;
	r->is_menu_changed |= restore_kernel || restore_initrd;
	rmdir(in_folder(r, PATCHES_DIR));
	return (restore_kernel && restore_old_file(r->folder, KERNEL_FILE, KERNEL_OLD)) ||
			       (restore_initrd && restore_old_file(r->folder, INITRD_FILE, INITRD_OLD))
		       ? -1
		       : 0;
}

/* patches/NAME.json: the manifest as signed, plus what the patch replaced. */
static int save_patch_json(struct apply_run *r, int kernel, int initrd)
{
	const char *json = r->pkg->json;
	size_t end = (size_t)(strrchr(json, '}') - json), cap = r->pkg->json_len + PATCH_JSON_EXTRA;
	while (end && isspace((unsigned char)json[end - 1]))
		end--;
	char *text = malloc(cap);
	if (!text)
		return -1;
	snprintf(text, cap, "%.*s,\n  \"replaced_kernel\": %s,\n  \"replaced_initrd\": %s,\n  \"developer_signed\": %s\n}\n",
		 (int)end, json, kernel ? "true" : "false", initrd ? "true" : "false",
		 r->pkg->is_developer_signed ? "true" : "false");
	int failed = save_text_file(in_patches(r, r->m->name, ".json"), text);
	free(text);
	return failed;
}

/* ---- the members ---------------------------------------------------------------------- */

static void build_kernel_tmp(const struct apply_run *r, char *out, size_t cap)
{
	snprintf(out, cap, "%s", in_folder(r, KERNEL_FILE ".tmp"));
}

static void build_initrd_tmp(const struct apply_run *r, char *out, size_t cap)
{
	snprintf(out, cap, "%s", in_folder(r, INITRD_FILE ".tmp"));
}

static void build_system_tmp(const struct apply_run *r, char *out, size_t cap)
{
	snprintf(out, cap, "%s", in_folder(r, SYSTEM_NEW_IMAGE ".tmp"));
}

static void build_bootloader_tmp(const struct apply_run *r, char *out, size_t cap)
{
	snprintf(out, cap, "%s", in_folder(r, BOOT_BUNDLE_TMP));
}

static void build_overlay_tmp(const struct apply_run *r, char *out, size_t cap)
{
	snprintf(out, cap, "%s", in_patches(r, r->m->name, ".img.tmp"));
}

static const struct {
	const char *role;
	const char *step;
	void (*build_tmp)(const struct apply_run *, char *, size_t);
} WRITERS[] = {
	{ "kernel", "kernel", build_kernel_tmp },
	{ "initrd", "kernel", build_initrd_tmp },
	{ "system", "system", build_system_tmp },
	{ "overlay", "system", build_overlay_tmp },
	{ "bootloader", "system", build_bootloader_tmp },
};

#define WRITER_COUNT (sizeof WRITERS / sizeof *WRITERS)

static size_t find_writer(const char *role)
{
	size_t i = 0;
	while (i < WRITER_COUNT - 1 && strcmp(WRITERS[i].role, role))
		i++;
	return i;
}

static void remove_tmp_files(const struct apply_run *r)
{
	char tmp[PATH_MAX];
	for (size_t i = 0; i < WRITER_COUNT; i++) {
		WRITERS[i].build_tmp(r, tmp, sizeof tmp);
		remove_tree(tmp);
	}
	remove_tree(in_folder(r, SYSTEM_NEW_DIR ".tmp"));
	rmdir(in_folder(r, PATCHES_DIR)); /* only when empty */
}

static int on_member_bytes(void *ctx, const void *data, size_t len)
{
	struct apply_run *r = ctx;
	errno = 0;
	int failed = r->is_unzstd_open ? write_unzstd(&r->z, data, len) : write_all(r->fd, data, len);
	if (failed) {
		r->sink_error = failed == UNZSTD_BAD_STREAM ? "bad_package" : find_io_error();
		return -1;
	}
	add_done(r, len);
	return 0;
}

/* The decompressed image must be the one the signed manifest describes. */
static const char *check_image(struct apply_run *r, const struct manifest_file *f)
{
	char hex[SHA256_HEX];
	unsigned long long size = 0;
	r->is_unzstd_open = 0;
	errno = 0;
	int failed = finish_unzstd(&r->z, hex, &size);
	if (failed)
		return failed == UNZSTD_BAD_STREAM ? "bad_package" : find_io_error();
	return size != f->image_size || strcmp(hex, f->image_sha256) ? "bad_package" : NULL;
}

static const char *stream_member(struct apply_run *r, const struct manifest_file *f)
{
	const struct manifest_file *read = NULL;
	if (f->is_image && open_unzstd(&r->z, r->fd))
		return "io";
	r->is_unzstd_open = f->is_image;
	r->sink_error = NULL;
	const char *error = read_package_member(r->pkg, &read, on_member_bytes, r);
	error = error && r->sink_error ? r->sink_error : error;
	if (!error && f->is_image)
		error = check_image(r, f);
	if (r->is_unzstd_open)
		close_unzstd(&r->z);
	r->is_unzstd_open = 0;
	return error;
}

static const char *receive_member(struct apply_run *r, const struct manifest_file *f)
{
	char tmp[PATH_MAX];
	size_t w = find_writer(f->role);
	WRITERS[w].build_tmp(r, tmp, sizeof tmp);
	enter_step(r, WRITERS[w].step);
	r->fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
	if (r->fd < 0)
		return "io";
	const char *error = stream_member(r, f);
	if (!error && fsync(r->fd))
		error = find_io_error();
	if (close(r->fd) && !error)
		error = "io";
	return error;
}

/* ---- update --------------------------------------------------------------------------- */

/* The add-ons that come with an update (check_update_addons): google-apps only with the microG update and made for
 * that same build. With it the Google apps edition moves to the microG edition without a start that lacks Google's
 * apps (same GSF ID, same Play Store data), and the microG edition with google-apps replaces its add-on with the one
 * of the new build (same file, plan_addon), so the new system never starts under the add-on of the build before
 * (#735). The installed add-ons the list has newer come too, so one restart brings the system and all of them. */
static const char *check_update(struct apply_run *r)
{
	const struct apply_job *job = r->job;
	const char *error = check_update_addons(job->addons, job->addon_count, r->m->flavor, r->m->build);
	int is_moving = has_addon_named(job->addons, job->addon_count, GOOGLE_APPS_ADDON) &&
			!strcmp(job->current_flavor, "gapps");
	return error ? error : strcmp(r->m->flavor, job->current_flavor) && !is_moving ? "wrong_flavor" : NULL;
}

/* A staged update the person replaces with this one goes too. */
static const char *clear_update(struct apply_run *r) { return remove_staged_update(r->folder) ? "io" : NULL; }

/* An extracted install copies the image's files out of it, next to the image. */
static unsigned long long measure_update_extra(const struct apply_run *r)
{
	unsigned long long addons = 0;
	for (int i = 0; i < r->job->addon_count; i++)
		addons += r->job->addons[i].image_size;
	return addons + (r->state.is_image ? 0 : find_manifest_file(r->m, "system")->image_size);
}

static int stage_system_image(struct apply_run *r)
{
	return rename(in_folder(r, SYSTEM_NEW_IMAGE ".tmp"), in_folder(r, SYSTEM_NEW_IMAGE));
}

static int stage_system_folder(struct apply_run *r)
{
	const struct apply_job *job = r->job;
	char image[PATH_MAX], tmp[PATH_MAX];
	snprintf(image, sizeof image, "%s", in_folder(r, SYSTEM_NEW_IMAGE ".tmp"));
	snprintf(tmp, sizeof tmp, "%s", in_folder(r, SYSTEM_NEW_DIR ".tmp"));
	make_dirs(r->image, 0700);
	if (job->ops->mount_image(job->env, image, r->image))
		return -1;
	remove_tree(tmp);
	int failed = copy_tree(r->image, tmp, on_copied, r) || rename(tmp, in_folder(r, SYSTEM_NEW_DIR));
	job->ops->umount(job->env, r->image);
	return failed ? -1 : remove_tree(image);
}

static int save_locale(struct apply_run *r)
{
	return *r->job->locale ? save_text_file(in_folder(r, UPDATE_LOCALE), r->job->locale) : 0;
}

/* The patches were made for the build this update replaces. A kernel or initrd a patch replaced is the patch's:
 * its modules came in the patch's overlay, which the update removes, so the previous system (no patches) must not
 * start with it. kernel.old already holds the one from before the patches; it stays, as in swap_in_patch_file. */
static const char *commit_update(struct apply_run *r)
{
	int (*const stage)(struct apply_run *) = r->state.is_image ? stage_system_image : stage_system_folder;
	enter_step(r, "system");
	if (stage(r))
		return find_io_error();
	/* The add-ons go in right after the system, before anything else changes; without them the update is undone. */
	const char *error = commit_addons(&r->addons);
	if (error) {
		remove_staged_update(r->folder);
		return error;
	}
	r->is_menu_changed = r->is_update_staged = 1;
	struct replaced patched = find_replaced(r);
	return save_locale(r) || remove_patches(r->folder) ||
			       swap_in_file(r->folder, KERNEL_FILE, patched.kernel ? NULL : KERNEL_OLD) ||
			       swap_in_file(r->folder, INITRD_FILE, patched.initrd ? NULL : INITRD_OLD)
		       ? find_io_error()
		       : NULL;
}

/* ---- patch ---------------------------------------------------------------------------- */

/* Made for one build; with an update staged, the next boot runs another one. pc-init lays patches/ over the
 * current system only: from the previous system a patch made for it would land on the newer one (#232: a
 * services.jar from 20261208-0310 over 20261208-1904, whose system_server then aborted at every start). */
static const char *check_patch(struct apply_run *r)
{
	if (r->job->addon_count)
		return "bad_request";
	int is_other_base = strcmp(r->m->build, r->job->current_build) || is_update_staged(r->folder) || r->job->is_previous;
	return is_other_base ? "wrong_base" : NULL;
}

static const char *clear_patch(struct apply_run *r)
{
	remove_tmp_files(r);
	return make_dirs(in_folder(r, PATCHES_DIR), 0755) ? "io" : NULL;
}

static unsigned long long measure_no_extra(const struct apply_run *r)
{
	(void)r;
	return 0;
}

/* kernel.old keeps the kernel from before every patch: a second kernel patch does not push it out. */
static int swap_in_patch_file(struct apply_run *r, const char *role, const char *name, const char *old_name,
			      int is_taken)
{
	if (!find_manifest_file(r->m, role))
		return 0;
	r->is_menu_changed = 1;
	return swap_in_file(r->folder, name, is_taken ? NULL : old_name);
}

static const char *commit_patch(struct apply_run *r)
{
	const char *name = r->m->name;
	int has_overlay = find_manifest_file(r->m, "overlay") != NULL;
	enter_step(r, "system");
	if ((exists(in_patches(r, name, ".json")) || exists(in_patches(r, name, ".img"))) && drop_patch(r, name))
		return "io";
	struct replaced taken = find_replaced(r);
	if (make_dirs(in_folder(r, PATCHES_DIR), 0755) ||
	    save_patch_json(r, !!find_manifest_file(r->m, "kernel"), !!find_manifest_file(r->m, "initrd")))
		return find_io_error();
	if (has_overlay && rename(in_patches(r, name, ".img.tmp"), in_patches(r, name, ".img")))
		return "io";
	return swap_in_patch_file(r, "kernel", KERNEL_FILE, KERNEL_OLD, taken.kernel) ||
			       swap_in_patch_file(r, "initrd", INITRD_FILE, INITRD_OLD, taken.initrd)
		       ? "io"
		       : NULL;
}

/* ---- the run -------------------------------------------------------------------------- */

static const struct apply_type {
	const char *type;
	const char *(*check)(struct apply_run *);
	const char *(*clear)(struct apply_run *);
	unsigned long long (*measure_extra)(const struct apply_run *);
	unsigned long long margin;
	const char *(*commit)(struct apply_run *);
} TYPES[] = {
	{ "update", check_update, clear_update, measure_update_extra, PLAN_MARGIN, commit_update },
	{ "patch", check_patch, clear_patch, measure_no_extra, PATCH_MARGIN, commit_patch },
};

static const struct apply_type *find_type(const struct manifest *m)
{
	return &TYPES[strcmp(m->type, TYPES[0].type) != 0];
}

static unsigned long long measure_free(const char *dir)
{
	struct statvfs st;
	return statvfs(dir, &st) ? 0 : (unsigned long long)st.f_bavail * st.f_frsize;
}

/* The numbers the app turns into "N GB missing on nvme0n1p9". */
static void fill_room(struct apply_run *r, unsigned long long need)
{
	struct room_report *room = r->job->room;
	if (!room)
		return;
	room->free = measure_free(r->folder);
	room->need = need;
	room->old_system_bytes = r->state.old_system_bytes;
	snprintf(room->disk, sizeof room->disk, "%s", r->job->target->name);
}

static const char *note_no_room(struct apply_run *r, unsigned long long need)
{
	fill_room(r, need);
	return "no_room";
}

static const char *step_open(struct apply_run *r)
{
	const struct apply_type *type = find_type(r->m);
	const char *error = open_folder(r);
	error = error ? error : type->check(r);
	error = error ? error : type->clear(r);
	if (error)
		return error;
	unsigned long long need = measure_package(r->m) + type->measure_extra(r) + type->margin;
	return measure_free(r->folder) < need ? note_no_room(r, need) : NULL;
}

/* The add-ons that come with an update, copied after the package was read to its end. */
static const char *receive_addons(struct apply_run *r)
{
	if (!r->job->addon_count)
		return NULL;
	enter_step(r, "system");
	return stage_addons(r->folder, r->job->addons, r->job->addon_count, on_copied, r, &r->addons);
}

static const char *step_receive(struct apply_run *r)
{
	const char *error = NULL;
	for (int i = 0; !error && i < r->m->count; i++)
		error = receive_member(r, &r->m->files[i]);
	error = error ? error : finish_package(r->pkg);
	return error ? error : receive_addons(r);
}

static const char *step_commit(struct apply_run *r) { return find_type(r->m)->commit(r); }

static const char *step_boot(struct apply_run *r)
{
	enter_step(r, "boot");
	const char *error = save_entry(r);
	add_done(r, BOOT_WEIGHT);
	return error;
}

static const char *step_finish(struct apply_run *r)
{
	enter_step(r, "finish");
	remove_tree(PACKAGE_CACHE);
	sync();
	checkpoint_fs(r->folder);
	r->done = r->total;
	report(r);
	return NULL;
}

static unsigned long long measure_stream(const struct manifest *m)
{
	unsigned long long total = 0;
	for (int i = 0; i < m->count; i++)
		total += m->files[i].size;
	return total;
}

static struct apply_run *start_run(const struct apply_job *job, install_progress progress, void *ctx)
{
	struct apply_run *r = calloc(1, sizeof *r);
	if (!r)
		return NULL;
	r->job = job;
	r->progress = progress;
	r->ctx = ctx;
	r->percent = -1;
	r->total = 1;
	snprintf(r->target, sizeof r->target, "%s/target", job->env->work);
	snprintf(r->image, sizeof r->image, "%s/image", job->env->work);
	snprintf(r->folder, sizeof r->folder, "%s/%s", r->target, job->folder);
	return r;
}

static void end_run(struct apply_run *r)
{
	close_folder(r);
	free(r);
}

static void on_no_progress(void *ctx, const char *step, int percent)
{
	(void)ctx;
	(void)step;
	(void)percent;
}

int run_apply(const struct apply_job *job, struct package *pkg, install_progress progress, void *ctx,
	      const char **error)
{
	static const char *(*const STEPS[])(struct apply_run *) = { step_open, step_receive, step_commit, step_boot,
								     step_finish };
	struct apply_run *r = start_run(job, progress, ctx);
	*error = r ? NULL : "io";
	if (!r)
		return -1;
	r->pkg = pkg;
	r->m = &pkg->manifest;
	r->is_loaders_carried = find_manifest_file(r->m, "bootloader") != NULL;
	if (job->loaders)
		job->loaders[0] = 0;
	r->step = "prepare";
	r->total = measure_stream(r->m) + BOOT_WEIGHT;
	report(r);
	for (size_t i = 0; i < sizeof STEPS / sizeof *STEPS && !*error; i++) {
		r->total += i == 1 ? find_type(r->m)->measure_extra(r) : 0;
		*error = STEPS[i](r);
	}
	if (*error && r->target_mounted)
		remove_tmp_files(r);
	if (*error)
		drop_addons(&r->addons);
	/* The disk filled up while writing: the estimate was short, so the report is made from what is free now. */
	if (*error && !strcmp(*error, "no_room") && r->target_mounted && job->room && !job->room->need)
		fill_room(r, measure_package(r->m) + find_type(r->m)->measure_extra(r) + find_type(r->m)->margin);
	end_run(r);
	return *error ? -1 : 0;
}

/* What DROP_PREVIOUS may delete in the open folder (layout.h find_previous_files). */
static int find_droppable(const struct apply_run *r, const char *names[PREVIOUS_FILES_MAX])
{
	struct replaced patched = find_replaced(r);
	struct previous_keep keep = { r->job->is_previous, patched.kernel, patched.initrd };
	return find_previous_files(r->folder, &keep, names);
}

int measure_previous(const struct apply_job *job, unsigned long long *bytes)
{
	const char *names[PREVIOUS_FILES_MAX];
	struct apply_run *r = start_run(job, on_no_progress, NULL);
	const char *error = r ? open_folder(r) : "io";
	*bytes = error ? 0 : measure_previous_files(r->folder, names, find_droppable(r, names));
	if (r)
		end_run(r);
	return error ? -1 : 0;
}

int run_drop_previous(const struct apply_job *job, unsigned long long *freed, const char **error)
{
	const char *names[PREVIOUS_FILES_MAX];
	*freed = 0;
	/* pc-init started system.old: deleting it would take the running system and the way back. */
	*error = job->is_previous ? "previous_running" : NULL;
	if (*error)
		return -1;
	struct apply_run *r = start_run(job, on_no_progress, NULL);
	*error = r ? NULL : "io";
	if (!r)
		return -1;
	*error = open_folder(r);
	int count = *error ? 0 : find_droppable(r, names);
	*freed = measure_previous_files(r->folder, names, count);
	for (int i = 0; i < count && !*error; i++)
		*error = remove_tree(in_folder(r, names[i])) ? "io" : NULL;
	/* The menus lose the "previous system" entry, or keep it with the right kernel when an update is staged. */
	r->is_menu_changed = 1;
	*error = *error ? *error : save_entry(r);
	sync();
	checkpoint_fs(r->folder);
	end_run(r);
	return *error ? -1 : 0;
}

int run_refresh_entry(const struct apply_job *job, const char **error)
{
	struct apply_run *r = start_run(job, on_no_progress, NULL);
	*error = r ? NULL : "io";
	if (!r)
		return -1;
	*error = open_folder(r);
	r->is_menu_changed = !*error;
	*error = *error ? *error : save_entry(r);
	sync();
	checkpoint_fs(r->folder);
	end_run(r);
	return *error ? -1 : 0;
}

int run_reinstall_loaders(const struct apply_job *job, const char **error)
{
	struct apply_run *r = start_run(job, on_no_progress, NULL);
	*error = r ? NULL : "io";
	if (!r)
		return -1;
	*error = open_folder(r);
	if (!*error && !is_boot_bundle_kept(in_folder(r, BOOT_KEPT_DIR)))
		*error = "no_loaders";
	if (job->loaders)
		job->loaders[0] = 0;
	r->is_menu_changed = r->is_loaders_reinstalled = !*error;
	*error = *error ? *error : save_entry(r);
	sync();
	checkpoint_fs(r->folder);
	end_run(r);
	return *error ? -1 : 0;
}

int has_kept_loaders(const struct apply_job *job, int *is_kept)
{
	struct apply_run *r = start_run(job, on_no_progress, NULL);
	const char *error = r ? open_folder(r) : "io";
	*is_kept = !error && is_boot_bundle_kept(in_folder(r, BOOT_KEPT_DIR));
	if (r)
		end_run(r);
	return error ? -1 : 0;
}

int run_remove_patch(const struct apply_job *job, const char *name, const char **error)
{
	struct apply_run *r = start_run(job, on_no_progress, NULL);
	*error = r ? NULL : "io";
	if (!r)
		return -1;
	*error = open_folder(r);
	if (!*error && !exists(in_patches(r, name, ".json")) && !exists(in_patches(r, name, ".img")))
		*error = "bad_request";
	if (!*error && drop_patch(r, name))
		*error = "io";
	*error = *error ? *error : save_entry(r);
	remove_tree(PACKAGE_CACHE);
	sync();
	checkpoint_fs(r->folder);
	end_run(r);
	return *error ? -1 : 0;
}

/* ---- the developer mode (docs/UPDATES.md, "Developer mode") --------------------------- */

#define DEVELOPER_KEY_MAX (16 * 1024)

/* Written whole to DEVELOPER_KEY.tmp (0600 where the file system keeps modes), then renamed into place. */
static int save_key_file(const char *path, const unsigned char *der, size_t len)
{
	char tmp[PATH_MAX];
	snprintf(tmp, sizeof tmp, "%s.tmp", path);
	int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC | O_NOFOLLOW, 0600);
	if (fd < 0)
		return -1;
	int failed = write_all(fd, der, len) || fsync(fd);
	failed = close(fd) || failed;
	return failed || rename(tmp, path) ? -1 : 0;
}

int read_developer_key(const struct apply_job *job, unsigned char **der, size_t *len)
{
	struct apply_run *r = start_run(job, on_no_progress, NULL);
	const char *error = r ? open_folder(r) : "io";
	int found = !error && !load_file(in_folder(r, DEVELOPER_KEY), DEVELOPER_KEY_MAX, der, len);
	if (r)
		end_run(r);
	return error ? -1 : found ? 0 : 1;
}

int run_save_developer_key(const struct apply_job *job, const unsigned char *der, size_t len, const char **error)
{
	struct apply_run *r = start_run(job, on_no_progress, NULL);
	*error = r ? NULL : "io";
	if (!r)
		return -1;
	*error = len > DEVELOPER_KEY_MAX ? "bad_key" : open_folder(r);
	if (!*error && save_key_file(in_folder(r, DEVELOPER_KEY), der, len))
		*error = find_io_error();
	sync();
	checkpoint_fs(r->folder);
	end_run(r);
	return *error ? -1 : 0;
}

struct developer_patches {
	char names[MAX_PATCHES][64];
	int count;
};

static void add_developer_patch(void *ctx, const struct manifest *patch)
{
	struct developer_patches *found = ctx;
	if (patch->is_developer_signed && found->count < MAX_PATCHES)
		snprintf(found->names[found->count++], sizeof found->names[0], "%s", patch->name);
}

int run_remove_developer_key(const struct apply_job *job, int *removed, const char **error)
{
	struct apply_run *r = start_run(job, on_no_progress, NULL);
	struct developer_patches found = { .count = 0 };
	*removed = 0;
	*error = r ? NULL : "io";
	if (!r)
		return -1;
	*error = open_folder(r);
	if (!*error)
		each_patch(r, add_developer_patch, &found);
	for (int i = 0; !*error && i < found.count; i++)
		*error = drop_patch(r, found.names[i]) ? "io" : NULL;
	if (!*error && unlink(in_folder(r, DEVELOPER_KEY)) && errno != ENOENT)
		*error = "io";
	*removed = found.count;
	*error = *error ? *error : save_entry(r);
	if (found.count)
		remove_tree(PACKAGE_CACHE);
	sync();
	checkpoint_fs(r->folder);
	end_run(r);
	return *error ? -1 : 0;
}

int list_patches(const struct apply_job *job, patch_listener each, void *ctx)
{
	struct apply_run *r = start_run(job, on_no_progress, NULL);
	const char *error = r ? open_folder(r) : "io";
	if (!error)
		each_patch(r, each, ctx);
	if (r)
		end_run(r);
	return error ? -1 : 0;
}
