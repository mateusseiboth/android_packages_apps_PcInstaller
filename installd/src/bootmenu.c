#include "bootmenu.h"

#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "biosboot.h"
#include "bootfiles.h"
#include "display.h"
#include "efifiles.h"
#include "grubcfg.h"
#include "grubenv.h"
#include "layout.h"
#include "menus.h"
#include "plan.h"
#include "treecopy.h"
#include "util.h"

#define OTHERS_MAX (MAX_OTHERS * 640)

static const char *const MENU_DIRS[] = { "pc-grub", EFI_MENU_DIR };

const char *find_menu_dir(int is_efi) { return MENU_DIRS[is_efi != 0]; }

/* ---- mounting ------------------------------------------------------------------------- */

static void build_mount_dir(char *out, size_t cap, const struct sys_env *env, const char *name)
{
	snprintf(out, cap, "%s/%s", env->work, name);
	make_dirs(out, 0700);
}

static int mount_part(const struct sys_env *env, const struct sys_ops *ops, const struct partition *p,
		      const char *dir, int read_only)
{
	char dev[PATH_MAX];
	snprintf(dev, sizeof dev, "%s/%s", env->dev_dir, p->name);
	return ops->mount(env, dev, dir, find_mount_type(p->fs), read_only);
}

static const char *find_place_name(const struct partition *p) { return *p->label ? p->label : p->name; }

/* ---- scanning ------------------------------------------------------------------------- */

static int is_scannable(const struct partition *p)
{
	return !p->is_source && !p->cannot_mount && (p->is_esp || !find_fs_rule(p->fs)->reason);
}

static int has_menu(const char *mounted, int is_efi)
{
	char path[PATH_MAX];
	snprintf(path, sizeof path, "%s/%s", mounted, find_menu_dir(is_efi));
	return is_dir(path);
}

static void add_scanned_place(struct machine_scan *s, const struct partition *p, const char *mounted, int is_efi)
{
	char dir[PATH_MAX];
	if (!has_menu(mounted, is_efi))
		return;
	add_menu_place(s, p, is_efi);
	snprintf(dir, sizeof dir, "%s/%s", mounted, find_menu_dir(is_efi));
	if (!s->has_settings)
		s->has_settings = !read_menu_settings(dir, &s->settings);
}

static void scan_esp(const char *mounted, const struct partition *p, struct machine_scan *s)
{
	char dir[PATH_MAX];
	add_scanned_place(s, p, mounted, 1);
	snprintf(dir, sizeof dir, "%s/%s", mounted, find_menu_dir(1));
	for (int i = 0; i < s->place_count; i++)
		if (s->places[i].is_efi && !strcmp(s->places[i].part->name, p->name))
			s->places[i].caps = read_grub_caps(dir);
	s->efi_count += find_efi_systems(mounted, p->uuid, s->efi + s->efi_count, MAX_OTHERS - s->efi_count);
}

static void scan_partition(const char *mounted, const struct partition *p, struct machine_scan *s)
{
	add_scanned_place(s, p, mounted, 0);
	s->bios_count += find_bios_systems(mounted, p->uuid, find_place_name(p), s->bios + s->bios_count,
					   MAX_OTHERS - s->bios_count);
}

void scan_machine(const struct sys_env *env, const struct sys_ops *ops, const struct partition *parts, int count,
		  struct machine_scan *out)
{
	static void (*const SCANS[])(const char *, const struct partition *, struct machine_scan *) = {
		scan_partition, scan_esp
	};
	char dir[PATH_MAX];
	*out = (struct machine_scan){ 0 };
	build_mount_dir(dir, sizeof dir, env, "probe");
	for (int i = 0; i < count; i++) {
		if (!is_scannable(&parts[i]) || mount_part(env, ops, &parts[i], dir, 1))
			continue;
		SCANS[parts[i].is_esp != 0](dir, &parts[i], out);
		ops->umount(env, dir);
	}
}

void scan_machine_with(const struct sys_env *env, const struct sys_ops *ops, const struct partition *parts, int count,
		       const struct partition *writable, struct machine_scan *out)
{
	char dir[PATH_MAX];
	scan_machine(env, ops, parts, count, out);
	if (!writable)
		return;
	build_mount_dir(dir, sizeof dir, env, "probe");
	if (mount_part(env, ops, writable, dir, 0))
		return;
	add_scanned_place(out, writable, dir, 0);
	ops->umount(env, dir);
}

void add_menu_place(struct machine_scan *s, const struct partition *part, int is_efi)
{
	for (int i = 0; i < s->place_count; i++)
		if (!strcmp(s->places[i].part->name, part->name) && s->places[i].is_efi == is_efi)
			return;
	if (s->place_count < MAX_MENU_PLACES)
		s->places[s->place_count++] = (struct menu_place){ part, is_efi, 0 };
}

/* ---- writing every menu --------------------------------------------------------------- */

/* The entry with the title the person gave it, and the lines that remember it when they asked for that. */
static void build_tweaked_other(char *out, size_t cap, const struct other_system *o, const char *key,
				const struct menu_settings *settings)
{
	char plain[704];
	const struct entry_tweak *t = find_entry_tweak(settings, key);
	static const struct entry_tweak none;
	out[0] = 0;
	if (build_keyed_other_entry(plain, sizeof plain, o, key) ||
	    build_tweaked_entry(out, cap, plain, t ? t : &none, NULL, settings->is_remembered ? TWEAK_REMEMBER : 0, 1))
		out[0] = 0;
}

/* The other systems, but those the settings hide; each with its id, so the menu can start it by default. */
static void build_others(const struct machine_scan *s, int is_efi, const struct menu_settings *settings, char *out,
			 size_t cap)
{
	const struct other_system *list = is_efi ? s->efi : s->bios;
	int count = is_efi ? s->efi_count : s->bios_count;
	char key[MENU_KEY_MAX];
	size_t used = 0;
	out[0] = 0;
	for (int i = 0; i < count && used < cap; i++) {
		build_other_key(key, sizeof key, &list[i]);
		if (is_hidden_entry(settings, key))
			continue;
		build_tweaked_other(out + used, cap - used, &list[i], key, settings);
		used += strlen(out + used);
	}
}

/* What this menu directory is written for: the file system and, on an ESP, what the GRUB there can do (a GRUB
 * from before #200 has no save_env, one from before #203 has no fonts). */
static struct menu_target find_target(const struct sys_env *env, const struct menu_place *place, const char *dir)
{
	unsigned caps = place->is_efi ? read_grub_caps(dir) : ~0u;
	struct menu_target t = { place->is_efi != 0, is_env_fs(place->part->fs) && (caps & GRUB_CAP_ENV) != 0, caps,
				 place->is_efi ? read_display_size(env) : 0 };
	return t;
}

/* The settings this menu goes by: the ones being applied, its own, or (a menu without any yet) the scan's. */
static int sync_settings(const char *dir, const struct machine_scan *s, const struct menu_settings *chosen,
			 struct menu_settings *out)
{
	if (chosen) {
		*out = *chosen;
		return make_dirs(dir, 0755) || save_menu_settings(dir, out);
	}
	if (!read_menu_settings(dir, out) || !s->has_settings)
		return 0;
	*out = s->settings;
	return make_dirs(dir, 0755) || save_menu_settings(dir, out);
}

typedef int (*place_action)(const struct sys_env *env, const struct menu_place *place, const char *dir,
			    const char *others, const char *id, const char *entry);

static int run_in_place(const struct sys_env *env, const struct machine_scan *s, const struct menu_place *place,
			const char *mounted, const struct menu_settings *chosen, char *others, place_action action,
			const char *id, const char *entry)
{
	char dir[PATH_MAX * 2];
	struct menu_settings settings;
	snprintf(dir, sizeof dir, "%s/%s", mounted, find_menu_dir(place->is_efi));
	if (sync_settings(dir, s, chosen, &settings))
		return -1;
	settings.is_remembered = settings.is_remembered && find_target(env, place, dir).can_remember;
	build_others(s, place->is_efi, &settings, others, OTHERS_MAX);
	return action(env, place, dir, others, id, entry);
}

static int run_in_places(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
			 const struct menu_settings *chosen, place_action action, const char *id, const char *entry)
{
	char mounted[PATH_MAX], *others = malloc(OTHERS_MAX);
	int failed = !others;
	build_mount_dir(mounted, sizeof mounted, env, "menu");
	for (int i = 0; !failed && i < s->place_count; i++) {
		const struct menu_place *place = &s->places[i];
		if (mount_part(env, ops, place->part, mounted, 0)) {
			failed = 1;
			break;
		}
		failed = run_in_place(env, s, place, mounted, chosen, others, action, id, entry);
		ops->umount(env, mounted);
	}
	free(others);
	return failed ? -1 : 0;
}

static int save_entry_in(const struct sys_env *env, const struct menu_place *place, const char *dir,
			 const char *others, const char *id, const char *entry)
{
	const struct menu_target t = find_target(env, place, dir);
	return make_dirs(dir, 0755) || save_menu_entry(dir, id, entry) || rebuild_menu_with(dir, others, id, &t);
}

int apply_menu_entry(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
		     const char *id, const char *entry)
{
	return run_in_places(env, ops, s, NULL, save_entry_in, id, entry);
}

int apply_install_entry(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
			const struct partition *place, const char *folder, const char *dir, const char *id)
{
	char entry[8192];
	struct entry_params p = { folder, id, find_place_name(place), read_previous_flags(dir) };
	return build_install_entry(entry, sizeof entry, &p) || apply_menu_entry(env, ops, s, id, entry) ? -1 : 0;
}

/* ---- the start check (grubcfg.h) ----------------------------------------------------- */

/* name=value (NULL removes it) in the grubenv of every menu of the scan that keeps one. */
static int apply_menu_var(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
			  const char *name, const char *value)
{
	char mounted[PATH_MAX], path[PATH_MAX * 2];
	int failed = 0;
	build_mount_dir(mounted, sizeof mounted, env, "tries");
	for (int i = 0; i < s->place_count; i++) {
		const struct menu_place *place = &s->places[i];
		if (mount_part(env, ops, place->part, mounted, 0)) {
			failed = 1;
			continue;
		}
		snprintf(path, sizeof path, "%s/%s/grubenv", mounted, find_menu_dir(place->is_efi));
		failed |= is_grubenv(path) && save_grubenv_var(path, name, value);
		ops->umount(env, mounted);
	}
	return failed ? -1 : 0;
}

int apply_install_tries(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
			const char *id, const char *value)
{
	char name[MENU_KEY_MAX + 16];
	build_tries_name(name, sizeof name, id);
	return apply_menu_var(env, ops, s, name, value);
}

int apply_next_entry(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
		     const char *key)
{
	return apply_menu_var(env, ops, s, "next_entry", key);
}

/* ---- the loaders ---------------------------------------------------------------------- */

/* What the caller hears of several ESPs: a failure first, then a change, then a refusal. */
static int rank_refresh(enum boot_refresh r)
{
	static const int RANK[] = {
		[BOOT_REFRESH_FAILED] = 5, [BOOT_REFRESH_UPDATED] = 4, [BOOT_REFRESH_BAD] = 3,
		[BOOT_REFRESH_OTHER_KEY] = 2, [BOOT_REFRESH_NOT_OURS] = 1, [BOOT_REFRESH_SAME] = 0,
	};
	return RANK[r];
}

int apply_bootloader(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
		     const char *bundle_dir, enum boot_refresh *result)
{
	char mounted[PATH_MAX];
	int seen = 0;
	build_mount_dir(mounted, sizeof mounted, env, "esp-refresh");
	for (int i = 0; i < s->place_count; i++) {
		if (!s->places[i].is_efi)
			continue;
		enum boot_refresh r = BOOT_REFRESH_FAILED;
		if (!mount_part(env, ops, s->places[i].part, mounted, 0)) {
			r = refresh_bootloader(mounted, bundle_dir);
			ops->umount(env, mounted);
		}
		*result = !seen++ || rank_refresh(r) > rank_refresh(*result) ? r : *result;
	}
	return seen ? 0 : -1;
}

/* ---- removing ------------------------------------------------------------------------- */

/* The fallback loaders go only when they are ours. */
static int remove_efi_menu(const struct sys_env *env, const struct menu_place *place, const char *dir)
{
	(void)env;
	(void)place;
	char esp[PATH_MAX];
	snprintf(esp, sizeof esp, "%.*s", (int)(strlen(dir) - strlen("/" EFI_MENU_DIR)), dir);
	remove_ia32_fallback(esp);
	if (is_our_fallback(esp))
		remove_fallback_files(esp);
	return remove_tree(dir);
}

/* The disk gets back the boot code it had before GRUB. */
static int remove_bios_menu(const struct sys_env *env, const struct menu_place *place, const char *dir)
{
	char backup[PATH_MAX], disk[PATH_MAX];
	snprintf(backup, sizeof backup, "%s/mbr-%s.bak", dir, place->part->disk);
	snprintf(disk, sizeof disk, "%s/%s", env->dev_dir, place->part->disk);
	if (is_file(backup) && restore_bios_boot(disk, backup))
		return -1;
	return remove_tree(dir);
}

static int drop_entry_in(const struct sys_env *env, const struct menu_place *place, const char *dir,
			 const char *others, const char *id, const char *entry)
{
	static int (*const REMOVERS[])(const struct sys_env *, const struct menu_place *, const char *) = {
		remove_bios_menu, remove_efi_menu
	};
	(void)entry;
	if (remove_menu_entry(dir, id))
		return -1;
	if (!count_menu_entries(dir))
		return REMOVERS[place->is_efi != 0](env, place, dir);
	const struct menu_target t = find_target(env, place, dir);
	return rebuild_menu_with(dir, others, NULL, &t);
}

int drop_menu_entry(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
		    const char *id)
{
	return run_in_places(env, ops, s, NULL, drop_entry_in, id, NULL);
}

int count_efi_menus(const struct machine_scan *s)
{
	int n = 0;
	for (int i = 0; i < s->place_count; i++)
		n += s->places[i].is_efi != 0;
	return n;
}

/* ---- the boot menu screen ------------------------------------------------------------- */

static int rebuild_in(const struct sys_env *env, const struct menu_place *place, const char *dir, const char *others,
		      const char *id, const char *entry)
{
	char grubenv[PATH_MAX + 16];
	const struct menu_target t = find_target(env, place, dir);
	(void)id;
	(void)entry;
	/* A new default or a new set of entries starts from the settings again, not from the last choice; the start
	 * check's counts stay. A grubenv that is not whole is made again by the rebuild. */
	snprintf(grubenv, sizeof grubenv, "%s/grubenv", dir);
	if (save_grubenv_var(grubenv, "saved_entry", NULL))
		unlink(grubenv);
	return rebuild_menu_with(dir, others, NULL, &t);
}

int apply_menu_settings(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
			const struct menu_settings *settings)
{
	return run_in_places(env, ops, s, settings, rebuild_in, NULL, NULL);
}

static int has_install(const struct menu_reading *r, const char *id)
{
	for (int i = 0; i < r->install_count; i++)
		if (!strcmp(r->installs[i].id, id))
			return 1;
	return 0;
}

static void read_menu_dir(const char *dir, struct menu_reading *out, int is_first)
{
	struct menu_install found[MAX_MENU_INSTALLS];
	int count = list_menu_installs(dir, found, MAX_MENU_INSTALLS);
	for (int i = 0; i < count && out->install_count < MAX_MENU_INSTALLS; i++)
		if (!has_install(out, found[i].id))
			out->installs[out->install_count++] = found[i];
	if (is_first)
		read_menu_default(dir, out->default_key, sizeof out->default_key);
}

/* Read-only where the kernel allows it; the running install's partition only mounts as it already is. */
static int mount_for_reading(const struct sys_env *env, const struct sys_ops *ops, const struct partition *p,
			     const char *dir)
{
	return mount_part(env, ops, p, dir, 1) && mount_part(env, ops, p, dir, 0) ? -1 : 0;
}

int read_menu_places(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
		     struct menu_reading *out)
{
	char mounted[PATH_MAX], dir[PATH_MAX * 2];
	int menus = 0;
	*out = (struct menu_reading){ .settings = { .timeout = DEFAULT_TIMEOUT } };
	if (s->has_settings)
		out->settings = s->settings;
	build_mount_dir(mounted, sizeof mounted, env, "menu");
	for (int i = 0; i < s->place_count; i++) {
		if (mount_for_reading(env, ops, s->places[i].part, mounted))
			continue;
		snprintf(dir, sizeof dir, "%s/%s", mounted, find_menu_dir(s->places[i].is_efi));
		read_menu_dir(dir, out, !menus++);
		ops->umount(env, mounted);
	}
	return menus ? 0 : -1;
}
