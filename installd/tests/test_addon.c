#include <fcntl.h>
#include <stdlib.h>
#include <unistd.h>

#include "addon.h"
#include "apply.h"
#include "check.h"
#include "fakesys.h"

/* An add-on zip as make_addon.py writes it: addon.img (an ext4 magic is enough here) and addon.json, stored. */
static int open_versioned_zip(const char *name, const char *build, const char *version, struct addon_zip *z)
{
	char cmd[1024];
	snprintf(cmd, sizeof cmd,
		 "cd %s && python3 -I -c 'import sys, zipfile\n"
		 "img = bytearray(8192); img[1080:1082] = b\"\\x53\\xef\"\n"
		 "with zipfile.ZipFile(sys.argv[1], \"w\", zipfile.ZIP_STORED) as z:\n"
		 "    z.writestr(\"addon.img\", bytes(img))\n"
		 "    z.writestr(\"addon.json\", sys.argv[2])' %s-%s.zip "
		 "'{\"format\": 1, \"name\": \"%s\", \"title\": \"T\", \"android\": 17, \"arch\": \"x86_64\", "
		 "\"build\": \"%s\", \"version\": \"%s\"}'",
		 fake_root, name, version, name, build, version);
	if (system(cmd))
		return -1;
	char path[256];
	snprintf(path, sizeof path, "%s-%s.zip", name, version);
	int fd = open(fake_path(path), O_RDONLY | O_CLOEXEC);
	if (fd >= 0 && open_addon_zip(z, fd)) {
		close(fd);
		return -1;
	}
	return fd;
}

static int open_fake_zip(const char *name, const char *build, struct addon_zip *z)
{
	return open_versioned_zip(name, build, "1", z);
}

static const struct partition PART = { .name = "sda1", .disk = "sda", .fs = "ext4" };

static struct apply_job make_job(const char *build, int is_previous)
{
	return (struct apply_job){ .env = &fake_env, .ops = &FAKE_OPS, .target = &PART, .parts = &PART, .count = 1,
				   .folder = "lineage", .id = "", .locale = "", .current_build = build,
				   .is_previous = is_previous, .current_flavor = "microg" };
}

static void on_progress(void *ctx, const char *step, int percent)
{
	(void)ctx;
	(void)step;
	(void)percent;
}

/* The running install: lineage/ on sda1, running build 100. */
static void setup_install(void)
{
	fake_setup();
	fake_disk("sda", 512);
	fake_partition("sda", "sda1", 1, 131072);
	fake_sh("mkdir -p mnt-%s/lineage && touch mnt-sda1/lineage/system.img", "sda1");
}

/* Adds the add-on name made for build to the install running running_build; returns the error, or "" on success. */
static const char *add(const char *name, const char *build, const char *running_build, int is_previous)
{
	struct addon_zip z;
	const char *error = NULL;
	int fd = open_fake_zip(name, build, &z);
	if (fd < 0)
		return "test: no zip";
	struct apply_job job = make_job(running_build, is_previous);
	run_add_addon(&job, &z, on_progress, NULL, &error);
	close(fd);
	return error ? error : "";
}

static int has_addon(const char *file)
{
	char rel[128];
	snprintf(rel, sizeof rel, "mnt-sda1/lineage/addons/%s", file);
	return access(fake_path(rel), F_OK) == 0;
}

static void google_apps_of_the_running_build_goes_in(void)
{
	setup_install();
	CHECK_STR(add("google-apps", "100", "100", 0), "");
	CHECK(has_addon("10-google-apps.img"));
	fake_teardown();
}

/* 20261230-1648's google-apps over a 20261227-2101 system stopped zygote at every start (#790). */
static void google_apps_of_another_build_is_refused(void)
{
	setup_install();
	CHECK_STR(add("google-apps", "200", "100", 0), "addon_other_build");
	CHECK(!has_addon("10-google-apps.img"));
	fake_teardown();
}

/* With an update waiting for the restart the next start runs another build than the one the add-on was made for. */
static void google_apps_waits_for_a_staged_update(void)
{
	setup_install();
	fake_sh("touch mnt-%s/lineage/system.new.img", "sda1");
	CHECK_STR(add("google-apps", "100", "100", 0), "update_pending");
	CHECK(!has_addon("10-google-apps.img"));
	fake_teardown();
}

static void google_apps_waits_for_an_extracted_staged_update(void)
{
	setup_install();
	fake_sh("mkdir -p mnt-%s/lineage/system.new", "sda1");
	CHECK_STR(add("google-apps", "100", "100", 0), "update_pending");
	fake_teardown();
}

/* From the previous system the next start is the current one, of another build. */
static void google_apps_is_refused_from_the_previous_system(void)
{
	setup_install();
	CHECK_STR(add("google-apps", "100", "100", 1), "previous_running");
	CHECK(!has_addon("10-google-apps.img"));
	fake_teardown();
}

/* The WebView only adds files: it goes over any build, with an update staged too. */
static void an_addon_that_follows_no_build_goes_in_anyway(void)
{
	setup_install();
	fake_sh("touch mnt-%s/lineage/system.new.img", "sda1");
	CHECK_STR(add("webview", "200", "100", 0), "");
	CHECK(has_addon("10-webview.img"));
	fake_teardown();
}

/* ---- the add-ons that come with an update ---------------------------------------------- */

#define INSTALL_FOLDER "mnt-sda1/lineage"

/* The add-on zips handed over with an update, open until the test ends. */
struct update_zips {
	struct addon_zip z[UPDATE_ADDONS_MAX];
	int fd[UPDATE_ADDONS_MAX];
	int count;
};

static void take_zip(struct update_zips *s, const char *name, const char *build, const char *version)
{
	s->fd[s->count] = open_versioned_zip(name, build, version, &s->z[s->count]);
	CHECK(s->fd[s->count] >= 0);
	s->count++;
}

static void close_zips(struct update_zips *s)
{
	for (int i = 0; i < s->count; i++)
		close(s->fd[i]);
}

/* The version in the json next to addons/<stem>.img. */
static int has_version(const char *stem, const char *version)
{
	char rel[128], text[512] = "", wanted[64];
	snprintf(rel, sizeof rel, INSTALL_FOLDER "/addons/%s.json", stem);
	FILE *f = fopen(fake_path(rel), "r");
	if (!f)
		return 0;
	text[fread(text, 1, sizeof text - 1, f)] = 0;
	fclose(f);
	snprintf(wanted, sizeof wanted, "\"version\": \"%s\"", version);
	return strstr(text, wanted) != NULL;
}

/* The install running build 100 with google-apps and gemini 1 added over it. */
static void setup_with_addons(void)
{
	setup_install();
	struct addon_zip z;
	int fd = open_versioned_zip("google-apps", "100", "1", &z);
	struct apply_job job = make_job("100", 0);
	const char *error = NULL;
	run_add_addon(&job, &z, on_progress, NULL, &error);
	close(fd);
	fd = open_versioned_zip("gemini", "", "1", &z);
	run_add_addon(&job, &z, on_progress, NULL, &error);
	close(fd);
	CHECK(has_version("10-google-apps", "1") && has_version("11-gemini", "1"));
}

static void ignore_bytes(void *ctx, unsigned long long bytes)
{
	(void)ctx;
	(void)bytes;
}

/* The update to 200 brings the google-apps of its build and the newer gemini: both are staged, and nothing changes in
 * addons/ until the commit, which puts both in place, each where it was. */
static void every_addon_of_an_update_goes_in_with_one_commit(void)
{
	struct update_zips s = { .count = 0 };
	struct addon_set set;
	setup_with_addons();
	take_zip(&s, "google-apps", "200", "2");
	take_zip(&s, "gemini", "", "2");
	CHECK(!check_update_addons(s.z, s.count, "microg", "200"));
	CHECK(!stage_addons(fake_path(INSTALL_FOLDER), s.z, s.count, ignore_bytes, NULL, &set));
	CHECK(has_version("10-google-apps", "1") && has_version("11-gemini", "1"));
	CHECK(!commit_addons(&set));
	CHECK(has_version("10-google-apps", "2"));
	CHECK(has_version("11-gemini", "2"));
	CHECK(!has_addon("10-google-apps.img.tmp") && !has_addon("11-gemini.img.tmp"));
	close_zips(&s);
	fake_teardown();
}

/* An update that fails after the copies leaves the add-ons as they were. */
static void a_dropped_update_leaves_its_addons_as_they_were(void)
{
	struct update_zips s = { .count = 0 };
	struct addon_set set;
	setup_with_addons();
	take_zip(&s, "google-apps", "200", "2");
	take_zip(&s, "gemini", "", "2");
	CHECK(!stage_addons(fake_path(INSTALL_FOLDER), s.z, s.count, ignore_bytes, NULL, &set));
	drop_addons(&set);
	CHECK(has_version("10-google-apps", "1") && has_version("11-gemini", "1"));
	CHECK(!has_addon("10-google-apps.img.tmp") && !has_addon("11-gemini.img.tmp"));
	close_zips(&s);
	fake_teardown();
}

/* The add-ons that follow no build go in first: when the build-bound one then fails, the update is undone, and the
 * google-apps of the new build never lies over the system of the build before (#687). */
static void a_build_bound_addon_is_committed_last(void)
{
	struct update_zips s = { .count = 0 };
	struct addon_set set;
	setup_with_addons();
	take_zip(&s, "google-apps", "200", "2");
	take_zip(&s, "gemini", "", "2");
	CHECK(!stage_addons(fake_path(INSTALL_FOLDER), s.z, s.count, ignore_bytes, NULL, &set));
	fake_sh("rm %s/addons/10-google-apps.img.tmp", INSTALL_FOLDER);
	const char *error = commit_addons(&set);
	CHECK_STR(error ? error : "", "io");
	CHECK(has_version("11-gemini", "2"));
	CHECK(has_version("10-google-apps", "1"));
	drop_addons(&set);
	close_zips(&s);
	fake_teardown();
}

static const char *check_named(const char *a, const char *a_build, const char *b, const char *flavor)
{
	struct addon_zip z[2] = { { .fd = -1 }, { .fd = -1 } };
	snprintf(z[0].name, sizeof z[0].name, "%s", a);
	snprintf(z[0].build, sizeof z[0].build, "%s", a_build);
	snprintf(z[1].name, sizeof z[1].name, "%s", b ? b : "");
	snprintf(z[1].build, sizeof z[1].build, "200"); /* the update's */
	const char *error = check_update_addons(z, b ? 2 : 1, flavor, "200");
	return error ? error : "";
}

/* google-apps is made for one build and for the microG edition; the others go over any build. Each name once, and
 * never Chrome or the WebView next to google-apps (it carries their files). */
static void what_may_come_with_an_update(void)
{
	CHECK_STR(check_named("google-apps", "200", NULL, "microg"), "");
	CHECK_STR(check_named("google-apps", "150", NULL, "microg"), "wrong_base");
	CHECK_STR(check_named("google-apps", "", NULL, "microg"), "wrong_base");
	CHECK_STR(check_named("google-apps", "200", NULL, "gapps"), "bad_request");
	CHECK_STR(check_named("gemini", "150", NULL, "microg"), "");
	CHECK_STR(check_named("webview", "", NULL, "gapps"), "");
	CHECK_STR(check_named("gemini", "", "gemini", "microg"), "bad_request");
	CHECK_STR(check_named("google-apps", "200", "chrome", "microg"), "addon_included");
	CHECK_STR(check_named("webview", "", "google-apps", "microg"), "addon_included");
	struct addon_zip many[UPDATE_ADDONS_MAX + 1] = { { .fd = -1 } };
	CHECK_STR(check_update_addons(many, UPDATE_ADDONS_MAX + 1, "microg", "200") ?: "", "bad_request");
}

int main(void)
{
	RUN(google_apps_of_the_running_build_goes_in);
	RUN(google_apps_of_another_build_is_refused);
	RUN(google_apps_waits_for_a_staged_update);
	RUN(google_apps_waits_for_an_extracted_staged_update);
	RUN(google_apps_is_refused_from_the_previous_system);
	RUN(an_addon_that_follows_no_build_goes_in_anyway);
	RUN(every_addon_of_an_update_goes_in_with_one_commit);
	RUN(a_dropped_update_leaves_its_addons_as_they_were);
	RUN(a_build_bound_addon_is_committed_last);
	RUN(what_may_come_with_an_update);
	return CHECK_DONE();
}
