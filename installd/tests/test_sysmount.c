/* A partition mounted elsewhere the other way, read-only or read-write: the kernel refuses a second mount that would change
 * its state (EBUSY), so it is mounted the way it is held and this mount alone is switched (#630, #781). */
#include <errno.h>
#include <sys/mount.h>

#include "check.h"
#include "sysmount.h"

#define MOUNT_FLAGS (MS_NOATIME | MS_NODEV | MS_NOSUID)

/* One block device, as the kernel sees it: whether someone holds it and how, and what this mount point became. */
static struct {
	int is_held;
	int is_held_read_only;
	int is_mounted;
	int is_mount_read_only;
	int fails_remount;
	int mount_error;
	int umounts;
	int calls;
} k;

static void reset_kernel(int is_held, int is_held_read_only)
{
	k = (typeof(k)){ 0 };
	k.is_held = is_held;
	k.is_held_read_only = is_held_read_only;
}

static int remount(unsigned long flags)
{
	if (k.fails_remount) {
		errno = EPERM;
		return -1;
	}
	k.is_mount_read_only = (flags & MS_RDONLY) != 0;
	/* Without MS_BIND the file system itself changes, for every mount of it. */
	if (!(flags & MS_BIND))
		k.is_held_read_only = k.is_mount_read_only;
	return 0;
}

static int fake_sys_mount(const char *dev, const char *dir, const char *fs, unsigned long flags, const void *data)
{
	(void)dev, (void)dir, (void)fs, (void)data;
	k.calls++;
	int is_read_only = (flags & MS_RDONLY) != 0;
	if (flags & MS_REMOUNT)
		return remount(flags);
	if (k.mount_error) {
		errno = k.mount_error;
		return -1;
	}
	if (k.is_held && k.is_held_read_only != is_read_only) {
		errno = EBUSY;
		return -1;
	}
	k.is_mounted = 1;
	k.is_mount_read_only = is_read_only;
	return 0;
}

static int fake_sys_umount2(const char *dir, int flags)
{
	(void)dir, (void)flags;
	k.umounts++;
	k.is_mounted = 0;
	return 0;
}

static const struct mount_calls FAKE_CALLS = { fake_sys_mount, fake_sys_umount2 };

static int mount_as(int read_only) { return mount_shared(&FAKE_CALLS, "/dev/block/sda1", "/work/probe", "vfat", read_only); }

static void a_free_partition_mounts_at_once(void)
{
	reset_kernel(0, 0);
	CHECK(!mount_as(1));
	CHECK(k.is_mounted && k.is_mount_read_only);
	CHECK(k.calls == 1);
}

/* fwupd's ESP (/mnt/vendor/pc-esp) is read-write: the boot menu scan mounts it read-only and must still see it (#781). */
static void held_read_write_mounts_read_only_without_touching_the_holder(void)
{
	reset_kernel(1, 0);
	CHECK(!mount_as(1));
	CHECK(k.is_mounted && k.is_mount_read_only);
	CHECK(!k.is_held_read_only);
}

static void held_read_only_mounts_read_write(void)
{
	reset_kernel(1, 1);
	CHECK(!mount_as(0));
	CHECK(k.is_mounted && !k.is_mount_read_only);
}

static void a_failed_switch_leaves_nothing_mounted(void)
{
	reset_kernel(1, 0);
	k.fails_remount = 1;
	CHECK(mount_as(1) == -1);
	CHECK(errno == EPERM);
	CHECK(!k.is_mounted && k.umounts == 1);
}

static void other_errors_are_not_retried(void)
{
	reset_kernel(0, 0);
	k.mount_error = EINVAL;
	CHECK(mount_as(1) == -1);
	CHECK(errno == EINVAL);
	CHECK(k.calls == 1);
}

int main(void)
{
	RUN(a_free_partition_mounts_at_once);
	RUN(held_read_write_mounts_read_only_without_touching_the_holder);
	RUN(held_read_only_mounts_read_write);
	RUN(a_failed_switch_leaves_nothing_mounted);
	RUN(other_errors_are_not_retried);
	return CHECK_DONE();
}
