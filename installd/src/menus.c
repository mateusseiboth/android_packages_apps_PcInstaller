#include "menus.h"

#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <limits.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "bootfiles.h"
#include "bootmenu.h"
#include "display.h"
#include "efifiles.h"
#include "grubcfg.h"
#include "grubenv.h"
#include "util.h"

#define MAX_ENTRIES 32
#define ENTRY_MAX 8192
#define COPIES_MAX (MAX_TWEAKS * 2048)
#define MENU_MAX (MAX_ENTRIES * ENTRY_MAX + COPIES_MAX + 16384)
#define SETTINGS_FILE "boot-menu.conf"

static int is_valid_id(const char *id)
{
	for (const char *c = id; *c; c++)
		if (!isalnum((unsigned char)*c))
			return 0;
	return *id != 0;
}

static void build_entry_path(char *out, size_t cap, const char *dir, const char *id)
{
	snprintf(out, cap, "%s/entries/%s.cfg", dir, id);
}

int save_menu_entry(const char *dir, const char *id, const char *entry)
{
	char path[PATH_MAX], entries[PATH_MAX];
	if (!is_valid_id(id))
		return -1;
	snprintf(entries, sizeof entries, "%s/entries", dir);
	build_entry_path(path, sizeof path, dir, id);
	return make_dirs(entries, 0755) || save_text_file(path, entry) ? -1 : 0;
}

int remove_menu_entry(const char *dir, const char *id)
{
	char path[PATH_MAX];
	if (!is_valid_id(id))
		return -1;
	build_entry_path(path, sizeof path, dir, id);
	return unlink(path) && is_file(path) ? -1 : 0;
}

/* ---- listing -------------------------------------------------------------------------- */

static int is_entry_file(const char *name)
{
	size_t n = strlen(name);
	return n > 4 && !strcmp(name + n - 4, ".cfg");
}

static int compare_names(const void *a, const void *b) { return strcmp(a, b); }

/* Entry ids, sorted, so the menu order does not depend on the directory. */
static int list_entry_ids(const char *dir, char ids[][64], int max)
{
	char path[PATH_MAX];
	snprintf(path, sizeof path, "%s/entries", dir);
	DIR *d = opendir(path);
	int count = 0;
	for (struct dirent *e; d && count < max && (e = readdir(d));) {
		if (!is_entry_file(e->d_name))
			continue;
		snprintf(ids[count], 64, "%.*s", (int)strlen(e->d_name) - 4, e->d_name);
		count += is_valid_id(ids[count]);
	}
	if (d)
		closedir(d);
	qsort(ids, (size_t)count, 64, compare_names);
	return count;
}

int count_menu_entries(const char *dir)
{
	char ids[MAX_ENTRIES][64];
	return list_entry_ids(dir, ids, MAX_ENTRIES);
}

/* ---- rebuilding ----------------------------------------------------------------------- */

static int read_entry(const char *dir, const char *id, char *out, size_t cap)
{
	char path[PATH_MAX];
	build_entry_path(path, sizeof path, dir, id);
	FILE *f = fopen(path, "r");
	size_t n = f ? fread(out, 1, cap - 1, f) : 0;
	out[n] = 0;
	if (f)
		fclose(f);
	return f ? 0 : -1;
}

static const char *find_default(char ids[][64], int count, const char *wanted)
{
	for (int i = 0; wanted && i < count; i++)
		if (!strcmp(ids[i], wanted))
			return ids[i];
	return count ? ids[0] : "";
}

/* The entries hidden in the settings stay in entries/ (they count as installs) but not in grub.cfg. */
static int keep_visible(char ids[][64], int count, const struct menu_settings *settings)
{
	char key[MENU_KEY_MAX + 64];
	int kept = 0;
	for (int i = 0; i < count; i++) {
		build_install_key(key, sizeof key, ids[i]);
		if (is_hidden_entry(settings, key))
			continue;
		memmove(ids[kept++], ids[i], 64);
	}
	return kept;
}

/* Another system's entry is in the menu when its id is: "--id <key> {". */
static int is_listed_key(char ids[][64], int count, const char *others, const char *key)
{
	char needle[MENU_KEY_MAX + 16];
	for (int i = 0; i < count; i++) {
		build_install_key(needle, sizeof needle, ids[i]);
		if (!strcmp(needle, key))
			return 1;
	}
	snprintf(needle, sizeof needle, "--id %s {", key);
	return *key && strstr(others, needle) != NULL;
}

/* The person's choice when that entry is in this menu, else the install just written or the menu's current
 * default (an install), else the first install. */
static void find_default_key(const char *dir, char ids[][64], int count, const char *others, const char *default_id,
			     const struct menu_settings *settings, char *out, size_t cap)
{
	char current[MENU_KEY_MAX + 64];
	if (is_listed_key(ids, count, others, settings->default_key)) {
		snprintf(out, cap, "%s", settings->default_key);
		return;
	}
	read_menu_default(dir, current, sizeof current);
	const char *kept = !strncmp(current, "lineage-", 8) ? current + 8 : NULL;
	build_install_key(out, cap, find_default(ids, count, default_id ? default_id : kept));
}

/* An install from before #137 has our loader in EFI/BOOT without the grub.cfg that hands over to the
 * menu: each time the menu is written, the ESP (two folders above EFI/LineageOS) gets it too. */
static void save_fallback_menu_for(const char *dir)
{
	char esp[PATH_MAX];
	snprintf(esp, sizeof esp, "%s/../..", dir);
	if (is_our_fallback(esp))
		save_fallback_menu(esp);
}

/* ---- telling our grub.cfg from one changed by hand ------------------------------------- */

#define SUM_MARK "# pc-installd sum "
#define SUM_LINE_MAX 64

/* FNV-1a, as build_other_key. */
static unsigned long long hash_text(const char *text, size_t n)
{
	unsigned long long hash = 0xcbf29ce484222325ULL;
	for (size_t i = 0; i < n; i++)
		hash = (hash ^ (unsigned char)text[i]) * 0x100000001b3ULL;
	return hash;
}

/* The last line: the hash of everything above it. */
static int stamp_menu(char *menu, size_t cap)
{
	size_t n = strlen(menu);
	int len = snprintf(menu + n, cap - n, SUM_MARK "%016llx\n", hash_text(menu, n));
	return len < 0 || (size_t)len >= cap - n ? -1 : 0;
}

/* The menu ends with the line stamp_menu wrote for exactly what is above it. */
static int is_stamped_menu(const char *text)
{
	size_t n = strlen(text), line = strlen(SUM_MARK) + 17;
	const char *mark = n >= line ? text + n - line : NULL;
	char expected[SUM_LINE_MAX];
	if (!mark || (mark > text && mark[-1] != '\n'))
		return 0;
	snprintf(expected, sizeof expected, SUM_MARK "%016llx\n", hash_text(text, (size_t)(mark - text)));
	return !strcmp(mark, expected);
}

static int save_menu(const char *dir, const char *const *entries, int count, const char *others,
		     const struct menu_choice *choice, int is_efi)
{
	char path[PATH_MAX], *menu = malloc(MENU_MAX);
	struct menu_params m = { entries, count, others, "", is_efi };
	snprintf(path, sizeof path, "%s/grub.cfg", dir);
	int failed = !menu || build_chosen_menu(menu, MENU_MAX - SUM_LINE_MAX, &m, choice) ||
		     stamp_menu(menu, MENU_MAX) || save_text_file(path, menu);
	free(menu);
	if (!failed && is_efi)
		save_fallback_menu_for(dir);
	return failed ? -1 : 0;
}

static unsigned find_remember_lines(const struct menu_settings *settings)
{
	return settings->is_remembered ? TWEAK_REMEMBER : 0;
}

/* The installs whose starts this menu counts (grubcfg.h, the start check): their entry offers the previous system
 * and GRUB can write grubenv here. */
static int find_checked(const char *texts, char ids[][64], int count, int can_remember, const char **out)
{
	int n = 0;
	for (int i = 0; can_remember && i < count; i++)
		if (has_previous_entry(texts + (size_t)i * ENTRY_MAX, ids[i]))
			out[n++] = ids[i];
	return n;
}

static int is_checked(const char *const *checked, int count, const char *id)
{
	for (int i = 0; i < count; i++)
		if (!strcmp(checked[i], id))
			return 1;
	return 0;
}

/* An entry as the menu shows it: the person's own options on every start of the system, then the entry's tweak. */
static int build_person_entry(char *out, const char *text, const struct menu_settings *settings,
			      const struct entry_tweak *t, const char *as_key, unsigned lines, int keep_rest)
{
	char *optioned = malloc(ENTRY_MAX);
	int failed = !optioned || build_optioned_entry(optioned, ENTRY_MAX, text, settings->options) ||
		     build_tweaked_entry(out, ENTRY_MAX, optioned, t, as_key, lines, keep_rest);
	free(optioned);
	return failed ? -1 : 0;
}

/* The install's entries with the person's titles and arguments, and a copy of each entry they added. */
static int build_tweaked_entries(const char *texts, char ids[][64], int count, const struct menu_settings *settings,
				 const char *const *checked, int checked_count, char *out)
{
	char key[MENU_KEY_MAX + 64];
	int failed = 0;
	for (int i = 0; i < count; i++) {
		char *text = out + (size_t)i * ENTRY_MAX;
		build_install_key(key, sizeof key, ids[i]);
		const struct entry_tweak *t = find_entry_tweak(settings, key);
		static const struct entry_tweak none;
		unsigned lines = find_remember_lines(settings) | (is_checked(checked, checked_count, ids[i]) ? TWEAK_TRIES : 0);
		failed |= build_person_entry(text, texts + (size_t)i * ENTRY_MAX, settings, t ? t : &none, NULL, lines, 1);
	}
	return failed;
}

static int read_copy_base(const char *dir, const struct entry_tweak *t, char *out, size_t cap)
{
	return strncmp(t->base, "lineage-", 8) ? -1 : read_entry(dir, t->base + 8, out, cap);
}

/* The copies come before the other systems; a copy whose install is gone is left out. */
static int build_copies(const char *dir, const struct menu_settings *settings, char *out, size_t cap)
{
	char *base = malloc(ENTRY_MAX), *copy = malloc(ENTRY_MAX);
	int failed = !base || !copy;
	size_t used = 0;
	out[0] = 0;
	for (int i = 0; !failed && i < settings->tweak_count && used < cap; i++) {
		const struct entry_tweak *t = &settings->tweaks[i];
		if (!*t->base || is_hidden_entry(settings, t->key) || read_copy_base(dir, t, base, ENTRY_MAX))
			continue;
		failed = build_person_entry(copy, base, settings, t, t->key, find_remember_lines(settings), 0) ||
			 strlen(copy) + 2 >= cap - used;
		used += failed ? 0 : (size_t)snprintf(out + used, cap - used, "%s\n", copy);
	}
	free(base);
	free(copy);
	return failed ? -1 : 0;
}

#define MAX_BLOCKS 256

/* Cuts text into its entry blocks in place (each ends at its closing brace); returns how many. */
static int split_blocks(char *text, char **blocks, int max)
{
	int n = 0;
	for (char *p = text; *p && n < max;) {
		char *end = strstr(p, "\n}\n");
		if (strncmp(p, "menuentry ", 10) || !end) {
			p += strcspn(p, "\n");
			p += *p != 0;
			continue;
		}
		blocks[n++] = p;
		end[3] = 0;
		p = end + 4;
	}
	return n;
}

static void read_block_key(const char *block, char *out, size_t cap)
{
	const char *id = strstr(block, " --id "), *end = strchr(block, '\n');
	out[0] = 0;
	if (id && end && id < end)
		snprintf(out, cap, "%.*s", (int)strcspn(id + 6, " \n"), id + 6);
}

/* The person's order first; what has no place keeps the order it had. */
static void sort_blocks(char **blocks, int count, const struct menu_settings *settings)
{
	char key[MAX_BLOCKS][MENU_KEY_MAX];
	int rank[MAX_BLOCKS];
	for (int i = 0; i < count; i++) {
		read_block_key(blocks[i], key[i], sizeof key[i]);
		rank[i] = find_order_index(settings, key[i]);
	}
	for (int i = 1; i < count; i++)
		for (int j = i; j > 0 && rank[j - 1] > rank[j]; j--) {
			char *tmp = blocks[j];
			blocks[j] = blocks[j - 1];
			blocks[j - 1] = tmp;
			int r = rank[j];
			rank[j] = rank[j - 1];
			rank[j - 1] = r;
			char k[MENU_KEY_MAX];
			memcpy(k, key[j], sizeof k);
			memcpy(key[j], key[j - 1], sizeof k);
			memcpy(key[j - 1], k, sizeof k);
		}
}

/* GRUB's save_env writes into the existing block of grubenv, so the file has to be there, whole (grubenv.h). A whole
 * one keeps what it holds: the last choice and the start check's counts. */
static int keep_grubenv(const char *dir, int is_wanted)
{
	char path[PATH_MAX], block[GRUBENV_SIZE + 1];
	snprintf(path, sizeof path, "%s/grubenv", dir);
	if (!is_wanted)
		return unlink(path) && errno != ENOENT ? -1 : 0;
	if (is_grubenv(path))
		return 0;
	build_grubenv(block);
	unlink(path);
	return save_text_file(path, block);
}

/* GRUB writes grubenv in place through the disk blocks: only file systems whose files sit in plain blocks. */
int is_env_fs(const char *fs) { return !strcmp(fs, "ext4") || !strcmp(fs, "vfat"); }

int rebuild_menu(const char *dir, const char *others, const char *default_id, int is_efi)
{
	return rebuild_menu_for(dir, others, default_id, is_efi, 1);
}

int rebuild_menu_for(const char *dir, const char *others, const char *default_id, int is_efi, int can_remember)
{
	struct menu_target t = { is_efi, can_remember, 0, 0 };
	return rebuild_menu_with(dir, others, default_id, &t);
}

/* Without the theme and with the size left on automatic the menu stays on the firmware's console, as it was before
 * the theme; a size the person chose still gets its font. */
static int pick_menu_text_size(const struct menu_settings *s, const struct menu_target *t)
{
	if (s->is_theme_off && !s->text_size)
		return 0;
	return pick_text_size(s->text_size, t->display_size, t->caps);
}

/* The install's own entry and its previous system: the blocks that get the person's options. */
static void find_install_hand_options(const char *menu, const char *entry, const char *id, struct menu_settings *s)
{
	char key[MENU_KEY_MAX + 64], previous[MENU_KEY_MAX + 80];
	build_install_key(key, sizeof key, id);
	snprintf(previous, sizeof previous, "%s" PREVIOUS_KEY_SUFFIX, key);
	const struct entry_tweak *t = find_entry_tweak(s, key);
	const char *known = t ? t->params : "";
	find_hand_options(menu, entry, key, known, s->options, sizeof s->options);
	find_hand_options(menu, entry, previous, known, s->options, sizeof s->options);
}

/* Options typed into grub.cfg by hand move to boot-menu.conf before it is written again (menus.h). The stamp tells
 * a grub.cfg we wrote, so options the person clears on the startup menu page do not come back from it. */
static int keep_hand_options(const char *dir, const char *texts, char ids[][64], int count, struct menu_settings *s)
{
	char path[PATH_MAX], before[BOOT_OPTIONS_MAX], *menu = malloc(MENU_MAX);
	snprintf(path, sizeof path, "%s/grub.cfg", dir);
	snprintf(before, sizeof before, "%s", s->options);
	if (menu && !read_lines(path, menu, MENU_MAX) && !is_stamped_menu(menu))
		for (int i = 0; i < count; i++)
			find_install_hand_options(menu, texts + (size_t)i * ENTRY_MAX, ids[i], s);
	free(menu);
	return strcmp(before, s->options) ? save_menu_settings(dir, s) : 0;
}

int rebuild_menu_with(const char *dir, const char *others, const char *default_id, const struct menu_target *t)
{
	int is_efi = t->is_efi, can_remember = t->can_remember;
	char ids[MAX_ENTRIES][64], default_key[MENU_KEY_MAX + 64];
	struct menu_settings *settings = malloc(sizeof *settings);
	char *texts = malloc((size_t)MAX_ENTRIES * ENTRY_MAX * 2), *copies = malloc(COPIES_MAX);
	size_t extra_cap = COPIES_MAX + strlen(others) + 1;
	char *extra = malloc(extra_cap);
	char *blocks[MAX_BLOCKS];
	const char *checked[MAX_ENTRIES];
	int count = 0, total = 0, checked_count = 0, failed = !settings || !texts || !copies || !extra;
	if (!failed) {
		read_menu_settings(dir, settings);
		count = keep_visible(ids, list_entry_ids(dir, ids, MAX_ENTRIES), settings);
	}
	char *tweaked = texts ? texts + (size_t)MAX_ENTRIES * ENTRY_MAX : NULL;
	for (int i = 0; !failed && i < count; i++)
		failed = read_entry(dir, ids[i], texts + (size_t)i * ENTRY_MAX, ENTRY_MAX);
	/* Saved as the person made them: what reaches grub.cfg below also depends on this GRUB. */
	failed = failed || keep_hand_options(dir, texts, ids, count, settings);
	if (!failed) {
		settings->is_remembered = settings->is_remembered && can_remember;
		checked_count = find_checked(texts, ids, count, can_remember, checked);
	}
	failed = failed || build_tweaked_entries(texts, ids, count, settings, checked, checked_count, tweaked) ||
		 build_copies(dir, settings, copies, COPIES_MAX);
	if (!failed) {
		snprintf(extra, extra_cap, "%s%s", copies, others);
		find_default_key(dir, ids, count, extra, default_id, settings, default_key, sizeof default_key);
		for (int i = 0; i < count; i++)
			blocks[total++] = tweaked + (size_t)i * ENTRY_MAX;
		total += split_blocks(extra, blocks + total, MAX_BLOCKS - total);
		sort_blocks(blocks, total, settings);
		struct menu_choice choice = { default_key, settings->timeout, settings->is_hidden_menu,
					      settings->is_remembered, can_remember ? find_menu_dir(is_efi) : NULL,
					      is_efi ? pick_menu_text_size(settings, t) : 0,
					      is_efi && !settings->is_theme_off && (t->caps & GRUB_CAP_THEME), checked,
					      checked_count, (t->caps & GRUB_CAP_SLEEP) != 0 };
		failed = save_menu(dir, (const char *const *)blocks, total, "", &choice, is_efi) ||
			 keep_grubenv(dir, can_remember && (settings->is_remembered || checked_count));
	}
	free(settings);
	free(texts);
	free(copies);
	free(extra);
	return failed ? -1 : 0;
}

/* ---- settings: boot-menu.conf ----------------------------------------------------------- */

int is_valid_menu_key(const char *key)
{
	size_t n = strspn(key, "abcdefghijklmnopqrstuvwxyz0123456789-");
	return !key[n] && n > 0 && n < MENU_KEY_MAX &&
	       (!strncmp(key, "lineage-", 8) || !strncmp(key, "other-", 6) || !strncmp(key, "copy-", 5));
}

int is_hidden_entry(const struct menu_settings *s, const char *key)
{
	for (int i = 0; i < s->hidden_count; i++)
		if (!strcmp(s->hidden[i], key))
			return 1;
	return 0;
}

static void drop_hidden(struct menu_settings *s, const char *key)
{
	int kept = 0;
	for (int i = 0; i < s->hidden_count; i++)
		if (strcmp(s->hidden[i], key))
			memmove(s->hidden[kept++], s->hidden[i], MENU_KEY_MAX);
	s->hidden_count = kept;
}

static void add_hidden(struct menu_settings *s, const char *key)
{
	if (is_hidden_entry(s, key) || s->hidden_count >= MAX_HIDDEN)
		return;
	snprintf(s->hidden[s->hidden_count++], MENU_KEY_MAX, "%s", key);
	if (!strcmp(s->default_key, key))
		s->default_key[0] = 0;
}

void apply_hidden_entry(struct menu_settings *s, const char *key, int hidden)
{
	static void (*const CHANGES[])(struct menu_settings *, const char *) = { drop_hidden, add_hidden };
	CHANGES[hidden != 0](s, key);
}

void apply_default_entry(struct menu_settings *s, const char *key)
{
	drop_hidden(s, key);
	snprintf(s->default_key, sizeof s->default_key, "%s", key);
}

static void read_timeout(struct menu_settings *s, const char *value)
{
	char *end;
	long n = strtol(value, &end, 10);
	s->timeout = !*end && n > 0 && n <= MAX_TIMEOUT ? (int)n : s->timeout;
}

static void read_default(struct menu_settings *s, const char *value)
{
	if (is_valid_menu_key(value))
		snprintf(s->default_key, sizeof s->default_key, "%s", value);
}

static void read_hidden(struct menu_settings *s, const char *value)
{
	if (is_valid_menu_key(value))
		add_hidden(s, value);
}

static void read_menu_style(struct menu_settings *s, const char *value) { s->is_hidden_menu = !strcmp(value, "hidden"); }

/* Remembering needs a GRUB with save_env: the one on the ESP of older installs has none (#200). The setting is kept
 * as the person made it; what reaches grub.cfg also depends on what that GRUB can do (find_remember_support). */
static void read_remember(struct menu_settings *s, const char *value) { s->is_remembered = !strcmp(value, "1"); }

static void read_text_size(struct menu_settings *s, const char *value)
{
	s->text_size = 0;
	for (int i = 0; i < GRUB_FONT_COUNT; i++)
		s->text_size = atoi(value) == GRUB_FONT_SIZES[i] ? GRUB_FONT_SIZES[i] : s->text_size;
}

static void read_theme(struct menu_settings *s, const char *value) { s->is_theme_off = !strcmp(value, "0"); }

/* One space between options, none around them. */
static void tidy_spaces(char *out, size_t cap, const char *text)
{
	size_t used = 0;
	for (const char *p = text + strspn(text, " "); *p && used + 1 < cap; p++)
		if (*p != ' ' || (p[1] && p[1] != ' '))
			out[used++] = *p;
	out[used] = 0;
}

int apply_boot_options(struct menu_settings *s, const char *text)
{
	char tidy[BOOT_OPTIONS_MAX * 2];
	tidy_spaces(tidy, sizeof tidy, text);
	if (!is_valid_boot_options(tidy))
		return -1;
	memcpy(s->options, tidy, strlen(tidy) + 1);
	return 0;
}

/* A hand-edited line GRUB could not read is left out. */
static void read_options(struct menu_settings *s, const char *value) { apply_boot_options(s, value); }

/* ---- the entries the person changed ---------------------------------------------------- */

const struct entry_tweak *find_entry_tweak(const struct menu_settings *s, const char *key)
{
	for (int i = 0; i < s->tweak_count; i++)
		if (!strcmp(s->tweaks[i].key, key))
			return &s->tweaks[i];
	return NULL;
}

static struct entry_tweak *find_or_add_tweak(struct menu_settings *s, const char *key)
{
	struct entry_tweak *t = (struct entry_tweak *)find_entry_tweak(s, key);
	if (t || s->tweak_count >= MAX_TWEAKS)
		return t;
	t = &s->tweaks[s->tweak_count++];
	memset(t, 0, sizeof *t);
	snprintf(t->key, sizeof t->key, "%s", key);
	return t;
}

static int is_tweak_empty(const struct entry_tweak *t) { return !*t->title && !*t->params && !*t->base; }

static void drop_tweak(struct menu_settings *s, const char *key)
{
	int kept = 0;
	for (int i = 0; i < s->tweak_count; i++)
		if (strcmp(s->tweaks[i].key, key))
			s->tweaks[kept++] = s->tweaks[i];
	s->tweak_count = kept;
}

int apply_entry_tweak(struct menu_settings *s, const char *key, const char *title, const char *params)
{
	struct entry_tweak *t = find_or_add_tweak(s, key);
	if (!t)
		return -1;
	if (title)
		snprintf(t->title, sizeof t->title, "%s", title);
	if (params)
		snprintf(t->params, sizeof t->params, "%s", params);
	if (is_tweak_empty(t))
		drop_tweak(s, key);
	return 0;
}

int is_entry_copy(const struct menu_settings *s, const char *key)
{
	const struct entry_tweak *t = find_entry_tweak(s, key);
	return t && *t->base;
}

int apply_entry_copy(struct menu_settings *s, const char *base, const char *title, const char *params, char *key,
		     size_t cap)
{
	for (int n = 1; n <= MAX_TWEAKS; n++) {
		snprintf(key, cap, "copy-%d", n);
		if (find_entry_tweak(s, key))
			continue;
		struct entry_tweak *t = find_or_add_tweak(s, key);
		if (!t)
			return -1;
		snprintf(t->base, sizeof t->base, "%s", base);
		snprintf(t->title, sizeof t->title, "%s", title);
		snprintf(t->params, sizeof t->params, "%s", params);
		return 0;
	}
	return -1;
}

void drop_entry_copy(struct menu_settings *s, const char *key)
{
	drop_tweak(s, key);
	drop_hidden(s, key);
	s->default_key[0] = strcmp(s->default_key, key) ? s->default_key[0] : 0;
}

/* "<key> <text>": the entry, then what the person typed (which may hold spaces). */
static struct entry_tweak *read_tweak_target(struct menu_settings *s, const char *value, const char **text)
{
	char key[MENU_KEY_MAX];
	size_t n = strcspn(value, " ");
	if (n >= sizeof key)
		return NULL;
	snprintf(key, sizeof key, "%.*s", (int)n, value);
	*text = value[n] ? value + n + 1 : "";
	return is_valid_menu_key(key) ? find_or_add_tweak(s, key) : NULL;
}

static void read_title(struct menu_settings *s, const char *value)
{
	const char *text;
	struct entry_tweak *t = read_tweak_target(s, value, &text);
	if (t && is_valid_entry_title(text))
		snprintf(t->title, sizeof t->title, "%s", text);
}

static void read_params(struct menu_settings *s, const char *value)
{
	const char *text;
	struct entry_tweak *t = read_tweak_target(s, value, &text);
	if (t && is_valid_entry_params(text))
		snprintf(t->params, sizeof t->params, "%s", text);
}

static void read_copy(struct menu_settings *s, const char *value)
{
	const char *base;
	struct entry_tweak *t = read_tweak_target(s, value, &base);
	if (t && !strncmp(base, "lineage-", 8) && is_valid_menu_key(base))
		snprintf(t->base, sizeof t->base, "%s", base);
}

int find_order_index(const struct menu_settings *s, const char *key)
{
	for (int i = 0; i < s->order_count; i++)
		if (!strcmp(s->order[i], key))
			return i;
	return MAX_ORDER;
}

void apply_entry_move(struct menu_settings *s, const char *const *keys, int count, const char *key, int to)
{
	const char *moved[MAX_ORDER];
	int n = 0;
	for (int i = 0; i < count && n < MAX_ORDER - 1; i++)
		if (strcmp(keys[i], key))
			moved[n++] = keys[i];
	to = to < 0 ? 0 : to > n ? n : to;
	memmove(moved + to + 1, moved + to, (size_t)(n - to) * sizeof *moved);
	moved[to] = key;
	s->order_count = n + 1;
	for (int i = 0; i < s->order_count; i++)
		snprintf(s->order[i], MENU_KEY_MAX, "%s", moved[i]);
}

static void read_order(struct menu_settings *s, const char *value)
{
	if (is_valid_menu_key(value) && s->order_count < MAX_ORDER && find_order_index(s, value) == MAX_ORDER)
		snprintf(s->order[s->order_count++], MENU_KEY_MAX, "%s", value);
}

static const struct {
	const char *name;
	void (*read)(struct menu_settings *, const char *);
} SETTINGS[] = {
	{ "order", read_order },
	{ "timeout", read_timeout },   { "default", read_default }, { "hidden", read_hidden },
	{ "menu", read_menu_style },   { "remember", read_remember }, { "title", read_title },
	{ "params", read_params },     { "copy", read_copy },     { "text_size", read_text_size },
	{ "theme", read_theme },       { "options", read_options },
};

static void read_setting(struct menu_settings *s, char *line)
{
	char *value = strchr(line, '=');
	if (!value)
		return;
	*value++ = 0;
	for (size_t i = 0; i < sizeof SETTINGS / sizeof *SETTINGS; i++)
		if (!strcmp(line, SETTINGS[i].name))
			SETTINGS[i].read(s, value);
}

int read_menu_settings(const char *dir, struct menu_settings *out)
{
	char path[PATH_MAX], line[512];
	*out = (struct menu_settings){ .timeout = DEFAULT_TIMEOUT };
	snprintf(path, sizeof path, "%s/" SETTINGS_FILE, dir);
	FILE *f = fopen(path, "r");
	if (!f)
		return -1;
	while (fgets(line, sizeof line, f)) {
		line[strcspn(line, "\r\n")] = 0;
		read_setting(out, line);
	}
	fclose(f);
	/* A copy needs its install; a tweak that lost it (a hand-edited file) is no entry. */
	for (int i = out->tweak_count - 1; i >= 0; i--)
		if (!is_tweak_empty(&out->tweaks[i]) && !strncmp(out->tweaks[i].key, "copy-", 5) && !*out->tweaks[i].base)
			drop_tweak(out, out->tweaks[i].key);
	return 0;
}

static void append_text(char *text, size_t cap, size_t *used, const char *format, ...)
{
	va_list args;
	va_start(args, format);
	int n = vsnprintf(text + *used, cap - *used, format, args);
	va_end(args);
	*used += n > 0 && (size_t)n < cap - *used ? (size_t)n : 0;
}

static void save_tweak_lines(char *text, size_t cap, size_t *used, const struct entry_tweak *t)
{
	if (*t->base)
		append_text(text, cap, used, "copy=%s %s\n", t->key, t->base);
	if (*t->title)
		append_text(text, cap, used, "title=%s %s\n", t->key, t->title);
	if (*t->params)
		append_text(text, cap, used, "params=%s %s\n", t->key, t->params);
}

int save_menu_settings(const char *dir, const struct menu_settings *s)
{
	char path[PATH_MAX];
	size_t cap = 1024 + BOOT_OPTIONS_MAX + (size_t)MAX_HIDDEN * (MENU_KEY_MAX + 16) + (size_t)MAX_TWEAKS * 512 + (size_t)MAX_ORDER * (MENU_KEY_MAX + 8), used = 0;
	char *text = malloc(cap);
	if (!text)
		return -1;
	append_text(text, cap, &used, "# Written by pc-installd: the boot menu screen of System updates.\ntimeout=%d\n",
		    s->timeout);
	if (*s->default_key)
		append_text(text, cap, &used, "default=%s\n", s->default_key);
	for (int i = 0; i < s->hidden_count; i++)
		append_text(text, cap, &used, "hidden=%s\n", s->hidden[i]);
	append_text(text, cap, &used, "menu=%s\nremember=%d\n", s->is_hidden_menu ? "hidden" : "shown",
		    s->is_remembered != 0);
	if (s->text_size)
		append_text(text, cap, &used, "text_size=%d\n", s->text_size);
	if (s->is_theme_off)
		append_text(text, cap, &used, "theme=0\n");
	if (*s->options)
		append_text(text, cap, &used, "options=%s\n", s->options);
	for (int i = 0; i < s->tweak_count; i++)
		save_tweak_lines(text, cap, &used, &s->tweaks[i]);
	for (int i = 0; i < s->order_count; i++)
		append_text(text, cap, &used, "order=%s\n", s->order[i]);
	snprintf(path, sizeof path, "%s/" SETTINGS_FILE, dir);
	int failed = save_text_file(path, text);
	free(text);
	return failed;
}

/* ---- reading what a menu shows ---------------------------------------------------------- */

/* The entry's title: the text between its first pair of quotes. */
static void read_quoted(const char *text, char *out, size_t cap)
{
	const char *open = strchr(text, '"');
	const char *close = open ? strchr(open + 1, '"') : NULL;
	snprintf(out, cap, "%.*s", close ? (int)(close - open - 1) : 0, close ? open + 1 : "");
}

/* The folder GRUB searches for: "--file /<folder>/install-<id>.id". */
static void read_entry_folder(const char *text, char *out, size_t cap)
{
	const char *start = strstr(text, "--file /");
	const char *end = start ? strstr(start, "/install-") : NULL;
	start = start ? start + 8 : NULL;
	snprintf(out, cap, "%.*s", end && end > start ? (int)(end - start) : 0, end && end > start ? start : "");
}

/* The kernel arguments: what follows the kernel path on the first "linux" line. */
static void read_entry_cmdline(const char *text, char *out, size_t cap)
{
	const char *line = strstr(text, "    linux /");
	const char *args = line ? strchr(line + 11, ' ') : NULL;
	snprintf(out, cap, "%.*s", args ? (int)strcspn(args + 1, "\r\n") : 0, args ? args + 1 : "");
}

int list_menu_installs(const char *dir, struct menu_install *out, int max)
{
	char ids[MAX_ENTRIES][64], *text = malloc(ENTRY_MAX);
	int count = text ? list_entry_ids(dir, ids, MAX_ENTRIES) : 0, n = 0;
	for (int i = 0; i < count && n < max; i++) {
		if (read_entry(dir, ids[i], text, ENTRY_MAX))
			continue;
		snprintf(out[n].id, sizeof out[n].id, "%s", ids[i]);
		read_quoted(text, out[n].title, sizeof out[n].title);
		read_entry_folder(text, out[n].folder, sizeof out[n].folder);
		read_entry_cmdline(text, out[n].cmdline, sizeof out[n].cmdline);
		n++;
	}
	free(text);
	return n;
}

void read_menu_default(const char *dir, char *out, size_t cap)
{
	char path[PATH_MAX], line[256];
	snprintf(path, sizeof path, "%s/grub.cfg", dir);
	FILE *f = fopen(path, "r");
	out[0] = 0;
	while (f && fgets(line, sizeof line, f) && !*out)
		if (!strncmp(line, "set default=", 12))
			snprintf(out, cap, "%.*s", (int)strcspn(line + 12, "\r\n"), line + 12);
	if (f)
		fclose(f);
}
