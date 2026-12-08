#include <fcntl.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>

#include "bootfiles.h"
#include "check.h"
#include "display.h"
#include "menus.h"
#include "treecopy.h"
#include "util.h"

static char root[64], esp[128], bundle[128];

static void put(const char *dir, const char *name, const void *data, size_t len)
{
	char path[512];
	snprintf(path, sizeof path, "%s/%s", dir, name);
	char parent[512];
	snprintf(parent, sizeof parent, "%s", path);
	*strrchr(parent, '/') = 0;
	make_dirs(parent, 0755);
	int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
	CHECK(fd >= 0 && write(fd, data, len) == (ssize_t)len);
	close(fd);
}

/* A PE32+ x86-64 program with a certificate table entry; tag makes the bytes differ. */
static void make_efi(unsigned char *b, size_t n, const char *tag, int is_signed)
{
	memset(b, 0, n);
	memcpy(b, "MZ", 2);
	b[0x3c] = 0x80;
	memcpy(b + 0x80, "PE\0\0", 4);
	b[0x84] = 0x64;
	b[0x85] = 0x86;
	b[0x80 + 24] = 0x0b;
	b[0x80 + 25] = 0x02;
	if (is_signed) {
		b[0x80 + 24 + 112 + 32] = 0x00, b[0x80 + 24 + 112 + 33] = 0x10;
		b[0x80 + 24 + 112 + 36] = 0x40;
	}
	snprintf((char *)b + 0x300, 64, "%s", tag);
}

static void put_efi(const char *dir, const char *name, const char *tag, int is_signed)
{
	unsigned char b[8192];
	make_efi(b, sizeof b, tag, is_signed);
	put(dir, name, b, sizeof b);
}

static void put_set(const char *dir, const char *tag, const char *cert, int is_signed)
{
	char t[64];
	snprintf(t, sizeof t, "shim-%s", tag);
	put_efi(dir, "shimx64.efi", t, is_signed);
	snprintf(t, sizeof t, "mm-%s", tag);
	put_efi(dir, "mmx64.efi", t, is_signed);
	snprintf(t, sizeof t, "grub-%s", tag);
	put_efi(dir, "grubx64.efi", t, is_signed);
	put(dir, BOOT_BUNDLE_FILES[3], cert, strlen(cert));
}

static void setup(void)
{
	snprintf(root, sizeof root, "/tmp/bootfiles-XXXXXX");
	CHECK(mkdtemp(root) != NULL);
	snprintf(esp, sizeof esp, "%s/esp", root);
	snprintf(bundle, sizeof bundle, "%s/bundle", root);
	char dir[200];
	snprintf(dir, sizeof dir, "%s/EFI/LineageOS", esp);
	put_set(dir, "old", "KEY-A", 1);
	put_set(bundle, "new", "KEY-A", 1);
}

static void teardown(void)
{
	char cmd[200];
	snprintf(cmd, sizeof cmd, "chmod -R u+rwx %s; rm -rf %s", root, root);
	CHECK(!system(cmd));
}

static int is_there(const char *rel)
{
	char path[512];
	snprintf(path, sizeof path, "%s/%s", esp, rel);
	return !access(path, F_OK);
}

static int is_same_text(const char *rel, const char *text)
{
	char path[512], buf[64] = "";
	snprintf(path, sizeof path, "%s/%s", esp, rel);
	int fd = open(path, O_RDONLY);
	ssize_t n = fd >= 0 ? pread(fd, buf, sizeof buf - 1, 0x300) : -1;
	if (fd >= 0)
		close(fd);
	return n > 0 && !strcmp(buf, text);
}

static void a_newer_bundle_replaces_the_loaders_and_keeps_the_old_ones(void)
{
	setup();
	CHECK(refresh_bootloader(esp, bundle) == BOOT_REFRESH_UPDATED);
	CHECK(is_same_text("EFI/LineageOS/grubx64.efi", "grub-new"));
	CHECK(is_same_text("EFI/LineageOS/shimx64.efi", "shim-new"));
	CHECK(is_same_text("EFI/LineageOS/mmx64.efi", "mm-new"));
	CHECK(is_same_text("EFI/LineageOS/backup/grubx64.efi", "grub-old"));
	CHECK(is_same_text("EFI/LineageOS/backup/shimx64.efi", "shim-old"));
	CHECK(!is_there("EFI/LineageOS/grubx64.efi.tmp"));
	CHECK(refresh_bootloader(esp, bundle) == BOOT_REFRESH_SAME);
	teardown();
}

static void another_builders_key_leaves_the_esp_alone(void)
{
	setup();
	put(bundle, BOOT_BUNDLE_FILES[3], "KEY-B", 5);
	CHECK(refresh_bootloader(esp, bundle) == BOOT_REFRESH_OTHER_KEY);
	CHECK(is_same_text("EFI/LineageOS/grubx64.efi", "grub-old"));
	teardown();
}

static void an_esp_without_our_menu_is_not_touched(void)
{
	setup();
	char dir[200];
	snprintf(dir, sizeof dir, "%s/EFI/LineageOS", esp);
	remove_tree(dir);
	put_efi(esp, "EFI/Microsoft/Boot/bootmgfw.efi", "windows", 1);
	CHECK(refresh_bootloader(esp, bundle) == BOOT_REFRESH_NOT_OURS);
	CHECK(is_same_text("EFI/Microsoft/Boot/bootmgfw.efi", "windows"));
	CHECK(!is_there("EFI/LineageOS"));
	teardown();
}

static void an_unsigned_or_broken_bundle_is_refused(void)
{
	setup();
	put_efi(bundle, "grubx64.efi", "grub-new", 0);
	CHECK(refresh_bootloader(esp, bundle) == BOOT_REFRESH_BAD);
	put(bundle, "grubx64.efi", "not a program", 13);
	CHECK(refresh_bootloader(esp, bundle) == BOOT_REFRESH_BAD);
	CHECK(is_same_text("EFI/LineageOS/grubx64.efi", "grub-old"));
	teardown();
}

static void the_fallback_loader_follows_when_it_is_ours(void)
{
	setup();
	char dir[200], boot[200];
	snprintf(dir, sizeof dir, "%s/EFI/LineageOS", esp);
	snprintf(boot, sizeof boot, "%s/EFI/BOOT", esp);
	put_efi(boot, "BOOTX64.EFI", "shim-old", 1);
	put_efi(boot, "grubx64.efi", "grub-old", 1);
	put(boot, "grub.cfg", "configfile /EFI/LineageOS/grub.cfg\n", 36);
	put(boot, "extra.txt", "other", 5);
	CHECK(refresh_bootloader(esp, bundle) == BOOT_REFRESH_UPDATED);
	CHECK(is_same_text("EFI/BOOT/BOOTX64.EFI", "shim-new"));
	CHECK(is_same_text("EFI/BOOT/grubx64.efi", "grub-new"));
	CHECK(is_same_text("EFI/LineageOS/backup/BOOT-grubx64.efi", "grub-old"));
	CHECK(is_there("EFI/BOOT/extra.txt"));
	teardown();
}

static void a_loader_of_another_system_in_the_fallback_is_left_alone(void)
{
	setup();
	char boot[200];
	snprintf(boot, sizeof boot, "%s/EFI/BOOT", esp);
	put_efi(boot, "BOOTX64.EFI", "somebody-else", 1);
	CHECK(refresh_bootloader(esp, bundle) == BOOT_REFRESH_UPDATED);
	CHECK(is_same_text("EFI/BOOT/BOOTX64.EFI", "somebody-else"));
	teardown();
}

static void a_failed_write_puts_everything_back(void)
{
	setup();
	char boot[200];
	snprintf(boot, sizeof boot, "%s/EFI/BOOT", esp);
	put_efi(boot, "BOOTX64.EFI", "shim-old", 1);
	put_efi(boot, "grubx64.efi", "grub-old", 1);
	put(boot, "grub.cfg", "configfile /EFI/LineageOS/grub.cfg\n", 36);
	if (!geteuid()) {
		teardown();
		return; /* root writes into a read-only folder */
	}
	chmod(boot, 0555);
	CHECK(refresh_bootloader(esp, bundle) == BOOT_REFRESH_FAILED);
	CHECK(is_same_text("EFI/LineageOS/grubx64.efi", "grub-old"));
	CHECK(is_same_text("EFI/LineageOS/shimx64.efi", "shim-old"));
	CHECK(is_same_text("EFI/LineageOS/mmx64.efi", "mm-old"));
	teardown();
}

static void the_bundle_is_read_from_a_tar(void)
{
	setup();
	char cmd[400], out[200];
	snprintf(cmd, sizeof cmd, "tar --format=ustar -C %s -cf %s/b.tar %s %s %s %s", bundle, root, BOOT_BUNDLE_FILES[0],
		 BOOT_BUNDLE_FILES[1], BOOT_BUNDLE_FILES[2], BOOT_BUNDLE_FILES[3]);
	CHECK(!system(cmd));
	snprintf(cmd, sizeof cmd, "%s/b.tar", root);
	snprintf(out, sizeof out, "%s/out", root);
	int fd = open(cmd, O_RDONLY);
	CHECK(!extract_boot_bundle(fd, out));
	close(fd);
	CHECK(refresh_bootloader(esp, out) == BOOT_REFRESH_UPDATED);
	/* a member that is not one of the four names is refused */
	snprintf(cmd, sizeof cmd, "tar --format=ustar -C %s -cf %s/c.tar %s ../esp/EFI/LineageOS/grubx64.efi", bundle, root,
		 BOOT_BUNDLE_FILES[0]);
	snprintf(out, sizeof out, "%s/out2", root);
	snprintf(cmd, sizeof cmd, "%s/c.tar", root);
	fd = open(cmd, O_RDONLY);
	CHECK(extract_boot_bundle(fd, out) != 0);
	close(fd);
	teardown();
}

static void the_grub_tells_what_it_was_built_with(void)
{
	setup();
	char dir[200];
	snprintf(dir, sizeof dir, "%s/EFI/LineageOS", esp);
	CHECK(read_grub_caps(dir) == 0);
	unsigned char b[8192];
	make_efi(b, sizeof b, "grub", 1);
	memcpy(b + 0x500, "save_env", 9);
	memcpy(b + 0x600, "fonts/pc-16.pf2", 16);
	memcpy(b + 0x700, "fonts/pc-32.pf2", 16);
	memcpy(b + 0x800, "theme/icons/lineage.png", 24);
	put(dir, "grubx64.efi", b, sizeof b);
	unsigned caps = read_grub_caps(dir);
	CHECK(caps == (GRUB_CAP_ENV | GRUB_CAP_FONT_BASE | GRUB_CAP_FONT_BASE << 2 | GRUB_CAP_THEME));
	/* a fallback GRUB of ours that lacks them holds the menu back */
	char boot[200];
	snprintf(boot, sizeof boot, "%s/EFI/BOOT", esp);
	put_efi(boot, "grubx64.efi", "old", 1);
	put(boot, "grub.cfg", "configfile /EFI/LineageOS/grub.cfg\n", 36);
	CHECK(read_grub_caps(dir) == 0);
	teardown();
}

static void put_connector(const char *name, const char *status, const char *modes)
{
	char dir[200];
	snprintf(dir, sizeof dir, "%s/sys/class/drm/%s", root, name);
	put(dir, "status", status, strlen(status));
	put(dir, "modes", modes, strlen(modes));
}

static void the_panel_size_comes_from_the_built_in_screen(void)
{
	setup();
	char sys[200];
	snprintf(sys, sizeof sys, "%s/sys", root);
	struct sys_env env = { .sysfs = sys };
	CHECK(read_display_size(&env) == 0);
	put_connector("card0-HDMI-A-1", "connected\n", "1920x1080\n1280x720\n");
	CHECK(read_display_size(&env) == 1080);
	put_connector("card0-eDP-1", "connected\n", "1920x2880\n");
	CHECK(read_display_size(&env) == 1920);
	put_connector("card0-DP-2", "disconnected\n", "3840x2160\n");
	CHECK(read_display_size(&env) == 1920);
	teardown();
}

static void the_text_size_follows_the_panel_and_what_the_grub_has(void)
{
	unsigned all = 0, only24 = GRUB_CAP_FONT_BASE << 1;
	for (int i = 0; i < GRUB_FONT_COUNT; i++)
		all |= GRUB_CAP_FONT_BASE << i;
	CHECK(pick_text_size(0, 0, all) == 0);
	CHECK(pick_text_size(0, 1080, all) == 16);
	CHECK(pick_text_size(0, 1440, all) == 24);
	CHECK(pick_text_size(0, 1920, all) == 32);
	CHECK(pick_text_size(0, 2160, all) == 40);
	CHECK(pick_text_size(16, 1080, all) == 16);
	CHECK(pick_text_size(40, 1080, all) == 40);
	CHECK(pick_text_size(0, 1920, only24) == 24);
	CHECK(pick_text_size(0, 1920, 0) == 0);
	CHECK(pick_text_size(16, 1080, only24) == 24);
}

int main(void)
{
	RUN(a_newer_bundle_replaces_the_loaders_and_keeps_the_old_ones);
	RUN(another_builders_key_leaves_the_esp_alone);
	RUN(an_esp_without_our_menu_is_not_touched);
	RUN(an_unsigned_or_broken_bundle_is_refused);
	RUN(the_fallback_loader_follows_when_it_is_ours);
	RUN(a_loader_of_another_system_in_the_fallback_is_left_alone);
	RUN(a_failed_write_puts_everything_back);
	RUN(the_bundle_is_read_from_a_tar);
	RUN(the_grub_tells_what_it_was_built_with);
	RUN(the_panel_size_comes_from_the_built_in_screen);
	RUN(the_text_size_follows_the_panel_and_what_the_grub_has);
	return CHECK_DONE();
}
