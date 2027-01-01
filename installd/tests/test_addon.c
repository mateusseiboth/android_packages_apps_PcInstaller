#include <fcntl.h>
#include <stdlib.h>
#include <unistd.h>

#include "addon.h"
#include "apply.h"
#include "check.h"
#include "fakesys.h"

/* An add-on zip as make_addon.py writes it: addon.img (an ext4 magic is enough here) and addon.json, stored. */
static int open_fake_zip(const char *name, const char *build, struct addon_zip *z)
{
	char cmd[1024];
	snprintf(cmd, sizeof cmd,
		 "cd %s && python3 -I -c 'import sys, zipfile\n"
		 "img = bytearray(8192); img[1080:1082] = b\"\\x53\\xef\"\n"
		 "with zipfile.ZipFile(sys.argv[1], \"w\", zipfile.ZIP_STORED) as z:\n"
		 "    z.writestr(\"addon.img\", bytes(img))\n"
		 "    z.writestr(\"addon.json\", sys.argv[2])' %s.zip "
		 "'{\"format\": 1, \"name\": \"%s\", \"title\": \"T\", \"android\": 17, \"arch\": \"x86_64\", \"build\": \"%s\"}'",
		 fake_root, name, name, build);
	if (system(cmd))
		return -1;
	char path[256];
	snprintf(path, sizeof path, "%s.zip", name);
	int fd = open(fake_path(path), O_RDONLY | O_CLOEXEC);
	if (fd >= 0 && open_addon_zip(z, fd)) {
		close(fd);
		return -1;
	}
	return fd;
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

int main(void)
{
	RUN(google_apps_of_the_running_build_goes_in);
	RUN(google_apps_of_another_build_is_refused);
	RUN(google_apps_waits_for_a_staged_update);
	RUN(google_apps_waits_for_an_extracted_staged_update);
	RUN(google_apps_is_refused_from_the_previous_system);
	RUN(an_addon_that_follows_no_build_goes_in_anyway);
	return CHECK_DONE();
}
