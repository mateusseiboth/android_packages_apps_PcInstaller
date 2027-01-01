#include "source.h"

#include <dirent.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "disks.h"
#include "fsprobe.h"
#include "plan.h"
#include "treecopy.h"
#include "util.h"

#define LOOP_MAJOR 7

/* mountinfo: ID PARENT MAJOR:MINOR ROOT MOUNTPOINT ...; the last mount on / wins. */
static int parse_mount_device(const char *mountinfo, const char *mountpoint, unsigned *major, unsigned *minor);

int parse_root_device(const char *mountinfo, unsigned *major, unsigned *minor)
{
	return parse_mount_device(mountinfo, "/", major, minor);
}

int parse_live_cmdline(const char *cmdline, char *folder, size_t cap)
{
	char buf[4096];
	int live = 0;
	snprintf(folder, cap, "lineage");
	snprintf(buf, sizeof buf, "%s", cmdline);
	for (char *save = NULL, *w = strtok_r(buf, " \t\n", &save); w; w = strtok_r(NULL, " \t\n", &save)) {
		live |= !strcmp(w, "pc.live=1");
		if (!strncmp(w, "pc.src=", 7))
			snprintf(folder, cap, "%s", w + 7);
	}
	return live;
}

static int read_device_name(const struct sys_env *env, unsigned major, unsigned minor, char *out, size_t cap)
{
	char path[PATH_MAX], real[PATH_MAX];
	snprintf(path, sizeof path, "%s/dev/block/%u:%u", env->sysfs, major, minor);
	if (!realpath(path, real))
		return -1;
	snprintf(out, cap, "%s", strrchr(real, '/') + 1);
	return 0;
}

static void read_parent_name(const struct sys_env *env, const char *name, char *out, size_t cap)
{
	char path[PATH_MAX], real[PATH_MAX];
	snprintf(path, sizeof path, "%s/class/block/%s/partition", env->sysfs, name);
	int is_part = is_file(path);
	snprintf(path, sizeof path, "%s/class/block/%s/..", env->sysfs, name);
	snprintf(out, cap, "%s", is_part && realpath(path, real) ? strrchr(real, '/') + 1 : name);
}

/* The loop device whose file is <folder>/system.img (sysfs: loopN/loop/backing_file, loopN/dev). */
static int find_system_loop(const struct sys_env *env, const char *folder, unsigned *minor)
{
	char dir[PATH_MAX], path[PATH_MAX * 2], file[PATH_MAX], suffix[160], dev[32];
	unsigned major = 0;
	int found = -1;
	snprintf(dir, sizeof dir, "%s/block", env->sysfs);
	snprintf(suffix, sizeof suffix, "/%s/system.img", folder);
	size_t n = strlen(suffix);
	DIR *d = opendir(dir);
	for (struct dirent *e; d && found && (e = readdir(d));) {
		if (strncmp(e->d_name, "loop", 4))
			continue;
		snprintf(path, sizeof path, "%s/%s/loop/backing_file", dir, e->d_name);
		size_t len = read_text(path, file, sizeof file) ? 0 : strlen(file);
		snprintf(path, sizeof path, "%s/%s/dev", dir, e->d_name);
		if (len >= n && !strcmp(file + len - n, suffix) && !read_text(path, dev, sizeof dev) &&
		    sscanf(dev, "%u:%u", &major, minor) == 2 && major == LOOP_MAJOR)
			found = 0;
	}
	if (d)
		closedir(d);
	return found;
}

/* A stick written with the ISO is mounted through a loop device on the whole disk (pc-init, #510), and an ISO file
 * (Ventoy) through one on its partition: the system's loop device then reads a file on that loop device. The disk that
 * leaves with the stick is at the end of the chain; stopping at the first loop device marked no partition of the stick
 * as the live drive, and its EFI partition was taken for the install's ESP (#435). */
#define LOOP_CHAIN_MAX 4

/* The ISO is read on the way: when the stick is reset and comes back under another name (#574), the loop devices still
 * point at the old one, and the ISO is what finds it again (apply_iso_marks). */
static void find_disk_behind_loops(const struct sys_env *env, const struct sys_ops *ops, struct live_source *out)
{
	char dev[32];
	unsigned major = 0, minor = 0;
	snprintf(dev, sizeof dev, "%s", out->name);
	read_iso_id(env, dev, out->iso_id, sizeof out->iso_id);
	for (int i = 0; i < LOOP_CHAIN_MAX && !strncmp(dev, "loop", 4); i++) {
		if (ops->find_loop_backing(env, dev, &major, &minor) || read_device_name(env, major, minor, dev, sizeof dev))
			break;
		if (!out->iso_id[0])
			read_iso_id(env, dev, out->iso_id, sizeof out->iso_id);
	}
	snprintf(out->part, sizeof out->part, "%s", dev);
	read_parent_name(env, dev, out->disk, sizeof out->disk);
}

int find_live_source(const struct sys_env *env, const struct sys_ops *ops, struct live_source *out)
{
	static char text[64 * 1024];
	unsigned major = 0, minor = 0, bmajor = 0, bminor = 0;
	char loop[32];
	*out = (struct live_source){ 0 };
	if (read_text(env->cmdline, text, sizeof text) || !parse_live_cmdline(text, out->folder, sizeof out->folder))
		return -1;
	if (read_lines(env->mountinfo, text, sizeof text) || parse_root_device(text, &major, &minor))
		return -1;
	/* With add-ons from the USB drive laid over the live system (pc-init, lineage-pc-addons/) / is an overlay, which
	 * has no device: the system is then the loop device of <folder>/system.img. */
	if (!major && !find_system_loop(env, out->folder, &minor))
		major = LOOP_MAJOR;
	if (major != LOOP_MAJOR)
		return -1;
	snprintf(loop, sizeof loop, "loop%u", minor);
	if (ops->find_loop_backing(env, loop, &bmajor, &bminor) ||
	    read_device_name(env, bmajor, bminor, out->name, sizeof out->name))
		return -1;
	find_disk_behind_loops(env, ops, out);
	return 0;
}

/* ---- mount and measure ---------------------------------------------------------------- */

static int mount_any(const struct sys_env *env, const struct sys_ops *ops, const char *dev, const char *dir,
		     int read_only)
{
	static const char *const FALLBACK[] = { "iso9660", "vfat", "ext4", "exfat", "ntfs3", "f2fs", "btrfs" };
	unsigned char buf[PROBE_BYTES];
	struct fs_info fs;
	FILE *f = fopen(dev, "rb");
	size_t n = f ? fread(buf, 1, sizeof buf, f) : 0;
	if (f)
		fclose(f);
	probe_fs(buf, n, &fs);
	if (!ops->mount(env, dev, dir, find_mount_type(fs.type), read_only))
		return 0;
	for (size_t i = 0; i < sizeof FALLBACK / sizeof *FALLBACK; i++)
		if (!ops->mount(env, dev, dir, FALLBACK[i], read_only))
			return 0;
	return -1;
}

static int measure_file(const char *dir, const char *name, unsigned long long *out)
{
	char path[PATH_MAX * 2];
	struct stat st;
	snprintf(path, sizeof path, "%s/%s", dir, name);
	if (stat(path, &st) || !S_ISREG(st.st_mode))
		return -1;
	*out = (unsigned long long)st.st_size;
	return 0;
}

/* UEFI: shim, MokManager and the builder's key go next to GRUB. */
static const char *const EFI_FILES[] = { "shimx64.efi", "mmx64.efi", "ENROLL_THIS_KEY_IN_MOKMANAGER.der" };

static int measure_efi_files(const char *dir)
{
	unsigned long long size = 0;
	for (size_t i = 0; i < sizeof EFI_FILES / sizeof *EFI_FILES; i++)
		if (measure_file(dir, EFI_FILES[i], &size))
			return -1;
	return 0;
}

/* Everything an install copies: the system, and GRUB for UEFI and for BIOS. */
static int measure_source(struct live_source *s)
{
	struct source_sizes *z = &s->sizes;
	char modules[PATH_MAX * 2];
	unsigned long long boot = 0;
	snprintf(modules, sizeof modules, "%s/grub-pc/i386-pc", s->dir);
	return measure_file(s->dir, "kernel", &z->kernel) || measure_file(s->dir, "initrd.img", &z->initrd) ||
			       measure_file(s->dir, "system.img", &z->system) ||
			       measure_file(s->dir, "grubx64.efi", &z->grub) || measure_efi_files(s->dir) ||
			       measure_file(s->dir, "grub-pc/core.img", &z->core) ||
			       measure_file(s->dir, "grub-pc/boot.img", &boot) || !is_dir(modules)
		       ? -1
		       : 0;
}

#define FOLDER_BLOCK 4096

/* The extracted system's size, for an install into a folder. Without it (the image does not mount) the plan falls
 * back to the image's size, as before. */
static void measure_system_tree(const struct sys_env *env, const struct sys_ops *ops, struct live_source *s)
{
	char image[PATH_MAX * 2], dir[PATH_MAX];
	snprintf(image, sizeof image, "%s/system.img", s->dir);
	snprintf(dir, sizeof dir, "%s/measure", env->work);
	make_dirs(dir, 0700);
	s->sizes.system_tree = 0;
	if (ops->mount_image(env, image, dir))
		return;
	s->sizes.system_tree = measure_tree_blocks(dir, FOLDER_BLOCK);
	ops->umount(env, dir);
}

static void build_source_mount(char *out, size_t cap, const struct sys_env *env)
{
	snprintf(out, cap, "%s/src", env->work);
	make_dirs(out, 0700);
}

int mount_live_source(const struct sys_env *env, const struct sys_ops *ops, struct live_source *s)
{
	char dev[PATH_MAX], mnt[PATH_MAX / 2];
	snprintf(dev, sizeof dev, "%s/%s", env->dev_dir, s->name);
	build_source_mount(mnt, sizeof mnt, env);
	if (mount_any(env, ops, dev, mnt, 1))
		return -1;
	snprintf(s->dir, sizeof s->dir, "%s/%s", mnt, s->folder);
	if (measure_source(s))
		return -1;
	measure_system_tree(env, ops, s);
	return 0;
}

/* The partition holding the live system: the source itself, or, for an ISO file (Ventoy), the partition that holds
 * the file, behind the ISO's loop device. */
static int find_stick_partition(const struct sys_env *env, const struct sys_ops *ops, const struct live_source *s,
				char *out, size_t cap)
{
	unsigned major = 0, minor = 0;
	if (strncmp(s->name, "loop", 4)) {
		snprintf(out, cap, "%s", s->name);
		return 0;
	}
	int failed = ops->find_loop_backing(env, s->name, &major, &minor) || read_device_name(env, major, minor, out, cap);
	return failed ? -1 : 0;
}

/* Read-only, or read-write as pc-init keeps it for the live boot logs: the kernel refuses a second mount of a
 * partition in another mode. */
int mount_live_stick(const struct sys_env *env, const struct sys_ops *ops, const struct live_source *s, char *dir,
		     size_t cap)
{
	char part[32], dev[PATH_MAX];
	snprintf(dir, cap, "%s/stick", env->work);
	make_dirs(dir, 0700);
	if (find_stick_partition(env, ops, s, part, sizeof part))
		return -1;
	snprintf(dev, sizeof dev, "%s/%s", env->dev_dir, part);
	return mount_any(env, ops, dev, dir, 1) && mount_any(env, ops, dev, dir, 0) ? -1 : 0;
}

/* ---- builds --------------------------------------------------------------------------- */

static void read_prop(const char *text, const char *key, char *out, size_t cap)
{
	size_t n = strlen(key);
	for (const char *line = text; line && *line; line = strchr(line, '\n') ? strchr(line, '\n') + 1 : NULL) {
		if (strncmp(line, key, n) || line[n] != '=')
			continue;
		snprintf(out, cap, "%.*s", (int)strcspn(line + n + 1, "\n"), line + n + 1);
		return;
	}
}

void parse_build_prop(const char *text, struct build_info *out)
{
	char utc[32] = "";
	*out = (struct build_info){ 0 };
	read_prop(text, "ro.build.date.utc", utc, sizeof utc);
	out->utc = strtoull(utc, NULL, 10);
	read_prop(text, "ro.build.display.id", out->version, sizeof out->version);
	read_prop(text, "ro.lineage.display.version", out->version, sizeof out->version);
	read_prop(text, "ro.system.build.date.utc", out->build, sizeof out->build);
}

static int read_build_file(const char *path, struct build_info *out)
{
	static char text[64 * 1024];
	FILE *f = fopen(path, "r");
	size_t n = f ? fread(text, 1, sizeof text - 1, f) : 0;
	text[n] = 0;
	if (f)
		fclose(f);
	parse_build_prop(text, out);
	return f ? 0 : -1;
}

/* ---- the running system's flavor ------------------------------------------------------ */

/* Relative to the system root (where build.prop is); product and system_ext live inside it. microG's
 * FakeStore also answers to com.android.vending, so the Play Store is told by its own folder. The google-apps
 * add-on puts Phonesky over a microG system, which is still the microG edition and gets the microG update (a full
 * Google apps update would put its own copy of the Google apps under the add-on's older one): its folder comes
 * first. */
static const struct {
	const char *dir;
	const char *flavor;
} FLAVOR_MARKS[] = {
	{ "product/etc/pc-addons/google-apps", "microg" },
	{ "product/priv-app/Phonesky", "gapps" },  { "system_ext/priv-app/Phonesky", "gapps" },
	{ "priv-app/Phonesky", "gapps" },	   { "product/priv-app/GmsCore", "microg" },
	{ "system_ext/priv-app/GmsCore", "microg" }, { "priv-app/GmsCore", "microg" },
};

const char *find_running_flavor(const struct sys_env *env)
{
	char root[PATH_MAX], path[PATH_MAX * 2];
	snprintf(root, sizeof root, "%s", env->build_prop);
	*(strrchr(root, '/') ? strrchr(root, '/') : root) = 0;
	for (size_t i = 0; i < sizeof FLAVOR_MARKS / sizeof *FLAVOR_MARKS; i++) {
		snprintf(path, sizeof path, "%s/%s", root, FLAVOR_MARKS[i].dir);
		if (is_dir(path))
			return FLAVOR_MARKS[i].flavor;
	}
	return "none";
}

/* ---- an installed system -------------------------------------------------------------- */

static void parse_install_id(const char *cmdline, char *out, size_t cap)
{
	char buf[4096];
	out[0] = 0;
	snprintf(buf, sizeof buf, "%s", cmdline);
	for (char *save = NULL, *w = strtok_r(buf, " \t\n", &save); w; w = strtok_r(NULL, " \t\n", &save))
		if (!strncmp(w, "pc.id=", 6))
			snprintf(out, cap, "%s", w + 6);
}

static int is_previous_cmdline(const char *cmdline)
{
	char buf[4096];
	int previous = 0;
	snprintf(buf, sizeof buf, "%s", cmdline);
	for (char *save = NULL, *w = strtok_r(buf, " \t\n", &save); w; w = strtok_r(NULL, " \t\n", &save))
		previous |= !strcmp(w, "pc.previous=1");
	return previous;
}

/* The device mounted on mountpoint in mountinfo; the last mount there wins. */
static int parse_mount_device(const char *mountinfo, const char *mountpoint, unsigned *major, unsigned *minor)
{
	int found = -1;
	for (const char *line = mountinfo; line && *line; line = strchr(line, '\n') ? strchr(line, '\n') + 1 : NULL) {
		unsigned maj, min;
		char point[64];
		if (sscanf(line, "%*u %*u %u:%u %*s %63s", &maj, &min, point) != 3 || strcmp(point, mountpoint))
			continue;
		*major = maj;
		*minor = min;
		found = 0;
	}
	return found;
}

/* The device the mountpoint was mounted from, as mountinfo names it: "... - btrfs /dev/nvme0n1p3 ...". */
static int parse_mount_source(const char *mountinfo, const char *mountpoint, char *out, size_t cap)
{
	int found = -1;
	for (const char *line = mountinfo; line && *line; line = strchr(line, '\n') ? strchr(line, '\n') + 1 : NULL) {
		char point[64], source[64];
		const char *end = strchr(line, '\n'), *dash = strstr(line, " - ");
		if (sscanf(line, "%*u %*u %*s %*s %63s", point) != 1 || strcmp(point, mountpoint))
			continue;
		if (!dash || (end && dash > end) || sscanf(dash, " - %*s /dev/%63s", source) != 1)
			continue;
		snprintf(out, cap, "%s", strrchr(source, '/') ? strrchr(source, '/') + 1 : source);
		found = 0;
	}
	return found;
}

/* btrfs has device numbers of its own (0:NN), which name no disk: the partition is what one of the install
 * folder's mounts came from. Loop devices are images in it. */
static int find_mounted_partition(const struct sys_env *env, const char *mountinfo, char *out, size_t cap)
{
	static const char *const POINTS[] = { "/", "/data", "/metadata" };
	for (size_t i = 0; i < sizeof POINTS / sizeof *POINTS; i++) {
		char path[PATH_MAX];
		if (parse_mount_source(mountinfo, POINTS[i], out, cap) || !strncmp(out, "loop", 4))
			continue;
		snprintf(path, sizeof path, "%s/class/block/%s", env->sysfs, out);
		if (!access(path, F_OK))
			return 0;
	}
	return -1;
}

/* / is system.img through a loop device, or the system/ folder bound from the partition itself. With patches
 * or add-ons / is an overlay, which has no disk behind it: /data then tells the partition, since the user data
 * (userdata/ or data.img) always lives in the install folder too. */
static int find_root_partition(const struct sys_env *env, const struct sys_ops *ops, const char *mountinfo,
			       char *out, size_t cap)
{
	unsigned major = 0, minor = 0;
	char loop[32];
	if (parse_root_device(mountinfo, &major, &minor))
		return -1;
	if (major == 0 && parse_mount_device(mountinfo, "/data", &major, &minor))
		return -1;
	snprintf(loop, sizeof loop, "loop%u", minor);
	if (major == LOOP_MAJOR && ops->find_loop_backing(env, loop, &major, &minor))
		return -1;
	if (!read_device_name(env, major, minor, out, cap))
		return 0;
	return find_mounted_partition(env, mountinfo, out, cap);
}

int find_running_install(const struct sys_env *env, const struct sys_ops *ops, struct running_install *out)
{
	static char text[64 * 1024];
	*out = (struct running_install){ 0 };
	if (read_text(env->cmdline, text, sizeof text) || parse_live_cmdline(text, out->folder, sizeof out->folder))
		return -1;
	parse_install_id(text, out->id, sizeof out->id);
	out->is_previous = is_previous_cmdline(text);
	if (read_lines(env->mountinfo, text, sizeof text) || find_root_partition(env, ops, text, out->part, sizeof out->part))
		return -1;
	read_build_file(env->build_prop, &out->build);
	return 0;
}

/* ---- a live USB drive plugged into an installed system -------------------------------- */

static int is_live_folder(const char *dir)
{
	char path[PATH_MAX + 32];
	snprintf(path, sizeof path, "%s/install-live.id", dir);
	return is_file(path);
}

static int try_usb_source(const struct sys_env *env, const struct sys_ops *ops, const struct partition *p,
			  struct live_source *out)
{
	*out = (struct live_source){ 0 };
	snprintf(out->name, sizeof out->name, "%s", p->name);
	snprintf(out->disk, sizeof out->disk, "%s", p->disk);
	snprintf(out->folder, sizeof out->folder, "%s", LIVE_FOLDER);
	if (mount_live_source(env, ops, out))
		return -1;
	if (is_live_folder(out->dir))
		return 0;
	char mnt[PATH_MAX / 2];
	build_source_mount(mnt, sizeof mnt, env);
	ops->umount(env, mnt);
	return -1;
}

int find_usb_source(const struct sys_env *env, const struct sys_ops *ops, const struct partition *parts, int count,
		    const char *skip, struct live_source *out)
{
	char mnt[PATH_MAX / 2];
	build_source_mount(mnt, sizeof mnt, env);
	for (int i = 0; i < count; i++) {
		if (!strcmp(parts[i].name, skip))
			continue;
		if (!try_usb_source(env, ops, &parts[i], out))
			return 0;
		ops->umount(env, mnt);
	}
	return -1;
}

int read_source_build(const struct sys_env *env, const struct sys_ops *ops, const struct live_source *s,
		      struct build_info *out)
{
	char image[PATH_MAX + 16], mnt[PATH_MAX / 2], prop[PATH_MAX];
	snprintf(image, sizeof image, "%s/system.img", s->dir);
	snprintf(mnt, sizeof mnt, "%s/image", env->work);
	make_dirs(mnt, 0700);
	if (ops->mount_image(env, image, mnt))
		return -1;
	snprintf(prop, sizeof prop, "%s/system/build.prop", mnt);
	int failed = read_build_file(prop, out);
	ops->umount(env, mnt);
	return failed;
}
