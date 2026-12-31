#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/loop.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mount.h>
#include <sys/random.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <sys/vfs.h>
#include <sys/wait.h>
#include <unistd.h>

#include "efiboot.h"
#include "sysops.h"

#define MOUNT_FLAGS (MS_NOATIME | MS_NODEV | MS_NOSUID)

/* SELinux labels for what pc-installd mounts (device/pc/pc_x86_64 PcInstaller sepolicy, pc_installd.te). A file
 * system without labels of its own (vfat, exfat, ntfs3, iso9660) gets pc_install_file for every file (context=). One
 * that keeps labels (ext4, f2fs, btrfs, xfs, erofs) keeps them, and a file with none (a partition made by another
 * system) reads as pc_install_file (defcontext=): an install in folder form still gives each copied file the label it
 * has in the system image. Without SELinux (the host tests) the mount is tried again without the option. */
#define INSTALL_FILE_LABEL "u:object_r:pc_install_file:s0"

static const char *find_label_option(const char *fs)
{
	static const char *const LABELED[] = { "ext4", "f2fs", "btrfs", "xfs", "erofs" };
	for (size_t i = 0; fs && i < sizeof LABELED / sizeof *LABELED; i++)
		if (!strcmp(fs, LABELED[i]))
			return "defcontext=" INSTALL_FILE_LABEL;
	return "context=" INSTALL_FILE_LABEL;
}

static int mount_labeled(const char *dev, const char *dir, const char *fs, unsigned long flags)
{
	if (!mount(dev, dir, fs, flags, find_label_option(fs)))
		return 0;
	return errno == EINVAL ? mount(dev, dir, fs, flags, NULL) : -1;
}

/* The kernel will not change a mounted file system between read-only and read-write with a second mount (EBUSY, "would
 * change RO state"): a partition someone holds read-only is mounted read-only here too, then made writable (#630). */
static int mount_held_read_only(const char *dev, const char *dir, const char *fs)
{
	if (mount_labeled(dev, dir, fs, MOUNT_FLAGS | MS_RDONLY))
		return -1;
	if (!mount(NULL, dir, NULL, MS_REMOUNT | MOUNT_FLAGS, NULL))
		return 0;
	int error = errno;
	umount2(dir, 0);
	errno = error;
	return -1;
}

static int linux_mount(const struct sys_env *env, const char *dev, const char *dir, const char *fs, int read_only)
{
	(void)env;
	if (!mount_labeled(dev, dir, fs, MOUNT_FLAGS | (read_only ? MS_RDONLY : 0)))
		return 0;
	return errno == EBUSY && !read_only ? mount_held_read_only(dev, dir, fs) : -1;
}

static int linux_umount(const struct sys_env *env, const char *dir)
{
	(void)env;
	return umount2(dir, 0) && umount2(dir, MNT_DETACH) ? -1 : 0;
}

/* Read-only and cleared on the last close or unmount, like pc-init's. */
/* A loop device made by LOOP_CTL_GET_FREE gets its node from ueventd a moment later. */
#define NODE_TRIES 50
#define NODE_WAIT_US 20000
/* 512-byte blocks whatever disk holds the image: on the live USB/CD it is 2048 and ext4 then cannot
 * read its 1024-byte superblock. */
#define LOOP_BLOCK_SIZE 512

static int open_when_present(const char *path, int flags)
{
	for (int i = 0; i < NODE_TRIES; i++) {
		int fd = open(path, flags);
		if (fd >= 0 || errno != ENOENT)
			return fd;
		usleep(NODE_WAIT_US);
	}
	return -1;
}

/* The loop device clears itself on last close (LO_FLAGS_AUTOCLEAR): its fd stays open until the
 * image is mounted, and the mount then holds it until umount. */
static int mount_image_as(const struct sys_env *env, const char *file, const char *dir, int read_only)
{
	int ctl = open("/dev/loop-control", O_RDWR | O_CLOEXEC);
	int n = ctl >= 0 ? ioctl(ctl, LOOP_CTL_GET_FREE) : -1;
	if (ctl >= 0)
		close(ctl);
	if (n < 0)
		return -1;
	char dev[64];
	snprintf(dev, sizeof dev, "%s/loop%d", env->dev_dir, n);
	int access = read_only ? O_RDONLY : O_RDWR;
	int backing = open(file, access | O_CLOEXEC);
	int loop = open_when_present(dev, access | O_CLOEXEC);
	struct loop_config cfg = { .fd = (unsigned)backing,
				   .block_size = LOOP_BLOCK_SIZE,
				   .info = { .lo_flags = LO_FLAGS_AUTOCLEAR | (read_only ? LO_FLAGS_READ_ONLY : 0) } };
	int attached = backing >= 0 && loop >= 0 && !ioctl(loop, LOOP_CONFIGURE, &cfg);
	if (backing >= 0)
		close(backing);
	/* The built system is ext4; the ISO's copy may be EROFS, compressed (pc-init tries the same list). */
	static const char *const TYPES[] = { "ext4", "erofs" };
	int mounted = 0;
	for (size_t i = 0; attached && !mounted && i < sizeof TYPES / sizeof *TYPES; i++)
		mounted = !linux_mount(env, dev, dir, TYPES[i], read_only);
	if (loop >= 0)
		close(loop);
	return mounted ? 0 : -1;
}

static int linux_mount_image(const struct sys_env *env, const char *file, const char *dir)
{
	return mount_image_as(env, file, dir, 1);
}

static int linux_mount_image_rw(const struct sys_env *env, const char *file, const char *dir)
{
	return mount_image_as(env, file, dir, 0);
}

static int linux_find_loop_backing(const struct sys_env *env, const char *loop_name, unsigned *major_out,
				   unsigned *minor_out)
{
	char dev[256];
	struct loop_info64 info;
	snprintf(dev, sizeof dev, "%s/%s", env->dev_dir, loop_name);
	int fd = open(dev, O_RDONLY | O_CLOEXEC);
	int failed = fd < 0 || ioctl(fd, LOOP_GET_STATUS64, &info);
	if (fd >= 0)
		close(fd);
	if (failed)
		return -1;
	/* lo_device is the device of the file system that holds the backing file. When the backing file is a device
	 * node (pc-init's loop device on the whole stick, #510), that is the tmpfs of /dev (major 0), and the disk itself is
	 * lo_rdevice: reading lo_device there lost the live drive, and the stick's EFI partition was taken for the
	 * ESP (#435). */
	dev_t backing = info.lo_rdevice ? (dev_t)info.lo_rdevice : (dev_t)info.lo_device;
	*major_out = major(backing);
	*minor_out = minor(backing);
	return 0;
}

static int linux_make_ext4(const struct sys_env *env, const char *image)
{
	pid_t pid = fork();
	if (pid == 0) {
		/* fs-verity on Android's data: apps are installed with verified files (#123). encrypt: the data holds
		 * encrypted files (file-based encryption, protected by each person's PIN or password, #186); the system turns
		 * it on for new data only (device/pc/pc_x86_64 rootdir/pc-crypto.sh). */
		execlp(env->mke2fs, env->mke2fs, "-q", "-F", "-t", "ext4", "-b", "4096", "-O", "verity,encrypt", "-L", "data",
		       image, (char *)NULL);
		_exit(127);
	}
	int status = 0;
	return pid > 0 && waitpid(pid, &status, 0) == pid && WIFEXITED(status) && !WEXITSTATUS(status) ? 0 : -1;
}

static int linux_enable_features(const struct sys_env *env, const char *dev, const char *features)
{
	pid_t pid = fork();
	if (pid == 0) {
		execlp(env->tune2fs, env->tune2fs, "-O", features, dev, (char *)NULL);
		_exit(127);
	}
	int status = 0;
	return pid > 0 && waitpid(pid, &status, 0) == pid && WIFEXITED(status) && !WEXITSTATUS(status) ? 0 : -1;
}

#define EFIVARFS_MAGIC 0xde5e81e4

static int linux_mount_efivars(const struct sys_env *env)
{
	struct statfs st;
	if (!statfs(env->efivars, &st) && (unsigned long)st.f_type == EFIVARFS_MAGIC)
		return 0;
	return mount("efivarfs", env->efivars, "efivarfs", MS_NOSUID | MS_NODEV | MS_NOEXEC, NULL);
}

static int linux_fill_random(const struct sys_env *env, void *buf, size_t len)
{
	(void)env;
	return getrandom(buf, len, 0) == (ssize_t)len ? 0 : -1;
}

static const struct sys_ops LINUX_OPS = { linux_mount, linux_umount, linux_mount_image, linux_find_loop_backing,
					  linux_make_ext4, linux_mount_efivars, linux_fill_random, linux_enable_features,
					  linux_mount_image_rw };

static const struct sys_env LINUX_ENV = { "/sys", "/dev/block", EFIVARS_DIR, "/mnt/pc-installd",
					  "/proc/self/mountinfo", "/proc/cmdline", "/system/bin/mke2fs",
					  "/system/build.prop", "/system/bin/tune2fs" };

const struct sys_env *linux_sys_env(void) { return &LINUX_ENV; }
const struct sys_ops *linux_sys_ops(void) { return &LINUX_OPS; }
