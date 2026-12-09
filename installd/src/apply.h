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
	struct room_report *room;       /* may be NULL; written when run_apply fails with no_room */
	char *loaders;                  /* may be NULL (16 bytes): how the ESP's loaders went, find_refresh_name(); empty
	                                 * when the package carried none */
};

/* pkg is open (signature checked). Errors: not_installed, wrong_flavor, wrong_base, no_room, bad_package,
 * io, mount_failed, menu_failed. Progress steps: prepare, kernel, system, boot, finish. */
int run_apply(const struct apply_job *job, struct package *pkg, install_progress progress, void *ctx,
	      const char **error);
/* Errors: bad_request (no such patch), io, mount_failed, menu_failed. */
int run_remove_patch(const struct apply_job *job, const char *name, const char **error);

typedef void (*patch_listener)(void *ctx, const struct manifest *patch);
/* Every patch in name order (patches/NAME.json); -1 when the install cannot be mounted. */
int list_patches(const struct apply_job *job, patch_listener each, void *ctx);
/* Deletes the previous system (system.old.img or system.old/) to make room, and refreshes the boot menus.
 * Errors: not_installed, mount_failed, io, menu_failed. */
int run_drop_previous(const struct apply_job *job, const char **error);

/* Puts the loaders kept in the install folder (<folder>/boot, from the last package that carried them) on every
 * ESP with our menu again, then rewrites the menus. job->loaders (16 bytes) gets find_refresh_name(). Errors:
 * not_installed, mount_failed, no_loaders (no copy kept), io, menu_failed. */
int run_reinstall_loaders(const struct apply_job *job, const char **error);
/* is_kept: the install folder holds a complete copy of the loaders; -1 when the install cannot be mounted. */
int has_kept_loaders(const struct apply_job *job, int *is_kept);
