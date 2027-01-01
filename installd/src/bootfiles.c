#define _GNU_SOURCE
#include "bootfiles.h"

#include <fcntl.h>
#include <limits.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "efifiles.h"
#include "sha256.h"
#include "tar.h"
#include "treecopy.h"
#include "util.h"

#define FILE_MAX (16u << 20)
#define FILE_MIN 4096
#define SHIM 0
#define MOKMANAGER 1
#define GRUB 2
#define CERT 3

const char *const BOOT_BUNDLE_FILES[BOOT_BUNDLE_FILE_COUNT] = {
	"shimx64.efi", "mmx64.efi", "grubx64.efi", "ENROLL_THIS_KEY_IN_MOKMANAGER.der",
};

const int GRUB_FONT_SIZES[GRUB_FONT_COUNT] = { 16, 24, 32, 40 };

const char *find_refresh_name(enum boot_refresh r)
{
	static const char *const NAMES[] = { "updated", "same", "not_ours", "other_key", "bad", "failed" };
	return NAMES[r];
}

/* ---- the bundle ----------------------------------------------------------------------- */

static int is_bundle_name(const char *name)
{
	for (int i = 0; i < BOOT_BUNDLE_FILE_COUNT; i++)
		if (!strcmp(name, BOOT_BUNDLE_FILES[i]))
			return 1;
	return 0;
}

static int save_member(struct tar_reader *t, const struct tar_member *m, const char *path)
{
	char buf[65536];
	ssize_t n;
	int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
	int failed = fd < 0;
	while (!failed && (n = read_tar_data(t, buf, sizeof buf)) > 0)
		failed = write_all(fd, buf, (size_t)n);
	failed = failed || n < 0;
	if (fd >= 0 && (fsync(fd) || close(fd)))
		failed = 1;
	(void)m;
	return failed ? -1 : 0;
}

int extract_boot_bundle(int fd, const char *dir)
{
	struct tar_reader t;
	struct tar_member m;
	int seen = 0, r;
	open_tar(&t, fd);
	if (make_dirs(dir, 0700))
		return -1;
	while ((r = read_tar_member(&t, &m)) == 0) {
		char path[PATH_MAX];
		if (!is_bundle_name(m.name) || !m.size || m.size > FILE_MAX)
			return -1;
		snprintf(path, sizeof path, "%s/%s", dir, m.name);
		if (save_member(&t, &m, path))
			return -1;
		seen++;
	}
	return r == 1 && seen == BOOT_BUNDLE_FILE_COUNT ? 0 : -1;
}

static const char *in_dir(const char *dir, const char *name)
{
	static char out[8][PATH_MAX];
	static int next;
	char *p = out[next++ % 8];
	snprintf(p, PATH_MAX, "%s/%s", dir, name);
	return p;
}

static uint32_t read_le32(const unsigned char *p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }

/* An x86-64 PE32+ program with a certificate table: unsigned files never start under Secure Boot. */
static int is_signed_efi_program(const unsigned char *d, size_t n)
{
	if (n < FILE_MIN || d[0] != 'M' || d[1] != 'Z')
		return 0;
	uint32_t pe = read_le32(d + 0x3c);
	if (pe > n - 0x200 || memcmp(d + pe, "PE\0\0", 4) || d[pe + 4] != 0x64 || d[pe + 5] != 0x86)
		return 0;
	const unsigned char *opt = d + pe + 24;
	if (opt[0] != 0x0b || opt[1] != 0x02)
		return 0;
	return read_le32(opt + 112 + 4 * 8) && read_le32(opt + 112 + 4 * 8 + 4);
}

static int load_whole(const char *path, unsigned char **data, size_t *len) { return load_file(path, FILE_MAX, data, len); }

/* 1 when both files exist and hold the same bytes. */
static int is_same_content(const char *a, const char *b)
{
	unsigned char *da = NULL, *db = NULL;
	size_t na = 0, nb = 0;
	int same = !load_whole(a, &da, &na) && !load_whole(b, &db, &nb) && na == nb && !memcmp(da, db, na);
	free(da);
	free(db);
	return same;
}

static int is_bundle_valid(const char *dir)
{
	for (int i = 0; i < CERT; i++) {
		unsigned char *d = NULL;
		size_t n = 0;
		int ok = !load_whole(in_dir(dir, BOOT_BUNDLE_FILES[i]), &d, &n) && is_signed_efi_program(d, n);
		free(d);
		if (!ok)
			return 0;
	}
	return is_file(in_dir(dir, BOOT_BUNDLE_FILES[CERT]));
}

static int put_file(const char *src, const char *dst);

int is_boot_bundle_kept(const char *keep_dir) { return is_bundle_valid(keep_dir); }

int keep_boot_bundle(const char *bundle_dir, const char *keep_dir)
{
	char fresh[PATH_MAX];
	snprintf(fresh, sizeof fresh, "%s.new", keep_dir);
	remove_tree(fresh);
	int failed = !is_bundle_valid(bundle_dir) || make_dirs(fresh, 0700);
	for (int i = 0; !failed && i < BOOT_BUNDLE_FILE_COUNT; i++)
		failed = put_file(in_dir(bundle_dir, BOOT_BUNDLE_FILES[i]), in_dir(fresh, BOOT_BUNDLE_FILES[i]));
	failed = failed || (remove_tree(keep_dir) || rename(fresh, keep_dir));
	if (failed)
		remove_tree(fresh);
	return failed ? -1 : 0;
}

/* ---- replacing one file --------------------------------------------------------------- */

struct step {
	char dest[PATH_MAX * 2], backup[PATH_MAX * 2];
	const char *from;
	int had_dest;
	int is_done;
};

/* dst gets src's bytes by NAME.tmp and a rename; what was written is read back before the rename. */
static int put_file(const char *src, const char *dst)
{
	char tmp[PATH_MAX + 8];
	snprintf(tmp, sizeof tmp, "%s.tmp", dst);
	if (copy_file(src, tmp, NULL, NULL) || !is_same_content(src, tmp) || rename(tmp, dst)) {
		unlink(tmp);
		return -1;
	}
	return 0;
}

static int run_step(struct step *s)
{
	s->had_dest = is_file(s->dest);
	if (s->had_dest && is_same_content(s->from, s->dest))
		return 0;
	if (s->had_dest && put_file(s->dest, s->backup))
		return -1;
	if (put_file(s->from, s->dest))
		return -1;
	s->is_done = 1;
	return 0;
}

static void undo_step(const struct step *s)
{
	if (!s->is_done)
		return;
	if (s->had_dest)
		put_file(s->backup, s->dest);
	else
		unlink(s->dest);
}

/* ---- what the ESP holds --------------------------------------------------------------- */

static const char FALLBACK_MARK[] = "/" EFI_MENU_DIR "/grub.cfg";

/* EFI/BOOT/grub.cfg is the one we write (it hands over to our menu). */
static int has_fallback_menu(const char *esp)
{
	unsigned char *d = NULL;
	size_t n = 0;
	char path[PATH_MAX];
	snprintf(path, sizeof path, "%s/" EFI_FALLBACK_DIR "/grub.cfg", esp);
	int ours = !load_file(path, 4096, &d, &n) && memmem(d, n, FALLBACK_MARK, sizeof FALLBACK_MARK - 1);
	free(d);
	return ours;
}

static int is_fallback_ours(const char *esp) { return is_our_fallback(esp) || has_fallback_menu(esp); }

static void add_step(struct step *s, const char *esp, const char *bundle, const char *dir, const char *dest_name,
		     int file, const char *tag)
{
	char backup[PATH_MAX / 2];
	snprintf(backup, sizeof backup, EFI_MENU_DIR "/" BOOT_BACKUP_DIR "/%s%s", tag, BOOT_BUNDLE_FILES[file]);
	snprintf(s->dest, sizeof s->dest, "%s/%s/%s", esp, dir, dest_name);
	snprintf(s->backup, sizeof s->backup, "%s/%s", esp, backup);
	s->from = in_dir(bundle, BOOT_BUNDLE_FILES[file]);
	s->is_done = 0;
}

#define MAX_STEPS 6

static int build_steps(struct step *s, const char *esp, const char *bundle)
{
	static const int ORDER[] = { MOKMANAGER, GRUB, SHIM };
	int n = 0;
	for (int i = 0; i < 3; i++)
		add_step(&s[n++], esp, bundle, EFI_MENU_DIR, BOOT_BUNDLE_FILES[ORDER[i]], ORDER[i], "");
	if (!is_fallback_ours(esp))
		return n;
	add_step(&s[n++], esp, bundle, EFI_FALLBACK_DIR, "mmx64.efi", MOKMANAGER, "BOOT-");
	add_step(&s[n++], esp, bundle, EFI_FALLBACK_DIR, "grubx64.efi", GRUB, "BOOT-");
	add_step(&s[n++], esp, bundle, EFI_FALLBACK_DIR, "BOOTX64.EFI", SHIM, "BOOT-");
	return n;
}

static enum boot_refresh find_refusal(const char *esp, const char *bundle)
{
	const char *grub = in_dir(esp, EFI_MENU_DIR "/grubx64.efi"), *der = in_dir(esp, EFI_MENU_DIR "/" "ENROLL_THIS_KEY_IN_MOKMANAGER.der");
	if (!is_file(grub) || !is_file(der))
		return BOOT_REFRESH_NOT_OURS;
	if (!is_bundle_valid(bundle))
		return BOOT_REFRESH_BAD;
	return is_same_content(der, in_dir(bundle, BOOT_BUNDLE_FILES[CERT])) ? BOOT_REFRESH_SAME : BOOT_REFRESH_OTHER_KEY;
}

enum boot_refresh refresh_bootloader(const char *esp, const char *bundle)
{
	struct step steps[MAX_STEPS];
	char dir[PATH_MAX];
	enum boot_refresh refusal = find_refusal(esp, bundle);
	if (refusal != BOOT_REFRESH_SAME)
		return refusal;
	snprintf(dir, sizeof dir, "%s/" EFI_MENU_DIR "/" BOOT_BACKUP_DIR, esp);
	int count = build_steps(steps, esp, bundle), failed = make_dirs(dir, 0755), changed = 0;
	for (int i = 0; !failed && i < count; i++)
		failed = run_step(&steps[i]);
	for (int i = 0; i < count; i++)
		changed |= steps[i].is_done;
	if (!failed && changed && is_fallback_ours(esp))
		failed = save_fallback_menu(esp);
	for (int i = count - 1; failed && i >= 0; i--)
		undo_step(&steps[i]);
	sync();
	return failed ? BOOT_REFRESH_FAILED : changed ? BOOT_REFRESH_UPDATED : BOOT_REFRESH_SAME;
}

/* ---- what the GRUB can do ------------------------------------------------------------- */

void build_font_path(char *out, unsigned long cap, int px) { snprintf(out, cap, "fonts/pc-%d.pf2", px); }

void build_theme_path(char *out, unsigned long cap, int px) { snprintf(out, cap, "theme/pc-%d.txt", px); }

/* A file of the theme that every size shares: when it is in the memdisk, the themes are. */
#define THEME_MARK "theme/icons/lineage.png"
/* The argument name of sleep's help, only in the sleep module. */
#define SLEEP_MARK "NUMBER_OF_SECONDS"

static unsigned read_binary_caps(const char *path)
{
	unsigned char *d = NULL;
	size_t n = 0;
	unsigned caps = 0;
	if (load_whole(path, &d, &n))
		return 0;
	caps |= memmem(d, n, "save_env", 8) ? GRUB_CAP_ENV : 0;
	for (int i = 0; i < GRUB_FONT_COUNT; i++) {
		char name[48];
		build_font_path(name, sizeof name, GRUB_FONT_SIZES[i]);
		caps |= memmem(d, n, name, strlen(name)) ? GRUB_CAP_FONT_BASE << i : 0;
	}
	caps |= memmem(d, n, THEME_MARK, sizeof THEME_MARK - 1) ? GRUB_CAP_THEME : 0;
	caps |= memmem(d, n, SLEEP_MARK, sizeof SLEEP_MARK - 1) ? GRUB_CAP_SLEEP : 0;
	free(d);
	return caps;
}

unsigned read_grub_caps(const char *menu_dir)
{
	char esp[PATH_MAX], path[PATH_MAX + 32];
	snprintf(esp, sizeof esp, "%s/../..", menu_dir);
	snprintf(path, sizeof path, "%s/grubx64.efi", menu_dir);
	unsigned caps = read_binary_caps(path);
	/* The GRUB of 32-bit UEFI reads this menu too (#762), and updates do not replace it yet: only what both have. */
	snprintf(path, sizeof path, "%s/" EFI_IA32_GRUB, menu_dir);
	caps &= is_file(path) ? read_binary_caps(path) : ~0u;
	if (!is_fallback_ours(esp))
		return caps;
	snprintf(path, sizeof path, "%s/" EFI_FALLBACK_DIR "/grubx64.efi", esp);
	if (!is_file(path))
		snprintf(path, sizeof path, "%s/" EFI_FALLBACK_DIR "/BOOTX64.EFI", esp);
	return caps & read_binary_caps(path);
}
