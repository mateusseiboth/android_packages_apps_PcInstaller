#include "layout.h"

#include <limits.h>
#include <stdio.h>
#include <sys/stat.h>

#include "grubcfg.h"
#include "treecopy.h"

static const char *build_in(const char *dir, const char *name, const char *suffix)
{
	static char out[4][PATH_MAX];
	static int next;
	char *p = out[next++ % 4];
	snprintf(p, PATH_MAX, "%s/%s%s", dir, name, suffix);
	return p;
}

static int exists(const char *path)
{
	struct stat st;
	return !lstat(path, &st);
}

/* A staged update counts: after the next boot pc-init has made it the system and this one system.old. */
static const struct {
	const char *name;
	int flag;
} PREVIOUS_FILES[] = {
	{ "system.old.img", PREVIOUS_SYSTEM }, { "system.old", PREVIOUS_SYSTEM },
	{ SYSTEM_NEW_IMAGE, PREVIOUS_SYSTEM }, { SYSTEM_NEW_DIR, PREVIOUS_SYSTEM },
	{ KERNEL_OLD, PREVIOUS_KERNEL },	{ INITRD_OLD, PREVIOUS_INITRD },
};

int read_previous_flags(const char *dir)
{
	int flags = 0;
	for (size_t i = 0; i < sizeof PREVIOUS_FILES / sizeof *PREVIOUS_FILES; i++)
		flags |= exists(build_in(dir, PREVIOUS_FILES[i].name, "")) ? PREVIOUS_FILES[i].flag : 0;
	return flags;
}

int swap_in_file(const char *dir, const char *name, const char *old_name)
{
	const char *path = build_in(dir, name, "");
	if (old_name && (remove_tree(build_in(dir, old_name, "")) ||
			 (exists(path) && rename(path, build_in(dir, old_name, "")))))
		return -1;
	return rename(build_in(dir, name, ".tmp"), path) ? -1 : 0;
}

int restore_old_file(const char *dir, const char *name, const char *old_name)
{
	const char *old = build_in(dir, old_name, "");
	return exists(old) && rename(old, build_in(dir, name, "")) ? -1 : 0;
}

static const char *const STAGED[] = {
	SYSTEM_NEW_IMAGE, SYSTEM_NEW_IMAGE ".tmp", SYSTEM_NEW_DIR, SYSTEM_NEW_DIR ".tmp", KERNEL_FILE ".tmp",
	INITRD_FILE ".tmp", UPDATE_LOCALE,	   UPDATE_LOCALE ".tmp",
};

int remove_staged_update(const char *dir)
{
	int failed = 0;
	for (size_t i = 0; i < sizeof STAGED / sizeof *STAGED; i++)
		failed |= remove_tree(build_in(dir, STAGED[i], ""));
	return failed ? -1 : 0;
}

int remove_patches(const char *dir) { return remove_tree(build_in(dir, PATCHES_DIR, "")); }

int is_update_staged(const char *dir)
{
	return exists(build_in(dir, SYSTEM_NEW_IMAGE, "")) || exists(build_in(dir, SYSTEM_NEW_DIR, ""));
}

static int is_old_system_free(const char *dir, const struct previous_keep *keep)
{
	(void)dir;
	(void)keep;
	return 1;
}

static int is_old_kernel_free(const char *dir, const struct previous_keep *keep)
{
	return !keep->kernel_patched && !is_update_staged(dir);
}

static int is_old_initrd_free(const char *dir, const struct previous_keep *keep)
{
	return !keep->initrd_patched && !is_update_staged(dir);
}

static const struct {
	const char *name;
	int (*is_free)(const char *dir, const struct previous_keep *keep);
} PREVIOUS_REMOVABLE[PREVIOUS_FILES_MAX] = {
	{ "system.old.img", is_old_system_free },
	{ "system.old", is_old_system_free },
	{ KERNEL_OLD, is_old_kernel_free },
	{ INITRD_OLD, is_old_initrd_free },
};

int find_previous_files(const char *dir, const struct previous_keep *keep, const char *out[PREVIOUS_FILES_MAX])
{
	int count = 0;
	if (keep->is_previous)
		return 0;
	for (int i = 0; i < PREVIOUS_FILES_MAX; i++)
		if (exists(build_in(dir, PREVIOUS_REMOVABLE[i].name, "")) && PREVIOUS_REMOVABLE[i].is_free(dir, keep))
			out[count++] = PREVIOUS_REMOVABLE[i].name;
	return count;
}

unsigned long long measure_previous_files(const char *dir, const char *const *names, int count)
{
	unsigned long long total = 0;
	for (int i = 0; i < count; i++) {
		struct stat st;
		const char *path = build_in(dir, names[i], "");
		total += lstat(path, &st) ? 0 : S_ISDIR(st.st_mode) ? measure_tree(path) : (unsigned long long)st.st_size;
	}
	return total;
}
