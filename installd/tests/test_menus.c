#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>

#include "bootfiles.h"
#include "check.h"
#include "menus.h"
#include "treecopy.h"

static char dir[64];

static void setup(void)
{
	snprintf(dir, sizeof dir, "/tmp/menu-XXXXXX");
	CHECK(mkdtemp(dir) != NULL);
}

static void teardown(void) { remove_tree(dir); }

static const char *read_menu(void)
{
	static char text[8192];
	char path[128];
	snprintf(path, sizeof path, "%s/grub.cfg", dir);
	FILE *f = fopen(path, "r");
	size_t n = f ? fread(text, 1, sizeof text - 1, f) : 0;
	text[n] = 0;
	if (f)
		fclose(f);
	return text;
}

static void the_menu_holds_every_saved_entry(void)
{
	setup();
	CHECK(!save_menu_entry(dir, "bb", "menuentry \"LineageOS (B)\" --id lineage-bb {\n}\n"));
	CHECK(!save_menu_entry(dir, "aa", "menuentry \"LineageOS (A)\" --id lineage-aa {\n}\n"));
	CHECK(count_menu_entries(dir) == 2);
	CHECK(!rebuild_menu(dir, "menuentry \"Windows Boot Manager\" {\n}\n", "bb", 1));
	const char *m = read_menu();
	const char *a = strstr(m, "LineageOS (A)"), *b = strstr(m, "LineageOS (B)");
	CHECK(a && b && a < b);
	CHECK(strstr(m, "set default=lineage-bb\n") != NULL);
	CHECK(strstr(m, "Windows Boot Manager") != NULL);
	teardown();
}

static void saving_again_replaces_only_that_install(void)
{
	setup();
	save_menu_entry(dir, "aa", "menuentry \"LineageOS (A)\" --id lineage-aa {\n}\n");
	save_menu_entry(dir, "bb", "menuentry \"LineageOS (B)\" --id lineage-bb {\n}\n");
	save_menu_entry(dir, "aa", "menuentry \"LineageOS (A2)\" --id lineage-aa {\n}\n");
	rebuild_menu(dir, "", "aa", 0);
	const char *m = read_menu();
	CHECK(strstr(m, "LineageOS (A2)") && strstr(m, "LineageOS (B)") && !strstr(m, "LineageOS (A)"));
	teardown();
}

static void removing_an_install_drops_its_entry(void)
{
	setup();
	save_menu_entry(dir, "aa", "menuentry \"LineageOS (A)\" --id lineage-aa {\n}\n");
	save_menu_entry(dir, "bb", "menuentry \"LineageOS (B)\" --id lineage-bb {\n}\n");
	CHECK(!remove_menu_entry(dir, "aa"));
	CHECK(count_menu_entries(dir) == 1);
	CHECK(!rebuild_menu(dir, "", "aa", 0));
	const char *m = read_menu();
	CHECK(!strstr(m, "LineageOS (A)") && strstr(m, "LineageOS (B)"));
	CHECK(strstr(m, "set default=lineage-bb\n") != NULL);
	CHECK(!remove_menu_entry(dir, "deadbeef"));
	teardown();
}

static void ids_cannot_leave_the_directory(void)
{
	setup();
	CHECK(save_menu_entry(dir, "../x", "menuentry {\n}\n"));
	CHECK(remove_menu_entry(dir, "a/b"));
	teardown();
}

static void an_empty_directory_has_no_entries(void)
{
	setup();
	CHECK(count_menu_entries(dir) == 0);
	CHECK(count_menu_entries("/nonexistent/menu") == 0);
	teardown();
}

static void set_menu_conf(const char *text)
{
	char path[160];
	snprintf(path, sizeof path, "%s/boot-menu.conf", dir);
	FILE *f = fopen(path, "w");
	fputs(text, f);
	fclose(f);
}

static void a_grub_without_save_env_gets_no_remembering(void)
{
	setup();
	save_menu_entry(dir, "aa", "menuentry \"LineageOS (A)\" --id lineage-aa {\n    linux /lineage/kernel x\n}\n");
	set_menu_conf("timeout=5\nremember=1\n");
	struct menu_settings s;
	CHECK(!read_menu_settings(dir, &s) && s.is_remembered == 1);
	struct menu_target old = { 1, 0, 0, 0 };
	CHECK(!rebuild_menu_with(dir, "", "aa", &old));
	CHECK(!strstr(read_menu(), "save_env") && !strstr(read_menu(), "load_env"));
	struct menu_target now = { 1, 1, GRUB_CAP_ENV, 0 };
	CHECK(!rebuild_menu_with(dir, "", "aa", &now));
	CHECK(strstr(read_menu(), "save_env") && strstr(read_menu(), "load_env"));
	CHECK(!read_menu_settings(dir, &s) && s.is_remembered == 1);
	teardown();
}

static void the_menu_gets_a_font_only_for_a_grub_that_has_it(void)
{
	setup();
	save_menu_entry(dir, "aa", "menuentry \"LineageOS (A)\" --id lineage-aa {\n}\n");
	struct menu_target no_font = { 1, 0, GRUB_CAP_ENV, 1920 };
	CHECK(!rebuild_menu_with(dir, "", "aa", &no_font));
	CHECK(!strstr(read_menu(), "loadfont"));
	struct menu_target t = { 1, 0, GRUB_CAP_FONT_BASE << 2, 1920 };
	CHECK(!rebuild_menu_with(dir, "", "aa", &t));
	CHECK(strstr(read_menu(), "if loadfont (memdisk)/fonts/pc-32.pf2; then\n    set gfxmode=auto\n    terminal_output gfxterm\nfi\n"));
	set_menu_conf("timeout=5\ntext_size=16\n");
	CHECK(!rebuild_menu_with(dir, "", "aa", &t));
	CHECK(strstr(read_menu(), "pc-32.pf2"));
	t.caps = GRUB_CAP_FONT_BASE;
	CHECK(!rebuild_menu_with(dir, "", "aa", &t));
	CHECK(strstr(read_menu(), "pc-16.pf2"));
	t.caps = (GRUB_CAP_FONT_BASE << 2) | GRUB_CAP_THEME;
	set_menu_conf("timeout=5\n");
	CHECK(!rebuild_menu_with(dir, "", "aa", &t));
	CHECK(strstr(read_menu(), "    terminal_output gfxterm\n    set theme=(memdisk)/theme/pc-32.txt\nfi\n"));
	struct menu_target bios = { 0, 0, ~0u, 1920 };
	CHECK(!rebuild_menu_with(dir, "", "aa", &bios));
	CHECK(!strstr(read_menu(), "loadfont"));
	teardown();
}

static void the_theme_can_be_turned_off(void)
{
	setup();
	save_menu_entry(dir, "aa", "menuentry \"LineageOS (A)\" --id lineage-aa {\n}\n");
	struct menu_target t = { 1, 0, (GRUB_CAP_FONT_BASE << 2) | GRUB_CAP_THEME, 1920 };
	set_menu_conf("timeout=5\ntheme=0\n");
	CHECK(!rebuild_menu_with(dir, "", "aa", &t));
	CHECK(!strstr(read_menu(), "loadfont") && !strstr(read_menu(), "theme"));
	set_menu_conf("timeout=5\ntheme=0\ntext_size=32\n");
	CHECK(!rebuild_menu_with(dir, "", "aa", &t));
	CHECK(strstr(read_menu(), "pc-32.pf2") && !strstr(read_menu(), "set theme"));
	set_menu_conf("timeout=5\ntheme=1\n");
	CHECK(!rebuild_menu_with(dir, "", "aa", &t));
	CHECK(strstr(read_menu(), "set theme=(memdisk)/theme/pc-32.txt"));
	struct menu_settings s = { .timeout = 5, .is_theme_off = 1 }, back;
	CHECK(!save_menu_settings(dir, &s) && !read_menu_settings(dir, &back) && back.is_theme_off == 1);
	s.is_theme_off = 0;
	CHECK(!save_menu_settings(dir, &s) && !read_menu_settings(dir, &back) && back.is_theme_off == 0);
	teardown();
}

static void the_text_size_is_saved_with_the_settings(void)
{
	setup();
	struct menu_settings s = { .timeout = 5, .text_size = 24 }, back;
	CHECK(!save_menu_settings(dir, &s) && !read_menu_settings(dir, &back) && back.text_size == 24);
	s.text_size = 0;
	CHECK(!save_menu_settings(dir, &s) && !read_menu_settings(dir, &back) && back.text_size == 0);
	set_menu_conf("text_size=99\n");
	CHECK(!read_menu_settings(dir, &back) && back.text_size == 0);
	teardown();
}

int main(void)
{
	RUN(a_grub_without_save_env_gets_no_remembering);
	RUN(the_menu_gets_a_font_only_for_a_grub_that_has_it);
	RUN(the_theme_can_be_turned_off);
	RUN(the_text_size_is_saved_with_the_settings);
	RUN(the_menu_holds_every_saved_entry);
	RUN(saving_again_replaces_only_that_install);
	RUN(removing_an_install_drops_its_entry);
	RUN(ids_cannot_leave_the_directory);
	RUN(an_empty_directory_has_no_entries);
	return CHECK_DONE();
}
