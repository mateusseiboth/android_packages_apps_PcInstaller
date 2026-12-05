#include "menuadmin.h"

#include <dirent.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "plan.h"
#include "util.h"

/* ---- entries -------------------------------------------------------------------------- */

static struct boot_entry *find_entry(struct boot_menu *m, const char *key)
{
	for (int i = 0; i < m->count; i++)
		if (!strcmp(m->entries[i].key, key))
			return &m->entries[i];
	return NULL;
}

const struct boot_entry *find_boot_entry(const struct boot_menu *m, const char *key)
{
	return find_entry((struct boot_menu *)m, key);
}

static struct boot_entry *add_entry(struct boot_menu *m, const char *key, const char *title)
{
	if (m->count >= MAX_BOOT_ENTRIES)
		return NULL;
	struct boot_entry *e = &m->entries[m->count++];
	*e = (struct boot_entry){ 0 };
	snprintf(e->key, sizeof e->key, "%s", key);
	snprintf(e->title, sizeof e->title, "%s", title);
	return e;
}

static struct boot_entry *add_install(struct boot_menu *m, const char *id, const char *title)
{
	char key[MENU_KEY_MAX + 64];
	build_install_key(key, sizeof key, id);
	struct boot_entry *e = is_valid_menu_key(key) ? add_entry(m, key, title) : NULL;
	if (!e)
		return NULL;
	e->is_install = 1;
	snprintf(e->id, sizeof e->id, "%s", id);
	return e;
}

static void add_menu_installs(struct boot_menu *m, const struct menu_reading *r)
{
	for (int i = 0; i < r->install_count; i++) {
		struct boot_entry *e = add_install(m, r->installs[i].id, r->installs[i].title);
		if (!e)
			continue;
		e->is_in_menu = 1;
		snprintf(e->cmdline, sizeof e->cmdline, "%s", r->installs[i].cmdline);
		/* Only the folder search uses it: the entry came from a disk. */
		if (is_valid_folder(r->installs[i].folder))
			snprintf(e->folder, sizeof e->folder, "%s", r->installs[i].folder);
	}
}

/* EFI menus list the EFI loaders, BIOS menus the boot sectors and other GRUB menus. */
static int has_menu_kind(const struct machine_scan *s, int is_efi)
{
	for (int i = 0; i < s->place_count; i++)
		if (!s->places[i].is_efi == !is_efi)
			return 1;
	return 0;
}

static void add_others(struct boot_menu *m, const struct other_system *list, int count)
{
	char key[MENU_KEY_MAX];
	for (int i = 0; i < count; i++) {
		build_other_key(key, sizeof key, &list[i]);
		if (!find_entry(m, key))
			add_entry(m, key, list[i].title);
	}
}

/* ---- the installs on the disks -------------------------------------------------------- */

static int is_running_part(const struct menu_admin *a, const struct partition *p)
{
	return a->running_part && !strcmp(a->running_part->name, p->name);
}

static int is_searchable(const struct menu_admin *a, const struct partition *p)
{
	return is_running_part(a, p) || (!p->is_source && !p->cannot_mount && !find_fs_rule(p->fs)->reason);
}

static void mark_found(struct boot_entry *e, const struct partition *p, const char *folder)
{
	snprintf(e->part, sizeof e->part, "%s", p->name);
	if (folder != e->folder)
		snprintf(e->folder, sizeof e->folder, "%s", folder);
}

static int has_id_file(const char *mounted, const char *folder, const char *id)
{
	char name[PATH_MAX], path[PATH_MAX * 2];
	build_id_file(name, sizeof name, folder, id);
	snprintf(path, sizeof path, "%s/%s", mounted, name);
	return is_file(path);
}

/* The installs of the menus, in the folder their entry names. */
static void find_listed(struct boot_menu *m, const struct partition *p, const char *mounted)
{
	for (int i = 0; i < m->count; i++) {
		struct boot_entry *e = &m->entries[i];
		if (e->is_install && !*e->part && *e->folder && has_id_file(mounted, e->folder, e->id))
			mark_found(e, p, e->folder);
	}
}

static int read_folder_id(const char *dir, char *id, size_t cap)
{
	DIR *d = opendir(dir);
	id[0] = 0;
	for (struct dirent *e; d && !*id && (e = readdir(d));) {
		size_t n = strlen(e->d_name);
		if (n > 11 && n - 11 < cap && !strncmp(e->d_name, "install-", 8) && !strcmp(e->d_name + n - 3, ".id"))
			snprintf(id, cap, "%.*s", (int)n - 11, e->d_name + 8);
	}
	if (d)
		closedir(d);
	return *id ? 0 : -1;
}

/* An install whose menu entry is gone (or was never written: an install that stopped half-way) is found by its
 * install-<id>.id one folder down; the live USB drive's install-live.id is not an install. */
static void find_unlisted(struct boot_menu *m, const struct partition *p, const char *mounted)
{
	char dir[PATH_MAX * 2], id[64], key[MENU_KEY_MAX + 64], title[96];
	DIR *d = opendir(mounted);
	for (struct dirent *e; d && (e = readdir(d));) {
		snprintf(dir, sizeof dir, "%s/%s", mounted, e->d_name);
		if (e->d_name[0] == '.' || !is_valid_folder(e->d_name) || !is_dir(dir) || read_folder_id(dir, id, sizeof id) ||
		    !strcmp(id, "live"))
			continue;
		build_install_key(key, sizeof key, id);
		snprintf(title, sizeof title, "LineageOS (%s)", *p->label ? p->label : p->name);
		struct boot_entry *b = find_entry(m, key);
		b = b ? b : add_install(m, id, title);
		if (b && !*b->part)
			mark_found(b, p, e->d_name);
	}
	if (d)
		closedir(d);
}

static void find_installs(const struct menu_admin *a, struct boot_menu *m)
{
	char mounted[PATH_MAX], dev[PATH_MAX];
	snprintf(mounted, sizeof mounted, "%s/probe", a->env->work);
	make_dirs(mounted, 0700);
	for (int i = 0; i < a->count; i++) {
		const struct partition *p = &a->parts[i];
		snprintf(dev, sizeof dev, "%s/%s", a->env->dev_dir, p->name);
		if (!is_searchable(a, p) ||
		    a->ops->mount(a->env, dev, mounted, find_mount_type(p->fs), !is_running_part(a, p)))
			continue;
		find_listed(m, p, mounted);
		find_unlisted(m, p, mounted);
		a->ops->umount(a->env, mounted);
	}
}

/* ---- the menu ------------------------------------------------------------------------- */

static void mark_state(const struct menu_admin *a, struct boot_menu *m, const char *default_key)
{
	for (int i = 0; i < m->count; i++) {
		struct boot_entry *e = &m->entries[i];
		e->is_hidden = is_hidden_entry(&m->settings, e->key);
		e->is_default = !strcmp(e->key, default_key);
		e->is_running = a->running && e->is_install && !strcmp(e->id, a->running->id);
		if (e->is_running && !*e->part && a->running_part)
			mark_found(e, a->running_part, a->running->folder);
	}
}

static const char *find_cmdline(const struct boot_menu *m, const char *key)
{
	const struct boot_entry *e = find_boot_entry(m, key);
	return e ? e->cmdline : "";
}

/* The copies the person added are entries of the menu too. */
static void add_copies(struct boot_menu *m)
{
	for (int i = 0; i < m->settings.tweak_count; i++) {
		const struct entry_tweak *t = &m->settings.tweaks[i];
		if (!*t->base || !find_entry(m, t->base))
			continue;
		struct boot_entry *e = add_entry(m, t->key, t->title);
		if (!e)
			continue;
		e->is_copy = e->is_in_menu = 1;
		snprintf(e->base, sizeof e->base, "%s", t->base);
		snprintf(e->cmdline, sizeof e->cmdline, "%s", find_cmdline(m, t->base));
	}
}

static void mark_tweaks(struct boot_menu *m)
{
	for (int i = 0; i < m->count; i++) {
		const struct entry_tweak *t = find_entry_tweak(&m->settings, m->entries[i].key);
		if (!t)
			continue;
		snprintf(m->entries[i].params, sizeof m->entries[i].params, "%s", t->params);
		if (!m->entries[i].is_copy)
			snprintf(m->entries[i].name, sizeof m->entries[i].name, "%s", t->title);
	}
}

/* The person's order, as grub.cfg lists it; entries without a place keep theirs, after the others. */
static void sort_entries(struct boot_menu *m)
{
	for (int i = 1; i < m->count; i++)
		for (int j = i; j > 0 && find_order_index(&m->settings, m->entries[j - 1].key) >
					 find_order_index(&m->settings, m->entries[j].key); j--) {
			struct boot_entry tmp = m->entries[j];
			m->entries[j] = m->entries[j - 1];
			m->entries[j - 1] = tmp;
		}
}

int read_boot_menu(const struct menu_admin *a, struct boot_menu *out)
{
	struct menu_reading *r = malloc(sizeof *r);
	out->count = 0;
	if (!r)
		return -1;
	scan_machine_with(a->env, a->ops, a->parts, a->count, a->running_part, &out->scan);
	int has_menus = !read_menu_places(a->env, a->ops, &out->scan, r);
	out->settings = r->settings;
	add_menu_installs(out, r);
	find_installs(a, out);
	if (has_menu_kind(&out->scan, 1))
		add_others(out, out->scan.efi, out->scan.efi_count);
	if (has_menu_kind(&out->scan, 0))
		add_others(out, out->scan.bios, out->scan.bios_count);
	add_copies(out);
	mark_tweaks(out);
	mark_state(a, out, r->default_key);
	sort_entries(out);
	free(r);
	return has_menus ? 0 : -1;
}
