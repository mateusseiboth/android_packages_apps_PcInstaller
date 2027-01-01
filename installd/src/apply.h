/*
 * Updates and patches for the running install, from a package (package.h). An update is staged as
 * system.new.img or system.new/ for pc-init to put in place on the next boot; a patch goes into patches/.
 * Both may bring a kernel and an initrd, which replace the install's and keep the ones they replace as
 * kernel.old and initrd.old.img for the previous system. Layout: device/pc/pc_x86_64/docs/UPDATES.md.
 */
#pragma once
#include "install.h"
#include "manifest.h"
#include "model.h"
#include "package.h"
#include "sysops.h"

struct addon_zip;

/* What an update needed and what the install's partition had, filled when it fails for lack of room. */
struct room_report {
	unsigned long long free, need;
	unsigned long long old_system_bytes; /* the previous system, which would make room if deleted */
	char disk[64];                       /* the partition's name, e.g. nvme0n1p9 */
};

struct apply_job {
	const struct sys_env *env;
	const struct sys_ops *ops;
	const struct partition *target; /* the running install's partition */
	const struct partition *parts;  /* every partition: the menus live there */
	int count;
	const char *folder;             /* pc.src */
	const char *id;                 /* pc.id, when the folder holds no id file */
	const char *locale;             /* update: the app's language for the boot screen; may be empty */
	const char *current_build;      /* the running system's ro.system.build.date.utc */
	int is_previous;                /* the running system is the previous one (pc.previous=1) */
	const char *current_flavor;
	/* update only, addon_count of them (addon.h UPDATE_ADDONS_MAX), may be NULL: the add-ons written with it in
	 * the same apply. The google-apps add-on made for the update's build (the Google apps edition moves to the
	 * microG update plus that add-on; the microG edition with google-apps keeps an add-on that matches its system,
	 * #735), and every installed add-on the list has newer (gemini, chrome, webview, which go over any build).
	 * Their fds stay the caller's. */
	const struct addon_zip *addons;
	int addon_count;
	struct room_report *room;       /* may be NULL; written when run_apply fails with no_room */
	char *loaders;                  /* may be NULL (16 bytes): how the ESP's loaders went, find_refresh_name(); empty
	                                 * when the package carried none */
};

/* pkg is open (signature checked). With job->addons, the add-ons are committed together with the staged system
 * (check_update_addons, commit_addons): when the system or one of them fails, the update is not in place. Errors:
 * not_installed, wrong_flavor, wrong_base (also google-apps made for another build), bad_request (add-ons with a patch,
 * google-apps with a non-microG update, the same add-on twice, too many), addon_included, addon_requires, no_room,
 * bad_package, io, mount_failed, menu_failed. Progress steps: prepare, kernel, system, boot, finish. */
int run_apply(const struct apply_job *job, struct package *pkg, install_progress progress, void *ctx,
	      const char **error);
/* Errors: bad_request (no such patch), io, mount_failed, menu_failed. */
int run_remove_patch(const struct apply_job *job, const char *name, const char **error);

typedef void (*patch_listener)(void *ctx, const struct manifest *patch);
/* Every patch in name order (patches/NAME.json); -1 when the install cannot be mounted. */
int list_patches(const struct apply_job *job, patch_listener each, void *ctx);
/* The developer mode's key (layout.h DEVELOPER_KEY) into *der: 0, 1 when the mode is off (no key), -1 when the
 * install cannot be mounted. */
int read_developer_key(const struct apply_job *job, unsigned char **der, size_t *len);
/* Turns the developer mode on with der (already checked by read_key_fingerprint). Errors: bad_key (too large),
 * not_installed, mount_failed, io, no_room. */
int run_save_developer_key(const struct apply_job *job, const unsigned char *der, size_t len, const char **error);
/* Turns the developer mode off: every patch accepted with the key goes (as REMOVE_PATCH would), then the key.
 * *removed: how many patches went (a restart puts the system back as it was). Errors: not_installed, mount_failed,
 * io, menu_failed. */
int run_remove_developer_key(const struct apply_job *job, int *removed, const char **error);

/* "Remove previous systems": deletes what only the previous system uses (layout.h find_previous_files: system.old.img
 * or system.old/, and kernel.old and initrd.old.img when nothing else needs them), then rewrites this install's entry
 * in every menu, so "previous system" leaves it. *freed: the bytes deleted. Errors: previous_running (pc.previous=1:
 * the running system is the previous one), not_installed, mount_failed, io, menu_failed. */
int run_drop_previous(const struct apply_job *job, unsigned long long *freed, const char **error);
/* The bytes run_drop_previous would free now (0 while the previous system runs); -1 when the install cannot be
 * mounted. */
int measure_previous(const struct apply_job *job, unsigned long long *bytes);

/* Writes this install's entry again in every menu, with the variants of the running pc-installd (grubcfg.c VARIANTS).
 * Errors: not_installed, mount_failed, menu_failed. */
int run_refresh_entry(const struct apply_job *job, const char **error);

/* Puts the loaders kept in the install folder (<folder>/boot, from the last package that carried them) on every
 * ESP with our menu again, then rewrites the menus. job->loaders (16 bytes) gets find_refresh_name(). Errors:
 * not_installed, mount_failed, no_loaders (no copy kept), io, menu_failed. */
int run_reinstall_loaders(const struct apply_job *job, const char **error);
/* is_kept: the install folder holds a complete copy of the loaders; -1 when the install cannot be mounted. */
int has_kept_loaders(const struct apply_job *job, int *is_kept);
