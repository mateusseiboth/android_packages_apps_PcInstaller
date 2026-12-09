#include "grubenv.h"

#include <ctype.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

#define HEADER "# GRUB Environment Block\n"
#define HEADER_LEN (sizeof HEADER - 1)

void build_grubenv(char *out)
{
	memset(out, '#', GRUBENV_SIZE);
	memcpy(out, HEADER, HEADER_LEN);
	out[GRUBENV_SIZE] = 0;
}

/* block holds GRUBENV_SIZE + 1 bytes; a file of another size is not a block GRUB can rewrite. */
static int load_block(const char *path, char *block)
{
	int fd = open(path, O_RDONLY | O_CLOEXEC);
	ssize_t n = fd < 0 ? -1 : read(fd, block, GRUBENV_SIZE + 1);
	if (fd >= 0)
		close(fd);
	block[n == GRUBENV_SIZE ? GRUBENV_SIZE : 0] = 0;
	return n == GRUBENV_SIZE && !strncmp(block, HEADER, HEADER_LEN) ? 0 : -1;
}

int is_grubenv(const char *path)
{
	char block[GRUBENV_SIZE + 1];
	return !load_block(path, block);
}

/* The name=value lines follow the header; the '#' padding ends them. NULL past the last one. */
static const char *find_next_line(const char *p)
{
	return *p && *p != '#' && strchr(p, '\n') ? p : NULL;
}

static int is_line_of(const char *line, const char *name)
{
	size_t n = strlen(name);
	return !strncmp(line, name, n) && line[n] == '=';
}

int read_grubenv_var(const char *path, const char *name, char *out, size_t cap)
{
	char block[GRUBENV_SIZE + 1];
	if (load_block(path, block))
		return -1;
	for (const char *p = find_next_line(block + HEADER_LEN); p; p = find_next_line(strchr(p, '\n') + 1)) {
		if (!is_line_of(p, name))
			continue;
		const char *value = p + strlen(name) + 1;
		snprintf(out, cap, "%.*s", (int)strcspn(value, "\n"), value);
		return 0;
	}
	return -1;
}

/* What GRUB writes without escaping: a variable name, and printable text without a backslash. */
static int is_plain(const char *name, const char *value)
{
	for (const char *c = name; *c; c++)
		if (!isalnum((unsigned char)*c) && *c != '_')
			return 0;
	for (const char *c = value ? value : ""; *c; c++)
		if (*c < 0x20 || *c > 0x7e || *c == '\\')
			return 0;
	return *name != 0;
}

/* The block with name's line left out and, with a value, written again after the others. */
static int build_block(const char *old, const char *name, const char *value, char *out)
{
	char lines[GRUBENV_SIZE + 1] = "";
	size_t used = 0;
	for (const char *p = find_next_line(old + HEADER_LEN); p; p = find_next_line(strchr(p, '\n') + 1)) {
		size_t n = strcspn(p, "\n") + 1;
		if (is_line_of(p, name) || used + n >= sizeof lines)
			continue;
		memcpy(lines + used, p, n);
		used += n;
	}
	lines[used] = 0;
	int n = value ? snprintf(lines + used, sizeof lines - used, "%s=%s\n", name, value) : 0;
	used += n > 0 ? (size_t)n : 0;
	build_grubenv(out);
	if (n < 0 || HEADER_LEN + used > GRUBENV_SIZE)
		return -1;
	memcpy(out + HEADER_LEN, lines, used);
	return 0;
}

/* In place, like GRUB: the file keeps its blocks on the disk. */
static int write_block(const char *path, const char *block)
{
	int fd = open(path, O_WRONLY | O_CLOEXEC);
	int failed = fd < 0 || pwrite(fd, block, GRUBENV_SIZE, 0) != GRUBENV_SIZE || fsync(fd);
	if (fd >= 0)
		close(fd);
	return failed ? -1 : 0;
}

int save_grubenv_var(const char *path, const char *name, const char *value)
{
	char old[GRUBENV_SIZE + 1], block[GRUBENV_SIZE + 1];
	if (!is_plain(name, value) || load_block(path, old) || build_block(old, name, value, block))
		return -1;
	return memcmp(old, block, GRUBENV_SIZE) ? write_block(path, block) : 0;
}
