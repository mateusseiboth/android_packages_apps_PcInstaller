/* Small file helpers shared by the sysfs and procfs readers. */
#pragma once
#include <stddef.h>

/* The first line of a small text file, without its newline (sysfs values, the kernel command line); -1
 * when missing. */
int read_text(const char *path, char *out, size_t cap);
/* The whole file, every line (procfs tables such as mountinfo, which come in several reads). */
int read_lines(const char *path, char *out, size_t cap);
int read_u64(const char *path, unsigned long long *out);
int is_dir(const char *path);
int is_file(const char *path);
/* Writes text to path.tmp, then renames it over path. */
int save_text_file(const char *path, const char *text);

/* Writes the file system of path to disk and, on ext4, checkpoints its journal (GRUB does not replay the
 * journal: a kernel renamed in just before a restart would still look like the old one to it). */
void checkpoint_fs(const char *path);
/* write() until done; -1 on an error (errno set). */
int write_all(int fd, const void *buf, size_t len);
/* mkdir -p */
int make_dirs(const char *path, unsigned mode);
/* A whole small file (at most max bytes) into a malloc'd buffer; -1 when missing or larger. */
int load_file(const char *path, size_t max, unsigned char **data, size_t *len);
/* Root, or the system app (android.uid.system) of any user: HSUM runs it as user 10 (uid 1001000). */
int is_trusted_uid(unsigned uid);
/* One line on stderr, which init sends to the kernel log (stdio_to_kmsg in pc-installd.rc). */
void log_line(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
