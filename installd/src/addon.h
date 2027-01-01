/*
 * Add-ons for the running install: an ext4 image laid over the system by pc-init at boot (the .img files of addons/, see
 * device/pc/pc_x86_64/addons/make_addon.py). The app hands over the add-on zip (addon.img and addon.json,
 * stored without compression); the image goes into addons/<NN>-<name>.img with a <NN>-<name>.json next to it
 * that says who added it. Updates keep addons/ (patches/ goes away); a restart applies a change.
 * An add-on without that json (the ones the installer writes for the Google services choice) is "bundled":
 * listed, never removed here.
 */
#pragma once
#include <limits.h>

#include "apply.h"
#include "treecopy.h"

#define ADDONS_DIR "addons"
#define ADDON_NAME_MAX 48
#define ADDON_TITLE_MAX 96
#define ADDON_VERSION_MAX 32
#define ADDON_BUILD_MAX 23
/* The Google services on top of the microG edition (addons/make_addon.py google-apps). */
#define GOOGLE_APPS_ADDON "google-apps"
/* Chrome for desktop and Google's WebView have their own add-ons, and the google-apps add-on carries the same files:
 * neither stacks with google-apps. */
#define CHROME_ADDON "chrome"
#define WEBVIEW_ADDON "webview"
#define INCLUDED_ADDONS 2 /* how many add-ons google-apps includes (addon.c INCLUDED_IN_GOOGLE_APPS) */
/* Add-on zips on the live USB drive, at the root of the partition holding the live system (pc-init lays them over the
 * live session; the installer copies the Google apps one into a new install instead of downloading it). */
#define LIVE_ADDONS_DIR "lineage-pc-addons"

/* The zip's addon.img and addon.json, found and checked; the fd stays the caller's. */
struct addon_zip {
	int fd;
	unsigned long long image_offset, image_size;
	char name[ADDON_NAME_MAX + 1];
	char title[ADDON_TITLE_MAX + 1];
	char version[ADDON_VERSION_MAX + 1]; /* addon.json "version", optional: empty when it has none */
	char build[ADDON_BUILD_MAX + 1];     /* addon.json "build": the ro.system.build.date.utc it was made for, or empty */
	char requires[ADDON_NAME_MAX + 1];   /* addon.json "requires": the add-on it needs installed, or empty */
};

/* An add-on copied into addons/<stem>.img.tmp, waiting for the commit of the update it came with. */
struct addon_stage {
	const struct addon_zip *z;
	char dir[PATH_MAX / 2 + 16];   /* <install folder>/addons */
	char stem[NAME_MAX + 1];       /* NN-name */
	char included[INCLUDED_ADDONS][NAME_MAX + 1]; /* images of the add-ons google-apps includes, taken out on
							 commit; empty when none */
	int is_staged;
};

struct addon_info {
	char name[ADDON_NAME_MAX + 1];
	char title[ADDON_TITLE_MAX + 1];
	char version[ADDON_VERSION_MAX + 1]; /* from the json next to the image; empty for old ones */
	char requires[ADDON_NAME_MAX + 1];   /* the add-on it was added over (its addon.json "requires"), or empty */
	unsigned long long size;
	int is_bundled;
};

/* The file starts like a zip (a seekable regular file only). */
int is_addon_zip(int fd);
/* Errors: bad_package (not a stored zip, wrong format, Android or architecture, not an ext4 image). */
const char *open_addon_zip(struct addon_zip *z, int fd);
/* Installing google-apps removes the chrome and webview add-ons in the same call (their files are in google-apps).
 * A build-bound add-on (google-apps) goes in only when the next start runs the build it was made for.
 * Errors: not_installed, mount_failed, addon_other_build (build-bound, made for another build than the running one),
 * update_pending (build-bound, with an update waiting for the restart), previous_running (build-bound, from the
 * previous system), bad_request (a name the installer keeps), addon_included (chrome or webview
 * while google-apps is installed), addon_requires (the add-on its addon.json "requires" names is not installed:
 * gemini without google-apps), no_room, io.
 * Progress steps: prepare, system, finish. */
int run_add_addon(const struct apply_job *job, const struct addon_zip *z, install_progress progress, void *ctx,
		  const char **error);
/* For an update that brings an add-on (run_apply): copies z into folder/addons/<stem>.img.tmp, which pc-init does
 * not read. The caller checked the room. Errors: bad_request, addon_included, addon_requires, bad_package, no_room, io. */
const char *stage_addon(const char *folder, const struct addon_zip *z, copy_progress on_bytes, void *ctx,
			struct addon_stage *out);
/* Renames the staged image into place, writes its json and takes the chrome and webview add-ons out (google-apps).
 * Errors: io. */
const char *commit_addon(struct addon_stage *st);
/* Deletes a staged image that was not committed. */
void drop_addon(struct addon_stage *st);

/* How many add-ons one update may bring (APPLY_PACKAGE: the descriptors after the package). */
#define UPDATE_ADDONS_MAX 6

/* The add-ons that come with an update: every installed one the list has newer, and the google-apps add-on made for the
 * update's build. All are staged before the commit, so the new system and its add-ons start together, after one
 * restart. */
struct addon_set {
	struct addon_stage stages[UPDATE_ADDONS_MAX];
	int count;
};

/* True when one of the count zips is called name. */
int has_addon_named(const struct addon_zip *zips, int count, const char *name);
/* Whether the count zips may come with an update of flavor made for build: a build-bound add-on (google-apps) only
 * made for that build, google-apps only with the microG edition, each name once, chrome and webview never next to
 * google-apps, at most UPDATE_ADDONS_MAX. The others go over any build. Errors: bad_request, wrong_base,
 * addon_included. */
const char *check_update_addons(const struct addon_zip *zips, int count, const char *flavor, const char *build);
/* stage_addon for each of the count zips, in order; out->count says how many were tried (drop_addons cleans up). */
const char *stage_addons(const char *folder, const struct addon_zip *zips, int count, copy_progress on_bytes,
			 void *ctx, struct addon_set *out);
/* commit_addon for every staged one: those that follow no build first, the build-bound ones last, so a failure never
 * leaves an add-on made for the new build over the system of the build before. Errors: io. */
const char *commit_addons(struct addon_set *set);
/* drop_addon for every one still staged. */
void drop_addons(struct addon_set *set);
/* True when z was made for build (ro.system.build.date.utc), or when either is unknown (an add-on that names no build). */
int is_addon_for_build(const struct addon_zip *z, const char *build);
/* The add-on zip called name in dir, a folder of add-on zips as they are downloaded (lineage-pc-addons/ on the live USB
 * drive, LIVE_ADDONS_DIR): the last one in name order (the newest release) made for build. Returns its open descriptor
 * with z filled, or -1 when there is none. */
int find_addon_in_dir(const char *dir, const char *name, const char *build, struct addon_zip *z);
/* Also removes the add-ons that require name (gemini goes with google-apps).
 * Errors: bad_request (no such add-on, or a bundled one), io, mount_failed. */
int run_remove_addon(const struct apply_job *job, const char *name, const char **error);

typedef void (*addon_listener)(void *ctx, const struct addon_info *addon);
/* Every add-on in name order; -1 when the install cannot be mounted. */
int list_addons(const struct apply_job *job, addon_listener each, void *ctx);
