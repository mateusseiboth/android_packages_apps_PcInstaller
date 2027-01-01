#include "efifiles.h"

#include <limits.h>
#include <stdio.h>
#include <sys/stat.h>
#include <unistd.h>

#include "treecopy.h"
#include "util.h"

struct copy {
	const char *from; /* in the live source folder */
	const char *to;
};

static const struct copy MENU_FILES[] = {
	{ "shimx64.efi", "shimx64.efi" },
	{ "mmx64.efi", "mmx64.efi" },
	{ "grubx64.efi", "grubx64.efi" },
	{ "ENROLL_THIS_KEY_IN_MOKMANAGER.der", "ENROLL_THIS_KEY_IN_MOKMANAGER.der" },
};

static const struct copy FALLBACK_FILES[] = {
	{ "shimx64.efi", "BOOTX64.EFI" },
	{ "grubx64.efi", "grubx64.efi" },
	{ "mmx64.efi", "mmx64.efi" },
};

static const struct copy IA32_MENU_FILES[] = {
	{ EFI_IA32_GRUB, EFI_IA32_GRUB },
};

static const struct copy IA32_FALLBACK_FILES[] = {
	{ EFI_IA32_GRUB, EFI_IA32_FALLBACK },
};

#define COUNT(a) (sizeof a / sizeof *a)

static const char *build_path(const char *dir, const char *sub, const char *name)
{
	static char out[4][PATH_MAX];
	static int next;
	char *p = out[next++ % 4];
	snprintf(p, PATH_MAX, "%s/%s/%s", dir, sub, name);
	return p;
}

static int copy_all(const char *src_dir, const char *esp, const char *sub, const struct copy *files, size_t count)
{
	char dir[PATH_MAX];
	snprintf(dir, sizeof dir, "%s/%s", esp, sub);
	if (make_dirs(dir, 0755))
		return -1;
	for (size_t i = 0; i < count; i++) {
		char from[PATH_MAX];
		snprintf(from, sizeof from, "%s/%s", src_dir, files[i].from);
		if (copy_file(from, build_path(esp, sub, files[i].to), NULL, NULL))
			return -1;
	}
	return 0;
}

static int is_same_file(const char *a, const char *b)
{
	FILE *fa = fopen(a, "rb"), *fb = fopen(b, "rb");
	int same = fa && fb;
	for (int ca = 0, cb = 0; same && ca != EOF; same = ca == cb) {
		ca = fgetc(fa);
		cb = fgetc(fb);
	}
	if (fa)
		fclose(fa);
	if (fb)
		fclose(fb);
	return same;
}

int save_efi_files(const char *src_dir, const char *esp)
{
	return copy_all(src_dir, esp, EFI_MENU_DIR, MENU_FILES, COUNT(MENU_FILES));
}

/* Never by shim alone: other systems ship the very same signed shim. */
int is_our_fallback(const char *esp)
{
	const char *ours = build_path(esp, EFI_MENU_DIR, "grubx64.efi");
	return is_same_file(build_path(esp, EFI_FALLBACK_DIR, "BOOTX64.EFI"), ours) ||
	       is_same_file(build_path(esp, EFI_FALLBACK_DIR, "grubx64.efi"), ours);
}

int is_fallback_free(const char *esp)
{
	struct stat st;
	return lstat(build_path(esp, EFI_FALLBACK_DIR, "BOOTX64.EFI"), &st) || is_our_fallback(esp);
}

/*
 * GRUB started from EFI/BOOT looks for its grub.cfg there, not in EFI/LineageOS: with Secure Boot on,
 * firmware such as the Surface's boots the fallback path and stopped at the grub> prompt (#137).
 */
static const char FALLBACK_MENU[] = "search --no-floppy --set=root --file /" EFI_MENU_DIR "/grub.cfg\n"
				    "configfile /" EFI_MENU_DIR "/grub.cfg\n";

int save_fallback_menu(const char *esp)
{
	return save_text_file(build_path(esp, EFI_FALLBACK_DIR, "grub.cfg"), FALLBACK_MENU);
}

int save_fallback_files(const char *src_dir, const char *esp)
{
	return copy_all(src_dir, esp, EFI_FALLBACK_DIR, FALLBACK_FILES, COUNT(FALLBACK_FILES)) ||
	       save_fallback_menu(esp) ? -1 : 0;
}

/* grub.cfg, the entries, grubenv, boot-menu.conf, EFI/BOOT/grub.cfg and their directories. */
#define MENU_ROOM (1ull << 20)

static unsigned long long find_file_bytes(const char *path, unsigned long long cluster)
{
	struct stat st;
	return stat(path, &st) ? 0 : ((unsigned long long)st.st_size + cluster - 1) / cluster * cluster;
}

static unsigned long long find_copy_need(const char *src_dir, const char *esp, const char *sub, const struct copy *files,
					 size_t count, unsigned long long cluster)
{
	unsigned long long need = 0;
	for (size_t i = 0; i < count; i++) {
		char from[PATH_MAX];
		snprintf(from, sizeof from, "%s/%s", src_dir, files[i].from);
		unsigned long long add = find_file_bytes(from, cluster), have = find_file_bytes(build_path(esp, sub, files[i].to), cluster);
		need += add > have ? add - have : 0;
	}
	return need;
}

unsigned long long find_efi_need(const char *src_dir, const char *esp, int with_fallback, unsigned long long cluster)
{
	cluster = cluster ? cluster : 512;
	unsigned long long fallback = with_fallback ? find_copy_need(src_dir, esp, EFI_FALLBACK_DIR, FALLBACK_FILES,
								      COUNT(FALLBACK_FILES), cluster) : 0;
	return find_copy_need(src_dir, esp, EFI_MENU_DIR, MENU_FILES, COUNT(MENU_FILES), cluster) + fallback + MENU_ROOM;
}

void remove_fallback_files(const char *esp)
{
	char dir[PATH_MAX];
	for (size_t i = 0; i < COUNT(FALLBACK_FILES); i++)
		unlink(build_path(esp, EFI_FALLBACK_DIR, FALLBACK_FILES[i].to));
	unlink(build_path(esp, EFI_FALLBACK_DIR, "grub.cfg"));
	snprintf(dir, sizeof dir, "%s/%s", esp, EFI_FALLBACK_DIR);
	rmdir(dir);
}

/* ---- 32-bit UEFI ----------------------------------------------------------------------- */

int is_efi_ia32(const char *sysfs)
{
	char path[PATH_MAX];
	unsigned long long bits = 0;
	snprintf(path, sizeof path, "%s/firmware/efi/fw_platform_size", sysfs);
	return !read_u64(path, &bits) && bits == 32;
}

static int is_our_ia32_fallback(const char *esp)
{
	return is_same_file(build_path(esp, EFI_FALLBACK_DIR, EFI_IA32_FALLBACK), build_path(esp, EFI_MENU_DIR, EFI_IA32_GRUB));
}

int is_ia32_fallback_free(const char *esp)
{
	struct stat st;
	return lstat(build_path(esp, EFI_FALLBACK_DIR, EFI_IA32_FALLBACK), &st) || is_our_ia32_fallback(esp);
}

int save_ia32_files(const char *src_dir, const char *esp, int with_fallback)
{
	if (copy_all(src_dir, esp, EFI_MENU_DIR, IA32_MENU_FILES, COUNT(IA32_MENU_FILES)))
		return -1;
	return with_fallback ? copy_all(src_dir, esp, EFI_FALLBACK_DIR, IA32_FALLBACK_FILES, COUNT(IA32_FALLBACK_FILES)) : 0;
}

unsigned long long find_ia32_need(const char *src_dir, const char *esp, int with_fallback, unsigned long long cluster)
{
	cluster = cluster ? cluster : 512;
	unsigned long long fallback = with_fallback ? find_copy_need(src_dir, esp, EFI_FALLBACK_DIR, IA32_FALLBACK_FILES,
								      COUNT(IA32_FALLBACK_FILES), cluster) : 0;
	return find_copy_need(src_dir, esp, EFI_MENU_DIR, IA32_MENU_FILES, COUNT(IA32_MENU_FILES), cluster) + fallback;
}

void remove_ia32_fallback(const char *esp)
{
	if (is_our_ia32_fallback(esp))
		unlink(build_path(esp, EFI_FALLBACK_DIR, EFI_IA32_FALLBACK));
}
