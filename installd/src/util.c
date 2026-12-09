#define _GNU_SOURCE
#include "util.h"

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

int read_text(const char *path, char *out, size_t cap)
{
	int fd = open(path, O_RDONLY | O_CLOEXEC);
	ssize_t n = fd >= 0 ? read(fd, out, cap - 1) : -1;
	if (fd >= 0)
		close(fd);
	out[n > 0 ? n : 0] = 0;
	out[strcspn(out, "\n")] = 0;
	return n < 0 ? -1 : 0;
}

int read_lines(const char *path, char *out, size_t cap)
{
	int fd = open(path, O_RDONLY | O_CLOEXEC);
	if (fd < 0)
		return -1;
	size_t len = 0;
	ssize_t n;
	while (len < cap - 1 && (n = read(fd, out + len, cap - 1 - len)) > 0)
		len += (size_t)n;
	close(fd);
	out[len] = 0;
	return 0;
}

int read_u64(const char *path, unsigned long long *out)
{
	char text[32], *end = NULL;
	if (read_text(path, text, sizeof text) || !*text)
		return -1;
	*out = strtoull(text, &end, 10);
	return *end ? -1 : 0;
}

int is_dir(const char *path)
{
	struct stat st;
	return !stat(path, &st) && S_ISDIR(st.st_mode);
}

int is_file(const char *path)
{
	struct stat st;
	return !stat(path, &st) && S_ISREG(st.st_mode);
}

int make_dirs(const char *path, unsigned mode)
{
	char buf[PATH_MAX];
	snprintf(buf, sizeof buf, "%s", path);
	for (char *p = buf + 1; *p; p++) {
		if (*p != '/')
			continue;
		*p = 0;
		if (mkdir(buf, mode) && errno != EEXIST)
			return -1;
		*p = '/';
	}
	return mkdir(buf, mode) && errno != EEXIST ? -1 : 0;
}

int write_all(int fd, const void *buf, size_t len)
{
	const char *p = buf;
	while (len) {
		ssize_t n = write(fd, p, len);
		if (n < 0 && errno == EINTR)
			continue;
		if (n <= 0)
			return -1;
		p += n;
		len -= (size_t)n;
	}
	return 0;
}

int save_text_file(const char *path, const char *text)
{
	char tmp[PATH_MAX];
	snprintf(tmp, sizeof tmp, "%s.tmp", path);
	int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
	if (fd < 0)
		return -1;
	ssize_t n = write(fd, text, strlen(text));
	int failed = n != (ssize_t)strlen(text) || fsync(fd);
	failed = close(fd) || failed;
	return failed || rename(tmp, path) ? -1 : 0;
}

int load_file(const char *path, size_t max, unsigned char **data, size_t *len)
{
	int fd = open(path, O_RDONLY | O_CLOEXEC);
	unsigned char *buf = fd >= 0 ? malloc(max + 1) : NULL;
	size_t got = 0;
	for (ssize_t n = 1; buf && n > 0 && got <= max; got += n > 0 ? (size_t)n : 0)
		n = read(fd, buf + got, max + 1 - got);
	if (fd >= 0)
		close(fd);
	if (!buf || !got || got > max) {
		free(buf);
		return -1;
	}
	*data = buf;
	*len = got;
	return 0;
}

#define AID_SYSTEM 1000
#define AID_USER_OFFSET 100000

int is_trusted_uid(unsigned uid)
{
	return uid == 0 || uid % AID_USER_OFFSET == AID_SYSTEM;
}

#ifndef EXT4_IOC_CHECKPOINT
#define EXT4_IOC_CHECKPOINT _IOW('f', 43, unsigned int)
#endif

/* syncfs commits the journal; EXT4_IOC_CHECKPOINT then writes its blocks to their final place, where
 * GRUB's ext4 reader looks. Other file systems (FAT, NTFS, exFAT, btrfs, f2fs) have no ext4 journal:
 * syncfs is all they need, and the ioctl fails harmlessly. */
void checkpoint_fs(const char *path)
{
	int fd = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
	if (fd < 0)
		return;
	unsigned int flags = 0;
	if (syncfs(fd) || ioctl(fd, EXT4_IOC_CHECKPOINT, &flags))
		errno = 0;
	close(fd);
}

void log_line(const char *fmt, ...)
{
	va_list ap;
	va_start(ap, fmt);
	fputs("pc-installd: ", stderr);
	vfprintf(stderr, fmt, ap);
	fputc('\n', stderr);
	va_end(ap);
}
