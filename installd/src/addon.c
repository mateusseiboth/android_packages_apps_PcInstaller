#define _GNU_SOURCE
#include "addon.h"

#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <unistd.h>

#include "json.h"
#include "layout.h"
#include "manifest.h"
#include "plan.h"
#include "treecopy.h"
#include "util.h"

#define ADDON_FORMAT 1
#define ADDON_ANDROID 17
#define ADDON_ARCH "x86_64"
#define ADDON_MARGIN (32ULL << 20)
#define ADDON_JSON_MAX 4096
#define ZIP_DIR_MAX (64 * 1024)
#define ZIP_TAIL_MAX (ZIP_DIR_MAX + 22)
#define ZIP_MAX_ENTRIES 16
#define EXT4_MAGIC_OFFSET 1080
#define EXT4_MIN_BYTES 4096
#define COPY_CHUNK (1 << 20)
#define MAX_ADDONS 64
#define FIRST_PREFIX 10
#define LAST_PREFIX 99
#define JSON_TOKENS 32

/* What the installer writes for the Google services choice (make_addon.py); a person's add-on cannot take them. */
static const char *const KEPT_NAMES[] = { "google", "none" };

/* ---- the zip -------------------------------------------------------------------------- */

static unsigned read_u16(const unsigned char *p) { return (unsigned)(p[0] | p[1] << 8); }

static unsigned long long read_u32(const unsigned char *p)
{
	return (unsigned long long)p[0] | (unsigned long long)p[1] << 8 | (unsigned long long)p[2] << 16 |
	       (unsigned long long)p[3] << 24;
}

int is_addon_zip(int fd)
{
	struct stat st;
	unsigned char magic[4];
	return !fstat(fd, &st) && S_ISREG(st.st_mode) && pread(fd, magic, sizeof magic, 0) == (ssize_t)sizeof magic &&
	       !memcmp(magic, "PK\3\4", sizeof magic);
}

struct zip_entry {
	unsigned long long offset, size;
};

/* The central directory: where it is and how long, from the end-of-directory record at the file's tail. */
static int find_directory(int fd, unsigned long long file_size, unsigned long long *offset, size_t *len,
			  unsigned *count)
{
	unsigned char tail[ZIP_TAIL_MAX];
	size_t n = file_size < sizeof tail ? (size_t)file_size : sizeof tail;
	if (n < 22 || pread(fd, tail, n, (off_t)(file_size - n)) != (ssize_t)n)
		return -1;
	for (size_t i = n - 22 + 1; i-- > 0;) {
		if (memcmp(tail + i, "PK\5\6", 4))
			continue;
		*count = read_u16(tail + i + 10);
		*len = (size_t)read_u32(tail + i + 12);
		*offset = read_u32(tail + i + 16);
		return *count == 0xFFFF || *len == 0xFFFFFFFF || *offset == 0xFFFFFFFF || *len > ZIP_DIR_MAX ||
				       *offset + *len > file_size
			       ? -1
			       : 0;
	}
	return -1;
}

/* Where the stored data of the entry whose central record is at p begins; only uncompressed, unencrypted ones. */
static int locate_data(int fd, unsigned long long file_size, const unsigned char *p, struct zip_entry *out)
{
	unsigned char local[30];
	unsigned long long header = read_u32(p + 42);
	if ((read_u16(p + 8) & 1) || read_u16(p + 10) != 0 || read_u32(p + 20) != read_u32(p + 24) ||
	    header + sizeof local > file_size || pread(fd, local, sizeof local, (off_t)header) != (ssize_t)sizeof local ||
	    memcmp(local, "PK\3\4", 4))
		return -1;
	out->offset = header + sizeof local + read_u16(local + 26) + read_u16(local + 28);
	out->size = read_u32(p + 24);
	return out->offset + out->size > file_size ? -1 : 0;
}

/* Finds the members by name in the central directory; -1 when one is missing or not stored plainly. */
static int find_members(int fd, unsigned long long file_size, struct zip_entry *image, struct zip_entry *json)
{
	static unsigned char dir[ZIP_DIR_MAX];
	unsigned long long offset;
	size_t len, at = 0;
	unsigned count, found = 0;
	if (find_directory(fd, file_size, &offset, &len, &count) || count > ZIP_MAX_ENTRIES ||
	    pread(fd, dir, len, (off_t)offset) != (ssize_t)len)
		return -1;
	for (unsigned i = 0; i < count; i++) {
		if (at + 46 > len || memcmp(dir + at, "PK\1\2", 4))
			return -1;
		size_t name_len = read_u16(dir + at + 28);
		size_t step = 46 + name_len + read_u16(dir + at + 30) + read_u16(dir + at + 32);
		if (at + step > len)
			return -1;
		const char *name = (const char *)dir + at + 46;
		struct zip_entry *wanted = name_len == 9 && !memcmp(name, "addon.img", 9)	    ? image
					   : name_len == 10 && !memcmp(name, "addon.json", 10) ? json
											       : NULL;
		if (wanted && (locate_data(fd, file_size, dir + at, wanted) || (found & (wanted == image ? 1u : 2u))))
			return -1;
		found |= wanted ? (wanted == image ? 1u : 2u) : 0;
		at += step;
	}
	return found == 3 ? 0 : -1;
}

/* ---- addon.json ----------------------------------------------------------------------- */

static int is_valid_addon_name(const char *name)
{
	size_t len = strlen(name);
	return is_valid_patch_name(name) && len <= ADDON_NAME_MAX;
}

static int is_kept_name(const char *name)
{
	for (size_t i = 0; i < sizeof KEPT_NAMES / sizeof *KEPT_NAMES; i++)
		if (!strcmp(name, KEPT_NAMES[i]))
			return 1;
	return 0;
}

/* The title goes into a json and onto the screen: no quotes, backslashes or control bytes. */
static void clean_title(char *title)
{
	for (char *c = title; *c; c++)
		if ((unsigned char)*c < 0x20 || *c == '"' || *c == '\\' || *c == 0x7f)
			*c = ' ';
}

static int is_number(const char *text, const struct json_token *t, int obj, const char *key, unsigned long long want)
{
	unsigned long long value;
	return !read_json_u64(text, t, find_json_key(text, t, obj, key), &value) && value == want;
}

static int copy_key(const char *text, const struct json_token *t, const char *key, char *out, size_t cap)
{
	int v = find_json_key(text, t, 0, key);
	return v < 0 ? -1 : copy_json_string(text, t, v, out, cap);
}

/* "requires": the add-on this one needs laid under it (make_addon.py REQUIRES: gemini needs google-apps). At most one
 * name; a list that cannot be read, or names more, makes the zip unreadable, so a requirement is never dropped. */
static int read_requires(const char *text, const struct json_token *t, struct addon_zip *z)
{
	int list = find_json_key(text, t, 0, "requires");
	z->requires[0] = '\0';
	if (list < 0 || (t[list].type == JSON_ARRAY && !t[list].count))
		return 0;
	int item = t[list].type == JSON_ARRAY && t[list].count == 1 ? find_json_item(t, list, 0) : -1;
	if (item >= 0 && !copy_json_string(text, t, item, z->requires, sizeof z->requires) &&
	    is_valid_addon_name(z->requires))
		return 0;
	z->requires[0] = '\0';
	return -1;
}

static int read_addon_json(const char *text, size_t len, struct addon_zip *z)
{
	struct json_token t[JSON_TOKENS];
	char arch[16];
	if (parse_json(text, len, t, JSON_TOKENS) < 1 || t[0].type != JSON_OBJECT ||
	    !is_number(text, t, 0, "format", ADDON_FORMAT) || !is_number(text, t, 0, "android", ADDON_ANDROID) ||
	    copy_key(text, t, "arch", arch, sizeof arch) || strcmp(arch, ADDON_ARCH) ||
	    copy_key(text, t, "name", z->name, sizeof z->name) || !is_valid_addon_name(z->name) ||
	    copy_key(text, t, "title", z->title, sizeof z->title) || read_requires(text, t, z))
		return -1;
	clean_title(z->title);
	/* The version is optional and compared by the app as text: an unreadable one counts as none. */
	if (copy_key(text, t, "version", z->version, sizeof z->version))
		z->version[0] = '\0';
	clean_title(z->version);
	/* The system build the add-on was checked against (make_addon.py --build); optional for a person's add-on. */
	if (copy_key(text, t, "build", z->build, sizeof z->build) || z->build[strspn(z->build, "0123456789")])
		z->build[0] = '\0';
	if (!*z->title)
		snprintf(z->title, sizeof z->title, "%s", z->name);
	return 0;
}

static int is_ext4_image(int fd, const struct zip_entry *image)
{
	unsigned char magic[2];
	return image->size >= EXT4_MIN_BYTES &&
	       pread(fd, magic, sizeof magic, (off_t)(image->offset + EXT4_MAGIC_OFFSET)) == (ssize_t)sizeof magic &&
	       magic[0] == 0x53 && magic[1] == 0xEF;
}

const char *open_addon_zip(struct addon_zip *z, int fd)
{
	struct stat st;
	struct zip_entry image, json;
	char text[ADDON_JSON_MAX + 1];
	*z = (struct addon_zip){ .fd = fd };
	if (fstat(fd, &st) || !S_ISREG(st.st_mode) || find_members(fd, (unsigned long long)st.st_size, &image, &json) ||
	    !json.size || json.size > ADDON_JSON_MAX ||
	    pread(fd, text, json.size, (off_t)json.offset) != (ssize_t)json.size ||
	    read_addon_json(text, json.size, z) || !is_ext4_image(fd, &image))
		return "bad_package";
	z->image_offset = image.offset;
	z->image_size = image.size;
	return NULL;
}

int is_addon_for_build(const struct addon_zip *z, const char *build)
{
	return !*build || !*z->build || !strcmp(z->build, build);
}

/* The add-ons made for one system build (PcInstaller core BUILD_BOUND_ADDONS): the google-apps add-on of 20261230-1648
 * laid over a 20261228-1403 install stopped zygote at every start (#687, #790). */
static const char *const BUILD_BOUND[] = { GOOGLE_APPS_ADDON };

static int is_build_bound(const struct addon_zip *z)
{
	for (size_t i = 0; i < sizeof BUILD_BOUND / sizeof *BUILD_BOUND; i++)
		if (!strcmp(z->name, BUILD_BOUND[i]))
			return 1;
	return 0;
}

/* ---- add-on zips in a folder (the live USB drive's lineage-pc-addons/) ------------------ */

static int is_zip_name(const char *file)
{
	size_t len = strlen(file);
	return len > 4 && !strcasecmp(file + len - 4, ".zip");
}

static int compare_names(const void *a, const void *b) { return strcmp(a, b); }

/* An add-on zip that cannot be read, or another add-on, is skipped. */
static int open_wanted_zip(const char *path, const char *name, const char *build, struct addon_zip *z)
{
	int fd = open(path, O_RDONLY | O_CLOEXEC);
	if (fd >= 0 && !open_addon_zip(z, fd) && !strcmp(z->name, name) && is_addon_for_build(z, build))
		return fd;
	if (fd >= 0)
		close(fd);
	return -1;
}

int find_addon_in_dir(const char *dir, const char *name, const char *build, struct addon_zip *z)
{
	static char files[MAX_ADDONS][NAME_MAX + 1];
	char path[PATH_MAX];
	int count = 0, fd = -1;
	DIR *d = opendir(dir);
	for (struct dirent *e; d && count < MAX_ADDONS && (e = readdir(d));)
		if (is_zip_name(e->d_name))
			snprintf(files[count++], sizeof files[0], "%s", e->d_name);
	if (d)
		closedir(d);
	qsort(files, (size_t)count, sizeof files[0], compare_names);
	/* google-apps-<version>-<stamp>.zip: the newest release sorts last. */
	for (int i = count; fd < 0 && i-- > 0;) {
		snprintf(path, sizeof path, "%s/%s", dir, files[i]);
		fd = open_wanted_zip(path, name, build, z);
	}
	return fd;
}

/* ---- the install folder --------------------------------------------------------------- */

struct addon_run {
	const struct apply_job *job;
	char target[PATH_MAX / 4], folder[PATH_MAX / 2], dir[PATH_MAX / 2 + 16];
	int is_mounted;
};

static const char *open_run(struct addon_run *r, const struct apply_job *job)
{
	char dev[PATH_MAX];
	*r = (struct addon_run){ .job = job };
	snprintf(r->target, sizeof r->target, "%s/target", job->env->work);
	snprintf(r->folder, sizeof r->folder, "%s/%s", r->target, job->folder);
	snprintf(r->dir, sizeof r->dir, "%s/" ADDONS_DIR, r->folder);
	snprintf(dev, sizeof dev, "%s/%s", job->env->dev_dir, job->target->name);
	make_dirs(r->target, 0700);
	/* Read-write like pc-init's mount of it: the kernel refuses a second mount with another mode. */
	if (job->ops->mount(job->env, dev, r->target, find_mount_type(job->target->fs), 0))
		return "mount_failed";
	r->is_mounted = 1;
	return NULL;
}

static void close_run(struct addon_run *r)
{
	if (r->is_mounted)
		r->job->ops->umount(r->job->env, r->target);
	r->is_mounted = 0;
}

static void build_path(const struct addon_run *r, const char *file, char *out, size_t cap)
{
	snprintf(out, cap, "%s/%s", r->dir, file);
}

/* ---- what addons/ holds --------------------------------------------------------------- */

struct addon_file {
	char file[NAME_MAX + 1]; /* NN-name.img */
	struct addon_info info;
	int prefix;              /* NN, -1 when the file has none */
};

static int compare_files(const void *a, const void *b)
{
	return strcmp(((const struct addon_file *)a)->file, ((const struct addon_file *)b)->file);
}

/* "NN-name.img": the name after the two digits and a dash, or the whole stem. */
static int split_file_name(const char *file, char *name, size_t cap)
{
	size_t len = strlen(file);
	int has_prefix = len > 3 && isdigit((unsigned char)file[0]) && isdigit((unsigned char)file[1]) && file[2] == '-';
	snprintf(name, cap, "%.*s", (int)(len - 4 - (has_prefix ? 3 : 0)), file + (has_prefix ? 3 : 0));
	return has_prefix ? (file[0] - '0') * 10 + (file[1] - '0') : -1;
}

static int is_image_name(const char *file)
{
	size_t len = strlen(file);
	return len > 4 && !strcmp(file + len - 4, ".img");
}

/* The title the person's add-on was added with; false for what the installer wrote (no json next to it). */
static int read_sidecar(const struct addon_run *r, const char *file, struct addon_info *out)
{
	char json_file[NAME_MAX + 1], path[PATH_MAX];
	unsigned char *data = NULL;
	size_t len = 0;
	struct json_token t[JSON_TOKENS];
	snprintf(json_file, sizeof json_file, "%.*s.json", (int)(strlen(file) - 4), file);
	build_path(r, json_file, path, sizeof path);
	if (load_file(path, ADDON_JSON_MAX, &data, &len))
		return 0;
	int ok = parse_json((const char *)data, len, t, JSON_TOKENS) >= 1 && t[0].type == JSON_OBJECT &&
		 !copy_key((const char *)data, t, "title", out->title, sizeof out->title);
	if (ok && copy_key((const char *)data, t, "version", out->version, sizeof out->version))
		out->version[0] = '\0';
	/* What it was added over (addon.json "requires"); sidecars written before that have none. */
	if (ok && copy_key((const char *)data, t, "requires", out->requires, sizeof out->requires))
		out->requires[0] = '\0';
	free(data);
	return ok;
}

static void fill_file(const struct addon_run *r, const char *file, struct addon_file *out)
{
	struct stat st;
	char path[PATH_MAX];
	snprintf(out->file, sizeof out->file, "%s", file);
	out->prefix = split_file_name(file, out->info.name, sizeof out->info.name);
	snprintf(out->info.title, sizeof out->info.title, "%s", out->info.name);
	out->info.version[0] = '\0';
	out->info.requires[0] = '\0';
	out->info.is_bundled = !read_sidecar(r, file, &out->info) || is_kept_name(out->info.name);
	build_path(r, file, path, sizeof path);
	out->info.size = !lstat(path, &st) ? (unsigned long long)st.st_size : 0;
}

/* Every .img in addons/ in name order, the order pc-init lays them in. */
static int read_files(const struct addon_run *r, struct addon_file *files)
{
	int count = 0;
	DIR *d = opendir(r->dir);
	for (struct dirent *e; d && count < MAX_ADDONS && (e = readdir(d));)
		if (is_image_name(e->d_name) && strlen(e->d_name) < NAME_MAX)
			fill_file(r, e->d_name, &files[count++]);
	if (d)
		closedir(d);
	qsort(files, (size_t)count, sizeof *files, compare_files);
	return count;
}

static const struct addon_file *find_file(const struct addon_file *files, int count, const char *name)
{
	for (int i = 0; i < count; i++)
		if (!strcmp(files[i].info.name, name))
			return &files[i];
	return NULL;
}

/* A new add-on goes after every one there; the same name keeps its place. */
static int find_next_prefix(const struct addon_file *files, int count)
{
	int next = FIRST_PREFIX;
	for (int i = 0; i < count; i++)
		next = files[i].prefix >= next ? files[i].prefix + 1 : next;
	return next;
}

/* ---- adding --------------------------------------------------------------------------- */

static const char *find_io_error(void) { return errno == ENOSPC ? "no_room" : "io"; }

static const char *check_room(const char *dir, unsigned long long need)
{
	struct statvfs sv;
	make_dirs(dir, 0755);
	if (statvfs(dir, &sv))
		return "io";
	return (unsigned long long)sv.f_bavail * sv.f_frsize < need + ADDON_MARGIN ? "no_room" : NULL;
}

/* Copies the image out of the zip; on_bytes gets each chunk written. */
static const char *copy_image(const struct addon_zip *z, const char *tmp, copy_progress on_bytes, void *ctx)
{
	unsigned char *buf = malloc(COPY_CHUNK);
	int out = buf ? open(tmp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644) : -1;
	const char *error = out < 0 ? "io" : NULL;
	for (unsigned long long done = 0; !error && done < z->image_size;) {
		unsigned long long left = z->image_size - done;
		ssize_t n = pread(z->fd, buf, left < COPY_CHUNK ? (size_t)left : COPY_CHUNK, (off_t)(z->image_offset + done));
		errno = 0;
		if (n <= 0 || write_all(out, buf, (size_t)n))
			error = n <= 0 ? "bad_package" : find_io_error();
		done += n > 0 ? (unsigned long long)n : 0;
		if (n > 0)
			on_bytes(ctx, (unsigned long long)n);
	}
	if (out >= 0)
		error = error ? error : (fsync(out) ? "io" : NULL);
	if (out >= 0)
		close(out);
	free(buf);
	return error;
}

static void build_stage_path(const struct addon_stage *st, const char *suffix, char *out, size_t cap)
{
	snprintf(out, cap, "%s/%s%s", st->dir, st->stem, suffix);
}

static int save_sidecar(const struct addon_stage *st)
{
	const struct addon_zip *z = st->z;
	char text[ADDON_TITLE_MAX + 2 * ADDON_NAME_MAX + ADDON_VERSION_MAX + 100], path[PATH_MAX];
	snprintf(text, sizeof text,
		 "{\n  \"name\": \"%s\",\n  \"title\": \"%s\",\n  \"version\": \"%s\",\n  \"requires\": \"%s\"\n}\n",
		 z->name, z->title, z->version, z->requires);
	build_stage_path(st, ".json", path, sizeof path);
	return save_text_file(path, text);
}

/* Deletes an add-on's image and the json next to it; file is NN-name.img. */
static int remove_addon_files(const char *dir, const char *file)
{
	char path[PATH_MAX];
	snprintf(path, sizeof path, "%s/%s", dir, file);
	int failed = remove_tree(path);
	snprintf(path, sizeof path, "%s/%.*s.json", dir, (int)strlen(file) - 4, file);
	return remove_tree(path) || failed;
}

/* The add-ons whose files google-apps carries too. */
static const char *const INCLUDED_IN_GOOGLE_APPS[INCLUDED_ADDONS] = { CHROME_ADDON, WEBVIEW_ADDON };

static int is_included_in_google_apps(const char *name)
{
	for (int i = 0; i < INCLUDED_ADDONS; i++)
		if (!strcmp(name, INCLUDED_IN_GOOGLE_APPS[i]))
			return 1;
	return 0;
}

/* google-apps has the files of the add-ons it includes: the same commit takes the installed ones out. */
static void plan_included_removal(const struct addon_file *files, int count, struct addon_stage *st)
{
	for (int i = 0; i < INCLUDED_ADDONS; i++) {
		const struct addon_file *included = find_file(files, count, INCLUDED_IN_GOOGLE_APPS[i]);
		if (included && !included->info.is_bundled)
			snprintf(st->included[i], sizeof st->included[i], "%s", included->file);
	}
}

static int remove_included_addons(const struct addon_stage *st)
{
	int failed = 0;
	for (int i = 0; i < INCLUDED_ADDONS; i++)
		failed |= *st->included[i] && remove_addon_files(st->dir, st->included[i]);
	return failed;
}

/* Where z goes in addons/ (the same name keeps its place) and the add-ons it replaces; the checks of a person's
 * add-on. */
static const char *plan_addon(const struct addon_run *r, const struct addon_zip *z, struct addon_stage *st)
{
	static struct addon_file files[MAX_ADDONS];
	const char *error = is_kept_name(z->name) ? "bad_request" : NULL;
	int count = error ? 0 : read_files(r, files);
	const struct addon_file *same = error ? NULL : find_file(files, count, z->name);
	int prefix = find_next_prefix(files, count);
	if (!error && same && same->info.is_bundled)
		error = "bad_request";
	/* Chrome and the WebView are part of google-apps: refuse them while that one is in, so the same files never come
	 * from two add-ons. */
	if (!error && is_included_in_google_apps(z->name) && find_file(files, count, GOOGLE_APPS_ADDON))
		error = "addon_included";
	/* An add-on that needs another one (gemini needs google-apps) goes in only over it. */
	if (!error && *z->requires && !find_file(files, count, z->requires))
		error = "addon_requires";
	if (!error && !same && (prefix > LAST_PREFIX || count >= MAX_ADDONS))
		error = "io";
	if (error)
		return error;
	*st = (struct addon_stage){ .z = z };
	snprintf(st->dir, sizeof st->dir, "%s", r->dir);
	if (same)
		snprintf(st->stem, sizeof st->stem, "%.*s", (int)strlen(same->file) - 4, same->file);
	if (!same)
		snprintf(st->stem, sizeof st->stem, "%02d-%s", prefix, z->name);
	if (!strcmp(z->name, GOOGLE_APPS_ADDON))
		plan_included_removal(files, count, st);
	return NULL;
}

/* addons/<stem>.img.tmp: pc-init reads only .img files, so nothing changes until the commit. */
static const char *write_stage(struct addon_stage *st, copy_progress on_bytes, void *ctx)
{
	char tmp[PATH_MAX];
	build_stage_path(st, ".img.tmp", tmp, sizeof tmp);
	make_dirs(st->dir, 0755);
	const char *error = copy_image(st->z, tmp, on_bytes, ctx);
	st->is_staged = !error;
	if (error)
		remove_tree(tmp);
	return error;
}

const char *stage_addon(const char *folder, const struct addon_zip *z, copy_progress on_bytes, void *ctx,
			struct addon_stage *out)
{
	struct addon_run r = { 0 };
	snprintf(r.dir, sizeof r.dir, "%s/" ADDONS_DIR, folder);
	const char *error = plan_addon(&r, z, out);
	return error ? error : write_stage(out, on_bytes, ctx);
}

/* The image takes its name, then the json that says who added it; the add-ons google-apps includes go. */
const char *commit_addon(struct addon_stage *st)
{
	char tmp[PATH_MAX], path[PATH_MAX];
	build_stage_path(st, ".img.tmp", tmp, sizeof tmp);
	build_stage_path(st, ".img", path, sizeof path);
	if (!st->is_staged || rename(tmp, path))
		return "io";
	st->is_staged = 0;
	if (save_sidecar(st)) {
		remove_tree(path);
		return "io";
	}
	return remove_included_addons(st) ? "io" : NULL;
}

void drop_addon(struct addon_stage *st)
{
	char tmp[PATH_MAX];
	build_stage_path(st, ".img.tmp", tmp, sizeof tmp);
	remove_tree(tmp);
	st->is_staged = 0;
	rmdir(st->dir); /* only when empty */
}

/* ---- the add-ons that come with an update ----------------------------------------------- */

int has_addon_named(const struct addon_zip *zips, int count, const char *name)
{
	for (int i = 0; i < count; i++)
		if (!strcmp(zips[i].name, name))
			return 1;
	return 0;
}

/* What an update is made for, for the rules below. */
struct update_target {
	const char *flavor, *build;
};

static int is_named_twice(const struct addon_zip *zips, int i, const struct update_target *t)
{
	(void)t;
	return has_addon_named(zips, i, zips[i].name);
}

/* The Google apps edition's system already has Google's apps (check_addon_edition, server.c). */
static int is_google_apps_off_microg(const struct addon_zip *zips, int i, const struct update_target *t)
{
	return !strcmp(zips[i].name, GOOGLE_APPS_ADDON) && strcmp(t->flavor, "microg");
}

/* A build-bound add-on must be made for the update's build exactly: one that names no build could be any. */
static int is_made_for_another_build(const struct addon_zip *zips, int i, const struct update_target *t)
{
	return is_build_bound(&zips[i]) && strcmp(zips[i].build, t->build);
}

static const struct {
	int (*is_refused)(const struct addon_zip *zips, int i, const struct update_target *t);
	const char *error;
} UPDATE_ADDON_RULES[] = {
	{ is_named_twice, "bad_request" },
	{ is_google_apps_off_microg, "bad_request" },
	{ is_made_for_another_build, "wrong_base" },
};

/* Chrome and the WebView next to google-apps, in either order: google-apps carries their files. */
static int has_included_next_to_google_apps(const struct addon_zip *zips, int count)
{
	int is_included = 0;
	for (int i = 0; i < count; i++)
		is_included |= is_included_in_google_apps(zips[i].name);
	return is_included && has_addon_named(zips, count, GOOGLE_APPS_ADDON);
}

const char *check_update_addons(const struct addon_zip *zips, int count, const char *flavor, const char *build)
{
	const struct update_target t = { flavor, build };
	if (count > UPDATE_ADDONS_MAX)
		return "bad_request";
	for (int i = 0; i < count; i++)
		for (size_t k = 0; k < sizeof UPDATE_ADDON_RULES / sizeof *UPDATE_ADDON_RULES; k++)
			if (UPDATE_ADDON_RULES[k].is_refused(zips, i, &t))
				return UPDATE_ADDON_RULES[k].error;
	return has_included_next_to_google_apps(zips, count) ? "addon_included" : NULL;
}

const char *stage_addons(const char *folder, const struct addon_zip *zips, int count, copy_progress on_bytes,
			 void *ctx, struct addon_set *out)
{
	const char *error = count > UPDATE_ADDONS_MAX ? "bad_request" : NULL;
	*out = (struct addon_set){ .count = 0 };
	for (int i = 0; !error && i < count; i++) {
		out->count = i + 1;
		error = stage_addon(folder, &zips[i], on_bytes, ctx, &out->stages[i]);
	}
	return error;
}

const char *commit_addons(struct addon_set *set)
{
	const char *error = NULL;
	for (int is_bound = 0; is_bound < 2; is_bound++)
		for (int i = 0; !error && i < set->count; i++)
			error = is_build_bound(set->stages[i].z) == is_bound ? commit_addon(&set->stages[i]) : NULL;
	return error;
}

void drop_addons(struct addon_set *set)
{
	for (int i = 0; i < set->count; i++)
		if (set->stages[i].is_staged)
			drop_addon(&set->stages[i]);
}

/* Progress of a lone add-on: the bytes copied as 0..99 of the "system" step. */
struct copy_meter {
	install_progress progress;
	void *ctx;
	unsigned long long done, total;
	int percent;
};

static void on_copied(void *ctx, unsigned long long bytes)
{
	struct copy_meter *m = ctx;
	m->done += bytes;
	int percent = (int)(m->done * 99 / (m->total ? m->total : 1));
	if (percent != m->percent)
		m->progress(m->ctx, "system", m->percent = percent);
}

static const char *add_to_folder(const struct addon_run *r, const struct addon_zip *z, install_progress progress,
				 void *ctx)
{
	struct addon_stage st = { 0 };
	struct copy_meter meter = { progress, ctx, 0, z->image_size, -1 };
	const char *error = check_room(r->dir, z->image_size);
	error = error ? error : plan_addon(r, z, &st);
	error = error ? error : write_stage(&st, on_copied, &meter);
	error = error ? error : commit_addon(&st);
	if (error && st.is_staged)
		drop_addon(&st);
	return error;
}

/* ---- the build the next start runs ---------------------------------------------------- */

/* A build-bound add-on goes in only when the next start runs the build it was made for: the running one, with no
 * update waiting for the restart and not from the previous system (the next start is the current one). The person
 * updates the system first; the update brings the add-on of its own build, and System updates offers it after the
 * restart. An add-on or a system whose build is unknown is not held back (is_addon_for_build). */
static int is_previous_running(const struct addon_run *r, const struct addon_zip *z)
{
	(void)z;
	return r->job->is_previous;
}

static int is_update_waiting(const struct addon_run *r, const struct addon_zip *z)
{
	(void)z;
	return is_update_staged(r->folder);
}

static int is_other_build(const struct addon_run *r, const struct addon_zip *z)
{
	return !is_addon_for_build(z, r->job->current_build);
}

static const struct {
	int (*is_held)(const struct addon_run *r, const struct addon_zip *z);
	const char *error;
} NEXT_BUILD_RULES[] = {
	{ is_previous_running, "previous_running" },
	{ is_update_waiting, "update_pending" },
	{ is_other_build, "addon_other_build" },
};

static const char *check_next_build(const struct addon_run *r, const struct addon_zip *z)
{
	for (size_t i = 0; is_build_bound(z) && i < sizeof NEXT_BUILD_RULES / sizeof *NEXT_BUILD_RULES; i++)
		if (NEXT_BUILD_RULES[i].is_held(r, z))
			return NEXT_BUILD_RULES[i].error;
	return NULL;
}

int run_add_addon(const struct apply_job *job, const struct addon_zip *z, install_progress progress, void *ctx,
		  const char **error)
{
	struct addon_run r;
	progress(ctx, "prepare", 0);
	*error = open_run(&r, job);
	if (!*error && is_dir(r.folder))
		*error = check_next_build(&r, z);
	if (!*error && is_dir(r.folder))
		*error = add_to_folder(&r, z, progress, ctx);
	if (!*error && !is_dir(r.folder))
		*error = "not_installed";
	if (!*error) {
		progress(ctx, "finish", 99);
		sync();
		checkpoint_fs(r.folder);
		progress(ctx, "finish", 100);
	}
	close_run(&r);
	return *error ? -1 : 0;
}

/* ---- removing and listing ------------------------------------------------------------- */

/* The add-ons added over name (their "requires"): they go with it, as gemini goes with google-apps. */
static int remove_dependents(const struct addon_run *r, const struct addon_file *files, int count, const char *name)
{
	int failed = 0;
	for (int i = 0; i < count; i++)
		failed |= !files[i].info.is_bundled && !strcmp(files[i].info.requires, name) &&
			  remove_addon_files(r->dir, files[i].file);
	return failed;
}

int run_remove_addon(const struct apply_job *job, const char *name, const char **error)
{
	static struct addon_file files[MAX_ADDONS];
	struct addon_run r;
	*error = open_run(&r, job);
	int count = *error ? 0 : read_files(&r, files);
	const struct addon_file *found = *error ? NULL : find_file(files, count, name);
	if (!*error && (!found || found->info.is_bundled))
		*error = "bad_request";
	if (!*error) {
		int failed = remove_addon_files(r.dir, found->file);
		failed |= remove_dependents(&r, files, count, name);
		if (failed)
			*error = "io";
		rmdir(r.dir); /* only when empty */
		sync();
		checkpoint_fs(r.folder);
	}
	close_run(&r);
	return *error ? -1 : 0;
}

int list_addons(const struct apply_job *job, addon_listener each, void *ctx)
{
	static struct addon_file files[MAX_ADDONS];
	struct addon_run r;
	const char *error = open_run(&r, job);
	int count = error ? 0 : read_files(&r, files);
	for (int i = 0; i < count; i++)
		each(ctx, &files[i].info);
	close_run(&r);
	return error ? -1 : 0;
}
