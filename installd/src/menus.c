#include "menus.h"

#include <ctype.h>
#include <dirent.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "efifiles.h"
#include "grubcfg.h"
#include "util.h"

#define MAX_ENTRIES 32
#define ENTRY_MAX 8192
#define MENU_MAX (MAX_ENTRIES * ENTRY_MAX + 16384)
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

static int save_menu(const char *dir, const char *const *entries, int count, const char *others,
		     const struct menu_choice *choice, int is_efi)
{
	char path[PATH_MAX], *menu = malloc(MENU_MAX);
	struct menu_params m = { entries, count, others, "", is_efi };
	snprintf(path, sizeof path, "%s/grub.cfg", dir);
	int failed = !menu || build_chosen_menu(menu, MENU_MAX, &m, choice) || save_text_file(path, menu);
	free(menu);
	if (!failed && is_efi)
		save_fallback_menu_for(dir);
	return failed ? -1 : 0;
}

int rebuild_menu(const char *dir, const char *others, const char *default_id, int is_efi)
{
	char ids[MAX_ENTRIES][64], default_key[MENU_KEY_MAX + 64];
	struct menu_settings settings;
	read_menu_settings(dir, &settings);
	int count = keep_visible(ids, list_entry_ids(dir, ids, MAX_ENTRIES), &settings);
	char *texts = malloc((size_t)MAX_ENTRIES * ENTRY_MAX);
	const char *entries[MAX_ENTRIES];
	int failed = !texts;
	for (int i = 0; !failed && i < count; i++) {
		entries[i] = texts + (size_t)i * ENTRY_MAX;
		failed = read_entry(dir, ids[i], texts + (size_t)i * ENTRY_MAX, ENTRY_MAX);
	}
	find_default_key(dir, ids, count, others, default_id, &settings, default_key, sizeof default_key);
	struct menu_choice choice = { default_key, settings.timeout };
	failed = failed || save_menu(dir, entries, count, others, &choice, is_efi);
	free(texts);
	return failed ? -1 : 0;
}

/* ---- settings: boot-menu.conf ----------------------------------------------------------- */

int is_valid_menu_key(const char *key)
{
	size_t n = strspn(key, "abcdefghijklmnopqrstuvwxyz0123456789-");
	return !key[n] && n > 0 && n < MENU_KEY_MAX && (!strncmp(key, "lineage-", 8) || !strncmp(key, "other-", 6));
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

static const struct {
	const char *name;
	void (*read)(struct menu_settings *, const char *);
} SETTINGS[] = { { "timeout", read_timeout }, { "default", read_default }, { "hidden", read_hidden } };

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
	char path[PATH_MAX], line[256];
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
	return 0;
}

int save_menu_settings(const char *dir, const struct menu_settings *s)
{
	char path[PATH_MAX], text[64 + (MAX_HIDDEN + 1) * (MENU_KEY_MAX + 16)];
	size_t used = (size_t)snprintf(text, sizeof text,
				       "# Written by pc-installd: the boot menu screen of System updates.\ntimeout=%d\n",
				       s->timeout);
	if (*s->default_key)
		used += (size_t)snprintf(text + used, sizeof text - used, "default=%s\n", s->default_key);
	for (int i = 0; i < s->hidden_count && used < sizeof text; i++)
		used += (size_t)snprintf(text + used, sizeof text - used, "hidden=%s\n", s->hidden[i]);
	snprintf(path, sizeof path, "%s/" SETTINGS_FILE, dir);
	return save_text_file(path, text);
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
