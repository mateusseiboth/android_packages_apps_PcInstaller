#include "grubcfg.h"
#include "bootfiles.h"

#include <stdio.h>
#include <string.h>

#include "layout.h"

/* No androidboot.selinux: Android's init enforces the SELinux policy (device/pc/pc_x86_64 sepolicy/). An
 * installed system gets this from the first completed start after the update that brought it: the update is
 * written by the previous system's pc-installd, and --boot-done writes the entry again with this one
 * (server.c refresh_running_entry). printk.devkmsg=on: init and apexd log to the kernel before logd runs,
 * and the rate limit dropped the lines that said why a boot stopped. */
#define BASE_CMDLINE                                                     \
	"androidboot.hardware=pc firmware_class.path=/vendor/firmware " \
	"console=tty0 loglevel=4 printk.devkmsg=on"

void build_kernel_cmdline(char *out, size_t cap, const char *folder, const char *extra)
{
	snprintf(out, cap, "%s pc.src=%s%s%s", BASE_CMDLINE, folder, *extra ? " " : "", extra);
}

void build_install_key(char *out, size_t cap, const char *id) { snprintf(out, cap, "lineage-%s", id); }

/* FNV-1a over the file system and the loader: the same system gets the same key on every scan. */
void build_other_key(char *out, size_t cap, const struct other_system *o)
{
	unsigned long long hash = 0xcbf29ce484222325ULL;
	const char *parts[] = { o->uuid, ":", o->loader };
	for (size_t i = 0; i < sizeof parts / sizeof *parts; i++)
		for (const char *c = parts[i]; *c; c++)
			hash = (hash ^ (unsigned char)*c) * 0x100000001b3ULL;
	snprintf(out, cap, "other-%016llx", hash);
}

void build_id_file(char *out, size_t cap, const char *folder, const char *id)
{
	snprintf(out, cap, "%s/install-%s.id", folder, id);
}

/* ---- writer --------------------------------------------------------------------------- */

struct writer {
	char *out;
	size_t cap, len;
	int overflow;
};

static void put(struct writer *w, const char *text)
{
	int n = snprintf(w->out + w->len, w->cap - w->len, "%s", text);
	w->overflow |= n < 0 || (size_t)n >= w->cap - w->len;
	w->len = w->overflow ? w->len : w->len + (size_t)n;
}

static int finish(const struct writer *w) { return w->overflow ? -1 : 0; }

/* Labels come from the disks: no quote, dollar or backslash may reach GRUB's parser. */
static void build_title(char *out, size_t cap, const char *format, const char *place)
{
	char safe[96];
	snprintf(safe, sizeof safe, "%s", place);
	for (char *c = safe; *c; c++)
		*c = strchr("\"$\\", *c) ? '_' : *c;
	snprintf(out, cap, format, safe);
}

/* ---- an install's entry --------------------------------------------------------------- */

static int is_always(const struct entry_params *p) { (void)p; return 1; }
static int has_previous(const struct entry_params *p) { return p->previous & PREVIOUS_SYSTEM; }

static const char *find_kernel(const struct entry_params *p) { (void)p; return KERNEL_FILE; }
static const char *find_initrd(const struct entry_params *p) { (void)p; return INITRD_FILE; }

/* The kernel and initrd from before the last update, when it kept them. */
static const char *find_old_kernel(const struct entry_params *p)
{
	return p->previous & PREVIOUS_KERNEL ? KERNEL_OLD : KERNEL_FILE;
}

static const char *find_old_initrd(const struct entry_params *p)
{
	return p->previous & PREVIOUS_INITRD ? INITRD_OLD : INITRD_FILE;
}

/* The first variant is the main entry; the others go in its "more options" submenu. head and extra are formats
 * of the install id. The previous system has an id too: after an update that does not start, the menu starts it
 * by itself (put_start_check), and androidboot.pc.fallback tells Android how many starts failed before. */
static const struct {
	const char *title;
	const char *head;
	const char *extra;
	int (*is_wanted)(const struct entry_params *);
	const char *(*kernel)(const struct entry_params *);
	const char *(*initrd)(const struct entry_params *);
} VARIANTS[] = {
	{ "LineageOS (%s)", " --class lineage --id lineage-%s", "quiet", is_always, find_kernel, find_initrd },
	{ "LineageOS (%s), safe graphics", "", "nomodeset", is_always, find_kernel, find_initrd },
	/* No NVIDIA variant: its nouveau.modeset=0 left a desktop whose only GPU is NVIDIA without a screen. Whoever
	 * needs it puts it in the startup menu's kernel options (options=). */
	{ "LineageOS (%s), previous system", " --id lineage-%s" PREVIOUS_KEY_SUFFIX,
	  "pc.previous=1 androidboot.pc.fallback=${lineage_%s_tries} quiet", has_previous, find_old_kernel,
	  find_old_initrd },
	/* KernelSU's root (external/kernelsu): pc-init loads its module on every start, unless Settings turned it off. This
	 * entry starts without it (pc.ksu=0), the way back when a KernelSU module stops the start. Its id gives it the
	 * person's kernel options, as the main entry has them. */
	{ "LineageOS (%s), without KernelSU", " --id lineage-%s" KSU_KEY_SUFFIX, "pc.ksu=0 quiet", is_always, find_kernel,
	  find_initrd },
	/* What root wrote to the system is kept per build in the install folder (pc-init, system-rw/, #765). This entry
	 * starts without it (pc.rw=0, the system read only), the way back when such a change stops the start. */
	{ "LineageOS (%s), without system changes", "", "pc.rw=0 quiet", is_always, find_kernel, find_initrd },
	/* adb on TCP 5555 from boot, as the live ISO's debug entry: with it an app on the PC itself reaches
	 * a root shell (adb connect 127.0.0.1:5555, adb root), without Wi-Fi or a second computer. */
	{ "LineageOS (%s), debug: adb over network", "", "androidboot.pc.adb=1", is_always, find_kernel, find_initrd },
};

static void put_variant(struct writer *w, const struct entry_params *p, size_t i, const char *indent)
{
	char title[160], head[96], extra[160], args[256], cmdline[1024], id_file[256], text[2048];
	build_title(title, sizeof title, VARIANTS[i].title, p->title);
	snprintf(head, sizeof head, VARIANTS[i].head, p->id);
	snprintf(extra, sizeof extra, VARIANTS[i].extra, p->id);
	snprintf(args, sizeof args, "pc.id=%s %s", p->id, extra);
	build_kernel_cmdline(cmdline, sizeof cmdline, p->folder, args);
	build_id_file(id_file, sizeof id_file, p->folder, p->id);
	snprintf(text, sizeof text,
		 "%1$smenuentry \"%2$s\"%3$s {\n"
		 "%1$s    search --no-floppy --set=root --file /%4$s\n"
		 "%1$s    linux /%5$s/%7$s %6$s\n"
		 "%1$s    initrd /%5$s/%8$s\n"
		 "%1$s}\n",
		 indent, title, head, id_file, p->folder, cmdline, VARIANTS[i].kernel(p), VARIANTS[i].initrd(p));
	put(w, text);
}

int build_install_entry(char *out, size_t cap, const struct entry_params *p)
{
	struct writer w = { out, cap, 0, 0 };
	char title[160], text[256];
	put_variant(&w, p, 0, "");
	build_title(title, sizeof title, "LineageOS (%s): more options", p->title);
	snprintf(text, sizeof text, "submenu \"%s\" --class settings --id lineage-%s-more {\n", title, p->id);
	put(&w, text);
	for (size_t i = 1; i < sizeof VARIANTS / sizeof *VARIANTS; i++)
		if (VARIANTS[i].is_wanted(p))
			put_variant(&w, p, i, "    ");
	put(&w, "}\n");
	return finish(&w);
}

/* ---- other systems -------------------------------------------------------------------- */

static const char *const OTHER_COMMANDS[] = {
	[OTHER_EFI] = "chainloader %s",
	[OTHER_BOOT_SECTOR] = "chainloader +1",
	[OTHER_CONFIGFILE] = "configfile %s",
};

int build_keyed_other_entry(char *out, size_t cap, const struct other_system *o, const char *key)
{
	struct writer w = { out, cap, 0, 0 };
	char title[160], command[256], id[MENU_KEY_MAX + 32], text[704];
	build_title(title, sizeof title, "%s", o->title);
	snprintf(command, sizeof command, OTHER_COMMANDS[o->kind], o->loader);
	/* The theme draws the icon of the class (icons/<class>.png in the GRUB's memdisk). */
	snprintf(id, sizeof id, " --class %s%s%s", strstr(o->title, "Windows") ? "windows" : "os", key ? " --id " : "",
		 key ? key : "");
	snprintf(text, sizeof text,
		 "menuentry \"%s\"%s {\n    search --no-floppy --set=root --fs-uuid %s\n    %s\n}\n\n", title, id,
		 o->uuid, command);
	put(&w, text);
	return finish(&w);
}

int build_other_entry(char *out, size_t cap, const struct other_system *o)
{
	return build_keyed_other_entry(out, cap, o, NULL);
}

/* The class comes from build_keyed_other_entry and stays when the person renames the entry. */
static int is_windows_header(const char *line, size_t n)
{
	char head[512];
	snprintf(head, sizeof head, "%.*s", (int)n, line);
	return !strncmp(head, "menuentry ", 10) && strstr(head, " --class windows ") && strstr(head, " --id other-");
}

void find_windows_key(const char *text, char *out, size_t cap)
{
	out[0] = 0;
	for (const char *p = text; *p && !out[0]; p += strcspn(p, "\n"), p += *p != 0) {
		size_t n = strcspn(p, "\n");
		if (!is_windows_header(p, n))
			continue;
		const char *key = strstr(p, " --id other-") + strlen(" --id ");
		size_t len = strcspn(key, " {\n");
		snprintf(out, cap, "%.*s", (int)(len < MENU_KEY_MAX ? len : 0), key);
	}
}

int build_windows_options(char *options, size_t cap, const char *key)
{
	char joined[BOOT_OPTIONS_MAX + MENU_KEY_MAX + 32];
	int n = snprintf(joined, sizeof joined, "%s%s" WINDOWS_BOOT_ARG "=%s", options, *options ? " " : "", key);
	if (n < 0 || (size_t)n >= cap || (size_t)n >= sizeof joined)
		return -1;
	memcpy(options, joined, (size_t)n + 1);
	return 0;
}

/* ---- the menu ------------------------------------------------------------------------- */

int build_menu(char *out, size_t cap, const struct menu_params *m)
{
	char key[MENU_KEY_MAX + 64];
	build_install_key(key, sizeof key, m->default_id);
	struct menu_choice c = { .default_key = key, .timeout = DEFAULT_TIMEOUT };
	return build_chosen_menu(out, cap, m, &c);
}

void build_tries_name(char *out, size_t cap, const char *id) { snprintf(out, cap, "lineage_%s_tries", id); }

int has_previous_entry(const char *text, const char *id)
{
	char needle[MENU_KEY_MAX + 48];
	snprintf(needle, sizeof needle, " --id lineage-%s" PREVIOUS_KEY_SUFFIX " {", id);
	return strstr(text, needle) != NULL;
}

static void put_tries_names(struct writer *w, const struct menu_choice *c)
{
	char name[MENU_KEY_MAX + 16];
	for (int i = 0; i < c->checked_count; i++) {
		build_tries_name(name, sizeof name, c->checked_ids[i]);
		put(w, " "), put(w, name);
	}
}

/* The menu's grubenv next to grub.cfg (root is the partition holding the menu here) keeps the last entry started,
 * the start check's counts and next_entry, the entry "Restart to" on the startup menu page chose for the next start
 * only: GRUB empties it before starting anything. A submenu sees only exported variables: the previous system's
 * entry, in "more options", passes its install's count on. */
static void put_env(struct writer *w, const struct menu_choice *c)
{
	char text[512];
	if (!c->menu_dir)
		return;
	snprintf(text, sizeof text, "set menu_env=\"($root)/%s/grubenv\"\nif [ -f \"${menu_env}\" ]; then load_env -f \"${menu_env}\"%s",
		 c->menu_dir, c->is_remembered ? " saved_entry" : "");
	put(w, text);
	put_tries_names(w, c);
	put(w, " next_entry; fi\n");
	if (c->checked_count) {
		put(w, "export");
		put_tries_names(w, c);
		put(w, "\n");
	}
	if (c->is_remembered)
		put(w, "if [ -n \"${saved_entry}\" ]; then set default=\"${saved_entry}\"; fi\n");
	put(w, "if [ -n \"${next_entry}\" ]; then set default=\"${next_entry}\"; set next_entry=; "
	       "save_env -f \"${menu_env}\" next_entry; fi\n");
}

/* An install whose last two starts never completed: when it is the entry that would start, the previous system
 * starts instead and the screen says why (a few seconds where GRUB has sleep). TRIES_KEEP does the same silently. */
static void put_start_check(struct writer *w, const struct menu_choice *c, const char *id)
{
	char name[MENU_KEY_MAX + 16], key[MENU_KEY_MAX + 64], text[1024];
	build_tries_name(name, sizeof name, id);
	snprintf(key, sizeof key, "lineage-%1$s-more>lineage-%1$s" PREVIOUS_KEY_SUFFIX, id);
	snprintf(text, sizeof text,
		 "if [ \"${default}\" = lineage-%1$s ]; then\n"
		 "    if [ \"${%2$s}\" = " TRIES_FAILED " ]; then\n"
		 "        set default=\"%3$s\"\n"
		 "        echo \"The last start didn't finish. Starting the previous system.\"\n"
		 "%4$s"
		 "    elif [ \"${%2$s}\" = " TRIES_KEEP " ]; then\n"
		 "        set default=\"%3$s\"\n"
		 "    fi\n"
		 "fi\n",
		 id, name, key, c->has_sleep ? "        sleep 5\n" : "");
	put(w, text);
}

static void put_start_checks(struct writer *w, const struct menu_choice *c)
{
	for (int i = 0; c->menu_dir && i < c->checked_count; i++)
		put_start_check(w, c, c->checked_ids[i]);
}

/* The fonts are in the memdisk of the signed GRUB: Secure Boot refuses a font read from the disk. When the font
 * does not load the menu stays on the firmware's console. */
static void put_font(struct writer *w, const struct menu_choice *c)
{
	char text[400], path[48], theme[96] = "", name[48];
	if (!c->font_px)
		return;
	build_font_path(path, sizeof path, c->font_px);
	build_theme_path(name, sizeof name, c->font_px);
	if (c->has_theme)
		snprintf(theme, sizeof theme, "    set theme=(memdisk)/%s\n", name);
	snprintf(text, sizeof text,
		 "if loadfont (memdisk)/%s; then\n    set gfxmode=auto\n    terminal_output gfxterm\n%sfi\n", path, theme);
	put(w, text);
}

int build_chosen_menu(char *out, size_t cap, const struct menu_params *m, const struct menu_choice *c)
{
	struct writer w = { out, cap, 0, 0 };
	char header[256];
	snprintf(header, sizeof header,
		 "# Written by pc-installd; rebuilt on every install, update or removal.\n"
		 "set timeout=%d\n%sset default=%s\n", c->timeout, c->is_hidden ? "set timeout_style=hidden\n" : "",
		 c->default_key);
	put(&w, header);
	put_font(&w, c);
	put_env(&w, c);
	put_start_checks(&w, c);
	put(&w, "\n");
	for (int i = 0; i < m->count; i++) {
		put(&w, m->entries[i]);
		put(&w, "\n");
	}
	put(&w, m->others);
	if (m->is_efi)
		put(&w, "menuentry \"UEFI firmware settings\" --class settings {\n    fwsetup\n}\n");
	return finish(&w);
}

/* ---- what the person typed ------------------------------------------------------------ */

/* Printable ASCII (UTF-8 for titles), and none of what GRUB's parser or grub.cfg's quoting reads. */
static int is_safe_text(const char *text, size_t max, int is_utf8)
{
	size_t n = strlen(text);
	for (const char *c = text; *c; c++) {
		unsigned char b = (unsigned char)*c;
		int is_plain = b >= 0x20 && b < 0x7f ? !strchr("\"'\\$`{}();|&<>#", *c) : is_utf8 && b >= 0x80;
		if (!is_plain)
			return 0;
	}
	return n < max;
}

int is_valid_entry_title(const char *text) { return *text && is_safe_text(text, TWEAK_TITLE_MAX, 1); }

int is_valid_entry_params(const char *text) { return is_safe_text(text, TWEAK_PARAMS_MAX, 0); }

int is_valid_boot_options(const char *text) { return is_safe_text(text, BOOT_OPTIONS_MAX, 0); }

/* ---- tweaking an entry ---------------------------------------------------------------- */

static void put_n(struct writer *w, const char *text, size_t n)
{
	char part[2048];
	snprintf(part, sizeof part, "%.*s", (int)n, text);
	put(w, part);
}

static int is_kernel_line(const char *line) { return !strncmp(line + strspn(line, " \t"), "linux ", 6); }

/* ---- the person's own options --------------------------------------------------------- */

static int is_line_start(const char *line, const char *word)
{
	return !strncmp(line + strspn(line, " \t"), word, strlen(word));
}

/* A menuentry line with an id of ours: the install's own entry, its previous system or its entry without KernelSU. */
static int is_optioned_header(const char *line, size_t n)
{
	char head[512];
	snprintf(head, sizeof head, "%.*s", (int)n, line);
	return is_line_start(head, "menuentry ") && strstr(head, " --id lineage-") != NULL;
}

/* Whether a word with the same key (the text before '=') is on the line already. */
static int has_option_key(const char *line, const char *word, size_t len)
{
	size_t key = strcspn(word, "=");
	key = key < len ? key : len;
	for (const char *p = line; *p; p += strcspn(p, " ")) {
		p += strspn(p, " ");
		size_t n = strcspn(p, " "), k = strcspn(p, "= ");
		if (k == key && (n == key || p[k] == '=') && !strncmp(p, word, key))
			return 1;
	}
	return 0;
}

/* The person's options the kernel line lacks. A default the line has and a repeat are left out, so options saved
 * before 53f25c9 (every default argument and pc.previous=1, imported from a hand-edited grub.cfg) do not double the
 * line; pc.previous belongs to the previous system's entry only. */
static void put_new_options(struct writer *w, const char *line, size_t n, const char *options)
{
	char seen[4096];
	snprintf(seen, sizeof seen, "%.*s", (int)n, line);
	for (const char *p = options + strspn(options, " "); *p; p += strspn(p, " ")) {
		size_t len = strcspn(p, " ");
		int is_kept = strncmp(p, "pc.previous", strlen("pc.previous")) && !has_option_key(seen, p, len);
		if (is_kept && strlen(seen) + len + 2 < sizeof seen) {
			strncat(seen, " ", 2);
			strncat(seen, p, len);
			put(w, " ");
			put_n(w, p, len);
		}
		p += len;
	}
}

int build_optioned_entry(char *out, size_t cap, const char *text, const char *options)
{
	struct writer w = { out, cap, 0, 0 };
	int is_wanted = 0;
	out[0] = 0;
	for (const char *p = text; *p;) {
		size_t n = strcspn(p, "\n");
		is_wanted = is_line_start(p, "menuentry ") ? is_optioned_header(p, n) : is_wanted;
		put_n(&w, p, n);
		if (is_wanted && *options && is_kernel_line(p))
			put_new_options(&w, p, n, options);
		put(&w, p[n] ? "\n" : "");
		p += n + (p[n] != 0);
	}
	return finish(&w);
}

/* The arguments after the kernel path on the kernel line of the block "--id <key> {"; empty without one. */
static void read_block_args(const char *text, const char *key, char *out, size_t cap)
{
	char needle[MENU_KEY_MAX + 16];
	snprintf(needle, sizeof needle, "--id %s {", key);
	const char *p = strstr(text, needle);
	out[0] = 0;
	for (p = p ? strchr(p, '\n') : NULL; p && *++p && !is_line_start(p, "}") && !is_kernel_line(p);)
		p = strchr(p, '\n');
	if (!p || !is_kernel_line(p))
		return;
	const char *path = p + strspn(p, " \t") + 6, *args = path + strcspn(path, " \n");
	if (*args == ' ')
		snprintf(out, cap, "%.*s", (int)strcspn(args + 1, "\n"), args + 1);
}

static int has_token(const char *list, const char *token)
{
	size_t n = strlen(token);
	for (const char *p = list; (p = strstr(p, token)); p += n)
		if ((p == list || p[-1] == ' ') && (p[n] == 0 || p[n] == ' '))
			return 1;
	return 0;
}

static int is_hand_option(const char *token, const char *written, const char *known, const char *options)
{
	return *token && is_valid_boot_options(token) && !has_token(written, token) && !has_token(known, token) &&
	       !has_token(options, token);
}

void find_hand_options(const char *menu, const char *entry, const char *key, const char *known, char *options,
		       size_t cap)
{
	char found[2048], written[2048], token[BOOT_OPTIONS_MAX];
	read_block_args(menu, key, found, sizeof found);
	read_block_args(entry, key, written, sizeof written);
	for (char *p = found; *p;) {
		size_t n = strcspn(p, " ");
		snprintf(token, sizeof token, "%.*s", (int)(n < sizeof token ? n : 0), p);
		size_t used = strlen(options), need = strlen(token) + (used != 0);
		if (is_hand_option(token, written, known, options) && used + need < cap)
			snprintf(options + used, cap - used, "%s%s", used ? " " : "", token);
		p += n + (p[n] != 0);
	}
}

/* menuentry "title" [--id key] {: the title and the id come from the tweak, the rest stays. */
static const char *put_header(struct writer *w, const char *text, const struct entry_tweak *t, const char *as_key)
{
	const char *open = strchr(text, '"'), *close = open ? strchr(open + 1, '"') : NULL;
	const char *end = strchr(text, '\n'), *id = close ? strstr(close, " --id ") : NULL;
	char head[MENU_KEY_MAX + 16];
	if (!close || !end || close > end)
		return NULL;
	put_n(w, text, (size_t)(open - text) + 1);
	if (t->title[0])
		put(w, t->title);
	else
		put_n(w, open + 1, (size_t)(close - open - 1));
	put(w, "\"");
	if (id && id < end && as_key) {
		put_n(w, close + 1, (size_t)(id - close - 1));
		snprintf(head, sizeof head, " --id %s {", as_key);
		put(w, head);
	} else
		put_n(w, close + 1, (size_t)(end - close - 1));
	put(w, "\n");
	return end + 1;
}

static void read_entry_id(const char *text, char *out, size_t cap)
{
	const char *id = strstr(text, " --id "), *end = strchr(text, '\n');
	out[0] = 0;
	if (id && end && id < end)
		snprintf(out, cap, "%.*s", (int)strcspn(id + 6, " \n"), id + 6);
}

/* The count goes up before the system starts: a start that never completes stays counted. */
static void put_tries_lines(struct writer *w, const char *name)
{
	char text[512];
	snprintf(text, sizeof text,
		 "    if [ -f \"${menu_env}\" -a -n \"${%1$s}\" ]; then\n"
		 "        if [ \"${%1$s}\" = " TRIES_ARMED " ]; then set %1$s=1; else set %1$s=" TRIES_FAILED "; fi\n"
		 "        save_env -f \"${menu_env}\" %1$s\n"
		 "    fi\n",
		 name);
	put(w, text);
}

int build_tweaked_entry(char *out, size_t cap, const char *text, const struct entry_tweak *t, const char *as_key,
			unsigned lines, int keep_rest)
{
	struct writer w = { out, cap, 0, 0 };
	char key[MENU_KEY_MAX + 8], saving[384], tries[MENU_KEY_MAX + 16] = "", tries_arg[MENU_KEY_MAX + 48] = "";
	const char *p = strncmp(text, "menuentry \"", 11) ? NULL : put_header(&w, text, t, as_key);
	if (!p) {
		put(&w, text);
		return finish(&w);
	}
	read_entry_id(text, key, sizeof key);
	snprintf(saving, sizeof saving, "    if [ -f \"${menu_env}\" ]; then\n        set saved_entry=%s\n        save_env -f \"${menu_env}\" saved_entry\n    fi\n",
		 as_key ? as_key : key);
	if ((lines & TWEAK_REMEMBER) && (as_key || *key))
		put(&w, saving);
	if ((lines & TWEAK_TRIES) && !as_key && !strncmp(key, "lineage-", 8)) {
		build_tries_name(tries, sizeof tries, key + 8);
		snprintf(tries_arg, sizeof tries_arg, " androidboot.pc.tries=${%s}", tries);
		put_tries_lines(&w, tries);
	}
	while (*p && strncmp(p, "}\n", 2)) {
		size_t n = strcspn(p, "\n");
		put_n(&w, p, n);
		if (is_kernel_line(p))
			put(&w, tries_arg);
		if (is_kernel_line(p) && t->params[0])
			put(&w, " "), put(&w, t->params);
		put(&w, "\n");
		p += n + (p[n] != 0);
	}
	put(&w, "}\n");
	if (keep_rest && *p)
		put(&w, p + 2);
	return finish(&w);
}
