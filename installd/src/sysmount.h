/*
 * Mounting a partition that may already be mounted elsewhere (sysops_linux.c). The host tests pass fake system calls.
 */
#pragma once

struct mount_calls {
	int (*mount)(const char *dev, const char *dir, const char *fs, unsigned long flags, const void *data);
	int (*umount2)(const char *dir, int flags);
};

/* Mounts dev on dir read-only or read-write, also when someone holds it the other way; -1 with errno on failure. */
int mount_shared(const struct mount_calls *c, const char *dev, const char *dir, const char *fs, int read_only);
