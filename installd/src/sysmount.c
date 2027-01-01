#include "sysmount.h"

#include <errno.h>
#include <stddef.h>
#include <sys/mount.h>

#define MOUNT_FLAGS (MS_NOATIME | MS_NODEV | MS_NOSUID)

/* The kernel will not change a mounted file system between read-only and read-write with a second mount (EBUSY, "would
 * change RO state"). Then the partition is mounted the way it is held and switched, indexed by read_only:
 * - wanted read-write, held read-only (#630): the file system itself becomes writable;
 * - wanted read-only, held read-write, e.g. fwupd's ESP on /mnt/vendor/pc-esp (#781): a bind remount makes only this
 *   mount read-only, and the holder keeps writing. */
static const struct {
	unsigned long held;
	unsigned long change;
} SWITCHES[] = {
	{ MS_RDONLY, MS_REMOUNT },
	{ 0, MS_REMOUNT | MS_BIND | MS_RDONLY },
};

static int mount_held_other_way(const struct mount_calls *c, const char *dev, const char *dir, const char *fs,
				int read_only)
{
	if (c->mount(dev, dir, fs, MOUNT_FLAGS | SWITCHES[read_only].held, NULL))
		return -1;
	if (!c->mount(NULL, dir, NULL, MOUNT_FLAGS | SWITCHES[read_only].change, NULL))
		return 0;
	int error = errno;
	c->umount2(dir, 0);
	errno = error;
	return -1;
}

int mount_shared(const struct mount_calls *c, const char *dev, const char *dir, const char *fs, int read_only)
{
	read_only = read_only != 0;
	if (!c->mount(dev, dir, fs, MOUNT_FLAGS | (read_only ? MS_RDONLY : 0), NULL))
		return 0;
	return errno == EBUSY ? mount_held_other_way(c, dev, dir, fs, read_only) : -1;
}
