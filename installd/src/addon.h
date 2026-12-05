/*
 * Add-ons for the running install: an ext4 image laid over the system by pc-init at boot (the .img files of addons/, see
 * device/pc/pc_x86_64/addons/make_addon.py). The app hands over the add-on zip (addon.img and addon.json,
 * stored without compression); the image goes into addons/<NN>-<name>.img with a <NN>-<name>.json next to it
 * that says who added it. Updates keep addons/ (patches/ goes away); a restart applies a change.
 * An add-on without that json (the ones the installer writes for the Google services choice) is "bundled":
 * listed, never removed here.
 */
#pragma once
#include "apply.h"

#define ADDONS_DIR "addons"
#define ADDON_NAME_MAX 48
#define ADDON_TITLE_MAX 96
#define ADDON_VERSION_MAX 32

/* The zip's addon.img and addon.json, found and checked; the fd stays the caller's. */
struct addon_zip {
	int fd;
	unsigned long long image_offset, image_size;
	char name[ADDON_NAME_MAX + 1];
	char title[ADDON_TITLE_MAX + 1];
	char version[ADDON_VERSION_MAX + 1]; /* addon.json "version", optional: empty when it has none */
};

struct addon_info {
	char name[ADDON_NAME_MAX + 1];
	char title[ADDON_TITLE_MAX + 1];
	char version[ADDON_VERSION_MAX + 1]; /* from the json next to the image; empty for old ones */
	unsigned long long size;
	int is_bundled;
};

/* The file starts like a zip (a seekable regular file only). */
int is_addon_zip(int fd);
/* Errors: bad_package (not a stored zip, wrong format, Android or architecture, not an ext4 image). */
const char *open_addon_zip(struct addon_zip *z, int fd);
/* Errors: not_installed, mount_failed, bad_request (a name the installer keeps), no_room, io.
 * Progress steps: prepare, system, finish. */
int run_add_addon(const struct apply_job *job, const struct addon_zip *z, install_progress progress, void *ctx,
		  const char **error);
/* Errors: bad_request (no such add-on, or a bundled one), io, mount_failed. */
int run_remove_addon(const struct apply_job *job, const char *name, const char **error);

typedef void (*addon_listener)(void *ctx, const struct addon_info *addon);
/* Every add-on in name order; -1 when the install cannot be mounted. */
int list_addons(const struct apply_job *job, addon_listener each, void *ctx);
