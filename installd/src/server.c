#include "server.h"

#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/random.h>
#include <time.h>
#include <unistd.h>

#include "addon.h"
#include "apply.h"
#include "biosboot.h"
#include "bootfiles.h"
#include "carry.h"
#include "disks.h"
#include "efiboot.h"
#include "install.h"
#include "layout.h"
#include "menuadmin.h"
#include "menus.h"
#include "mok.h"
#include "package.h"
#include "pkgsig.h"
#include "plan.h"
#include "proto.h"
#include "util.h"

struct request {
	struct server *s;
	const struct msg *m;
	reply_fn reply;
	void *ctx;
	int fd;          /* the package a request carries, or -1 */
	int addon_fd;    /* APPLY_PACKAGE of an update: the add-on zip that comes with it, or -1 */
	struct line *ok; /* the closing OK line, which some requests give fields */
};

void server_init(struct server *s, const struct sys_env *env, const struct sys_ops *ops)
{
	*s = (struct server){ .env = env, .ops = ops };
}

/* ---- replies -------------------------------------------------------------------------- */

static void send_line(const struct request *q, struct line *l) { q->reply(q->ctx, line_end(l)); }

static void send_error(const struct request *q, const char *code)
{
	struct line l;
	line_begin(&l, "ERR");
	line_add(&l, "code", code);
	send_line(q, &l);
}

/* ---- shared state --------------------------------------------------------------------- */

/* A drive that is slow to show up (a USB enclosure still spinning up) fails the first look: a failure is not
 * kept, the next request looks again, a few times. */
#define SOURCE_TRIES 8

static int ensure_source(struct server *s)
{
	if (s->src_state > 0)
		return 0;
	if (s->src_tries >= SOURCE_TRIES)
		return -1;
	s->src_found = s->src_found || !find_live_source(s->env, s->ops, &s->src);
	s->src_state = s->src_found && !mount_live_source(s->env, s->ops, &s->src) ? 1 : -1;
	s->src_tries += s->src_state < 0;
	return s->src_state > 0 ? 0 : -1;
}

static int ensure_running(struct server *s)
{
	if (!s->running_state)
		s->running_state = find_running_install(s->env, s->ops, &s->running) ? -1 : 1;
	return s->running_state > 0 ? 0 : -1;
}

/* A drive that leaves with the live system (a USB stick) is out whole, its EFI partition too (#435). On the computer's
 * own disk (an ISO file booted by Ventoy from a Windows partition, #755) only the partition holding the live system
 * is: the disk stays, and its other partitions are what the person installs to. */
static const char *find_source_mark(const struct server *s)
{
	return !s->src.part[0] || is_removable_disk(s->env, s->src.disk) ? s->src.disk : s->src.part;
}

static void refresh_partitions(struct server *s)
{
	s->count = find_partitions(s->env, s->ops, s->parts, MAX_PARTITIONS);
	ensure_source(s);
	/* Found is enough: the live drive is never a target, even when it could not be mounted. The medium we booted from
	 * wins over any other disk with a live folder: an old copy of it on the internal disk greyed out every partition
	 * there (an HP Pavilion with the ISO's files left on its Linux partition). */
	apply_iso_marks(s->parts, s->count, s->src.iso_id);
	if (s->src_found || s->src_state > 0) {
		apply_source_mark(s->parts, s->count, find_source_mark(s));
		return;
	}
	apply_live_markers(s->parts, s->count);
}

static const struct partition *find_requested(const struct request *q)
{
	const char *name = find_field(q->m, "part");
	if (!q->s->count)
		refresh_partitions(q->s);
	return name ? find_partition(q->s->parts, q->s->count, name) : NULL;
}

static int has_boot_room(const struct server *s, const struct partition *target)
{
	struct part_table t;
	uint64_t start = 0, sectors = (s->src.sizes.core + 511) / 512;
	return !read_part_table(s->env, target->disk, &t) &&
	       !find_core_place(&t, read_block_size(s->env, target->disk), sectors, &start);
}

static struct machine read_machine(const struct server *s, const struct partition *target)
{
	return (struct machine){ .is_uefi = is_dir(s->env->efivars),
				 .has_esp = find_esp(s->parts, s->count, target) != NULL,
				 .has_boot_room = has_boot_room(s, target) };
}

/* ---- looking into an install folder --------------------------------------------------- */

static int inspect_target(struct server *s, const struct partition *p, const char *folder, struct install_state *out)
{
	char dev[512], dir[512], path[1024];
	*out = (struct install_state){ 0 };
	snprintf(dev, sizeof dev, "%s/%s", s->env->dev_dir, p->name);
	snprintf(dir, sizeof dir, "%s/target", s->env->work);
	make_dirs(dir, 0700);
	if (s->ops->mount(s->env, dev, dir, find_mount_type(p->fs), 1))
		return -1;
	snprintf(path, sizeof path, "%s/%s", dir, folder);
	read_install_state(path, out);
	s->ops->umount(s->env, dir);
	return 0;
}

static const char *find_target(const struct request *q, const struct partition **p, const char **folder)
{
	*p = find_requested(q);
	*folder = find_field(q->m, "folder");
	if (!*p)
		return "unknown_partition";
	return *folder && is_valid_folder(*folder) ? NULL : "bad_folder";
}

static int is_running_install(struct server *s, const char *part, const char *folder)
{
	return !ensure_running(s) && !strcmp(s->running.part, part) && !strcmp(s->running.folder, folder);
}

/* ---- the builder's key and shim ------------------------------------------------------ */

#define KEY_FILE "ENROLL_THIS_KEY_IN_MOKMANAGER.der"
#define MAX_KEY_BYTES (64 * 1024)

struct mok_state {
	int enrolled, queued;
};

static int load_source_key(struct server *s, unsigned char **der, size_t *len)
{
	char path[PATH_MAX + 64];
	if (ensure_source(s))
		return -1;
	snprintf(path, sizeof path, "%s/" KEY_FILE, s->src.dir);
	return load_file(path, MAX_KEY_BYTES, der, len);
}

static int open_efivars(const struct server *s)
{
	return is_dir(s->env->efivars) && !s->ops->mount_efivars(s->env) ? 0 : -1;
}

/* Unknown (no source, no UEFI) reads as not enrolled. */
static struct mok_state read_mok_state(struct server *s)
{
	struct mok_state st = { 0, 0 };
	unsigned char *der = NULL;
	size_t len = 0;
	if (open_efivars(s) || load_source_key(s, &der, &len))
		return st;
	st.enrolled = is_mok_enrolled(s->env->efivars, der, len);
	st.queued = is_mok_queued(s->env->efivars, der, len);
	free(der);
	return st;
}

static void add_mok_fields(struct server *s, struct line *l)
{
	struct mok_state st = read_mok_state(s);
	line_add_u64(l, "mok_enrolled", (unsigned long long)st.enrolled);
	line_add_u64(l, "mok_queued", (unsigned long long)st.queued);
}

/* ---- INFO ----------------------------------------------------------------------------- */

static int read_secure_boot(const struct server *s)
{
	return !open_efivars(s) && is_secure_boot_on(s->env->efivars);
}

static const char *find_running_form(struct server *s)
{
	struct install_state st;
	const struct partition *p;
	if (!s->count)
		refresh_partitions(s);
	p = find_partition(s->parts, s->count, s->running.part);
	if (!p || inspect_target(s, p, s->running.folder, &st))
		return "";
	return st.is_image ? "image" : "folder";
}

static void add_running_fields(struct server *s, struct line *l)
{
	int installed = !ensure_running(s);
	line_add_u64(l, "installed", (unsigned long long)installed);
	line_add(l, "install_part", installed ? s->running.part : "");
	line_add(l, "install_folder", installed ? s->running.folder : "");
	line_add(l, "install_system", installed ? find_running_form(s) : "");
	line_add(l, "install_version", installed ? s->running.build.version : "");
	line_add_u64(l, "install_build_utc", installed ? s->running.build.utc : 0);
}

/* ---- add-ons on the live USB drive ---------------------------------------------------- */

/* The add-on called name in lineage-pc-addons/ of the partition holding the live system, made for the system an
 * install copies: its open descriptor with z filled, or -1. The drive's mount is detached right away (the descriptor
 * keeps the file). */
static int open_stick_addon(struct server *s, const char *name, struct addon_zip *z)
{
	char dir[PATH_MAX / 2], folder[PATH_MAX];
	struct build_info build;
	if (ensure_source(s) || read_source_build(s->env, s->ops, &s->src, &build) ||
	    mount_live_stick(s->env, s->ops, &s->src, dir, sizeof dir))
		return -1;
	snprintf(folder, sizeof folder, "%s/" LIVE_ADDONS_DIR, dir);
	int fd = find_addon_in_dir(folder, name, build.build, z);
	s->ops->umount(s->env, dir);
	return fd;
}

/* The size of its image (what an install with it needs more), 0 when the drive has none. */
static unsigned long long measure_stick_addon(struct server *s, const char *name)
{
	struct addon_zip z;
	int fd = open_stick_addon(s, name, &z);
	if (fd < 0)
		return 0;
	close(fd);
	return z.image_size;
}

static const char *handle_info(const struct request *q)
{
	struct server *s = q->s;
	struct line l;
	int live = !ensure_source(s);
	line_begin(&l, "INFO");
	line_add_u64(&l, "version", PROTOCOL_VERSION);
	line_add_u64(&l, "uefi", (unsigned long long)is_dir(s->env->efivars));
	line_add_u64(&l, "secure_boot", (unsigned long long)read_secure_boot(s));
	add_mok_fields(s, &l);
	line_add_u64(&l, "live", (unsigned long long)live);
	line_add(&l, "source", live ? s->src.name : "");
	line_add(&l, "folder", live ? s->src.folder : "");
	line_add_u64(&l, "kernel", live ? s->src.sizes.kernel : 0);
	line_add_u64(&l, "initrd", live ? s->src.sizes.initrd : 0);
	line_add_u64(&l, "system", live ? s->src.sizes.system : 0);
	line_add_u64(&l, "stick_google_apps", live ? measure_stick_addon(s, GOOGLE_APPS_ADDON) : 0);
	add_running_fields(s, &l);
	send_line(q, &l);
	return NULL;
}

/* ---- LIST ----------------------------------------------------------------------------- */

static const char *find_reason(const struct partition *p)
{
	if (p->is_source)
		return "source_partition";
	const char *reason = find_fs_rule(p->fs)->reason;
	return reason ? reason : p->cannot_mount ? find_mount_error(p->fs) : NULL;
}

static void send_partition(const struct request *q, const struct partition *p)
{
	const struct fs_rule *rule = find_fs_rule(p->fs);
	const char *reason = find_reason(p);
	struct line l;
	line_begin(&l, "PART");
	line_add(&l, "name", p->name);
	line_add(&l, "disk", p->disk);
	line_add(&l, "fs", p->fs);
	line_add(&l, "label", p->label);
	line_add_u64(&l, "size", p->size);
	line_add_u64(&l, "free", p->free);
	line_add_u64(&l, "esp", (unsigned long long)p->is_esp);
	line_add_u64(&l, "source", (unsigned long long)p->is_source);
	line_add_u64(&l, "usable", !reason);
	line_add(&l, "reason", reason ? reason : "");
	line_add_u64(&l, "folders", (unsigned long long)rule->allows_folders);
	line_add_u64(&l, "max_file", rule->max_file);
	send_line(q, &l);
}

static const char *handle_list(const struct request *q)
{
	refresh_partitions(q->s);
	for (int i = 0; i < q->s->count; i++)
		send_partition(q, &q->s->parts[i]);
	return NULL;
}

/* ---- INSPECT -------------------------------------------------------------------------- */

static const char *handle_inspect(const struct request *q)
{
	const struct partition *p;
	const char *folder;
	struct install_state st;
	const char *error = find_target(q, &p, &folder);
	if (error)
		return error;
	if (find_fs_rule(p->fs)->reason || inspect_target(q->s, p, folder, &st))
		return find_mount_error(p->fs);
	struct line l;
	line_begin(&l, "STATE");
	line_add_u64(&l, "system", (unsigned long long)st.has_system);
	line_add_u64(&l, "data", (unsigned long long)st.has_data);
	line_add_u64(&l, "old", st.old_system_bytes);
	send_line(q, &l);
	return NULL;
}

/* ---- CHECK and INSTALL ---------------------------------------------------------------- */

struct checked {
	const struct partition *target;
	struct plan_request req;
	struct install_state state;
	struct machine machine;
	struct plan_result plan;
};

static void read_request(const struct msg *m, struct plan_request *r)
{
	*r = (struct plan_request){ .system_form = find_field(m, "system"), .data_form = find_field(m, "data") };
	snprintf(r->part, sizeof r->part, "%s", find_field(m, "part") ? find_field(m, "part") : "");
	snprintf(r->folder, sizeof r->folder, "%s", find_field(m, "folder") ? find_field(m, "folder") : "");
	find_u64(m, "data_size", &r->data_size);
	r->encrypt = find_field(m, "encrypt") && !strcmp(find_field(m, "encrypt"), "1");
	read_carry(m, r);
}

/* addon_size: the add-on laid in with the install, which the partition must hold too. */
static const char *check_request(const struct request *q, struct checked *c, unsigned long long addon_size)
{
	*c = (struct checked){ 0 };
	read_request(q->m, &c->req);
	c->req.addon_size = addon_size;
	if (ensure_source(q->s))
		return "source_missing";
	c->target = find_requested(q);
	if (!c->target)
		return "unknown_partition";
	int can_look = is_valid_folder(c->req.folder) && !find_fs_rule(c->target->fs)->reason && !c->target->is_source;
	if (can_look && inspect_target(q->s, c->target, c->req.folder, &c->state))
		return find_mount_error(c->target->fs);
	c->machine = read_machine(q->s, c->target);
	return validate_plan(&c->req, c->target, &q->s->src.sizes, &c->state, &c->machine, &c->plan) ? c->plan.error
												    : NULL;
}

/* CHECK addon_size=: the size the app expects for the add-on it will send with INSTALL (the list's, or INFO's
 * stick_google_apps). */
static const char *handle_check(const struct request *q)
{
	struct checked c;
	unsigned long long addon_size = 0;
	find_u64(q->m, "addon_size", &addon_size);
	const char *error = check_request(q, &c, addon_size);
	if (error)
		return error;
	const struct partition *esp = find_esp(q->s->parts, q->s->count, c.target);
	struct line l;
	line_begin(&l, "PLAN");
	line_add(&l, "mode", c.plan.mode);
	line_add_u64(&l, "need", c.plan.need);
	line_add_u64(&l, "free", c.target->free);
	line_add(&l, "boot", c.machine.is_uefi ? "uefi" : "bios");
	line_add(&l, "esp", c.machine.is_uefi && esp ? esp->name : "");
	send_line(q, &l);
	return NULL;
}

static void on_progress(void *ctx, const char *step, int percent)
{
	const struct request *q = ctx;
	struct line l;
	line_begin(&l, "PROGRESS");
	line_add(&l, "step", step);
	line_add_u64(&l, "percent", (unsigned long long)percent);
	send_line(q, &l);
}

/* An update keeps the install's id, so its menu entry is replaced rather than doubled. */
static void build_install_id(const struct install_state *st, char *out, size_t cap)
{
	unsigned char bytes[8];
	if (*st->id) {
		snprintf(out, cap, "%s", st->id);
		return;
	}
	if (getrandom(bytes, sizeof bytes, 0) != sizeof bytes) {
		unsigned long long t = (unsigned long long)time(NULL) ^ (unsigned long long)getpid() << 32;
		memcpy(bytes, &t, sizeof bytes);
	}
	for (size_t i = 0; i < sizeof bytes && 2 * i + 2 < cap; i++)
		snprintf(out + 2 * i, cap - 2 * i, "%02x", bytes[i]);
}

static struct install_job build_job(const struct request *q, const struct partition *target,
				    const struct plan_request *req)
{
	struct server *s = q->s;
	int is_uefi = is_dir(s->env->efivars);
	const struct partition *running = !ensure_running(s) ? find_partition(s->parts, s->count, s->running.part) : NULL;
	return (struct install_job){ .env = s->env, .ops = s->ops, .src = &s->src, .target = target,
				     .esp = is_uefi && target ? find_esp(s->parts, s->count, target) : NULL,
				     .parts = s->parts, .count = s->count, .running_part = running, .is_uefi = is_uefi,
				     .req = *req };
}

static const char *check_addon_edition(const struct request *q, const struct addon_zip *zip);

/* The add-on sent with the line (the app downloaded it), else the one on the live USB drive. Either must be the one
 * asked for and made for the system the install copies. */
static const char *open_install_addon(const struct request *q, const char *name, struct addon_zip *z, int *owned)
{
	struct build_info build;
	*owned = q->fd < 0 ? open_stick_addon(q->s, name, z) : -1;
	if (q->fd < 0)
		return *owned < 0 ? "addon_not_found" : check_addon_edition(q, z);
	if (open_addon_zip(z, q->fd))
		return "bad_package";
	if (strcmp(z->name, name))
		return "bad_request";
	if (read_source_build(q->s->env, q->s->ops, &q->s->src, &build) || !is_addon_for_build(z, build.build))
		return "wrong_base";
	return check_addon_edition(q, z);
}

static const char *run_install_with(const struct request *q, const struct addon_zip *addon)
{
	struct checked c;
	char addon_result[ADDON_RESULT_MAX] = "";
	const char *error = check_request(q, &c, addon ? addon->image_size : 0);
	if (error)
		return error;
	struct install_job job = build_job(q, c.target, &c.req);
	build_install_id(&c.state, job.id, sizeof job.id);
	job.addon = addon;
	job.addon_result = addon_result;
	run_install(&job, on_progress, (void *)q, &error);
	q->s->count = 0; /* free space changed */
	if (!error && addon)
		line_add(q->ok, "addon", addon_result);
	return error;
}

/* INSTALL addon=<name>: the add-on goes into the new install's addons/ (the Google apps choice); the OK line then says
 * how that went: addon=added, or the error, as the install itself goes on without it. */
static const char *handle_install(const struct request *q)
{
	const char *name = find_field(q->m, "addon");
	int has_addon = name && *name;
	struct addon_zip zip;
	int owned = -1;
	const char *error = has_addon && ensure_source(q->s) ? "source_missing" : NULL;
	error = error || !has_addon ? error : open_install_addon(q, name, &zip, &owned);
	error = error ? error : run_install_with(q, has_addon ? &zip : NULL);
	if (owned >= 0)
		close(owned);
	return error;
}

/* ---- UNINSTALL ------------------------------------------------------------------------ */

static const char *handle_uninstall(const struct request *q)
{
	const struct partition *p;
	const char *folder;
	const char *error = find_target(q, &p, &folder);
	if (error)
		return error;
	if (is_running_install(q->s, p->name, folder))
		return "running_system";
	struct plan_request req = { .data_form = "keep", .system_form = "image" };
	snprintf(req.folder, sizeof req.folder, "%s", folder);
	snprintf(req.part, sizeof req.part, "%s", p->name);
	struct install_job job = build_job(q, p, &req);
	run_uninstall(&job, on_progress, (void *)q, &error);
	q->s->count = 0;
	return error;
}

/* ---- FIND_UPDATE: a live USB drive plugged into an installed system ------------------ */

static const char *handle_find_update(const struct request *q)
{
	struct server *s = q->s;
	struct build_info build;
	if (ensure_running(s))
		return "not_installed";
	s->count = find_partitions(s->env, s->ops, s->parts, MAX_PARTITIONS);
	if (find_usb_source(s->env, s->ops, s->parts, s->count, s->running.part, &s->src))
		return "no_update_source";
	s->src_state = 1;
	s->src_found = 1;
	apply_source_mark(s->parts, s->count, s->src.disk);
	if (read_source_build(s->env, s->ops, &s->src, &build))
		return "source_missing";
	struct line l;
	line_begin(&l, "UPDATE");
	line_add(&l, "source", s->src.name);
	line_add(&l, "version", build.version);
	line_add_u64(&l, "build_utc", build.utc);
	line_add(&l, "current_version", s->running.build.version);
	line_add_u64(&l, "current_utc", s->running.build.utc);
	line_add_u64(&l, "newer", build.utc > s->running.build.utc);
	add_mok_fields(s, &l);
	send_line(q, &l);
	return NULL;
}

/* ---- ENROLL_KEY: MokManager asks to enroll the source's key on the next start --------- */

static const char *queue_key(struct server *s, const unsigned char *der, size_t len, char *password)
{
	uint64_t random = 0;
	if (open_efivars(s) || s->ops->fill_random(s->env, &random, sizeof random))
		return "efi_failed";
	build_mok_password(random, password);
	return queue_mok_enrollment(s->env->efivars, der, len, password) ? "efi_failed" : NULL;
}

static const char *handle_enroll_key(const struct request *q)
{
	unsigned char *der = NULL;
	size_t len = 0;
	char password[MOK_PASSWORD_LEN + 1];
	if (load_source_key(q->s, &der, &len))
		return "source_missing";
	const char *error = queue_key(q->s, der, len, password);
	free(der);
	if (error)
		return error;
	struct line l;
	line_begin(&l, "MOK");
	line_add(&l, "password", password);
	send_line(q, &l);
	return NULL;
}

/* ---- updates and patches for the running install (docs/UPDATES.md in the device tree) --- */

#define CERT_PATH "EFI/LineageOS/" KEY_FILE

static const char *open_running(const struct request *q, struct apply_job *job)
{
	struct server *s = q->s;
	if (ensure_running(s))
		return "not_installed";
	if (!s->count)
		refresh_partitions(s);
	const struct partition *target = find_partition(s->parts, s->count, s->running.part);
	if (!target)
		return "not_installed";
	*job = (struct apply_job){ .env = s->env, .ops = s->ops, .target = target, .parts = s->parts,
				   .count = s->count, .folder = s->running.folder, .id = s->running.id, .locale = "",
				   .current_build = s->running.build.build, .is_previous = s->running.is_previous };
	return NULL;
}

/* name, on partition p mounted at work/<mount_name> (read-only, or read-write for the running install's
 * partition: the kernel refuses a second mount of it in another mode). */
static int load_from_partition(struct server *s, const struct partition *p, const char *mount_name, int read_only,
			       const char *name, unsigned char **der, size_t *len)
{
	char dev[PATH_MAX], dir[PATH_MAX / 2], path[PATH_MAX];
	snprintf(dev, sizeof dev, "%s/%s", s->env->dev_dir, p->name);
	snprintf(dir, sizeof dir, "%s/%s", s->env->work, mount_name);
	make_dirs(dir, 0700);
	if (s->ops->mount(s->env, dev, dir, find_mount_type(p->fs), read_only))
		return -1;
	snprintf(path, sizeof path, "%s/%s", dir, name);
	int failed = load_file(path, MAX_KEY_BYTES, der, len);
	s->ops->umount(s->env, dir);
	return failed;
}

/* The builder's certificate that the installer put on the ESP next to GRUB (efifiles.c), else the copy in
 * the install folder (installs from 20261201 on keep one there, BIOS ones included). */
static int load_certificate(struct server *s, const struct partition *target, unsigned char **der, size_t *len)
{
	const struct partition *esp = find_esp(s->parts, s->count, target);
	char folder_key[PATH_MAX];
	if (esp && !load_from_partition(s, esp, "esp", 1, CERT_PATH, der, len))
		return 0;
	snprintf(folder_key, sizeof folder_key, "%s/" UPDATE_KEY, s->running.folder);
	return load_from_partition(s, target, "key", 0, folder_key, der, len);
}

/* The builder's certificate always; the developer mode's key too while the mode is on. */
static const char *open_request_package(const struct request *q, struct apply_job *job, struct package *pkg)
{
	struct trusted_keys keys = { 0 };
	unsigned char *der = NULL, *developer = NULL;
	size_t len = 0, developer_len = 0;
	const char *error = q->fd < 0 ? "bad_request" : open_running(q, job);
	if (error)
		return error;
	if (load_certificate(q->s, job->target, &der, &len))
		return "no_certificate";
	keys = (struct trusted_keys){ der, len, NULL, 0 };
	if (!read_developer_key(job, &developer, &developer_len))
		keys = (struct trusted_keys){ der, len, developer, developer_len };
	error = open_package_trusting(pkg, q->fd, &keys);
	free(der);
	free(developer);
	return error;
}

static const char *check_members(struct package *pkg)
{
	const struct manifest_file *file;
	const char *error = NULL;
	while (!error && pkg->next < pkg->manifest.count)
		error = read_package_member(pkg, &file, NULL, NULL);
	return error ? error : finish_package(pkg);
}

static void add_package_fields(struct line *l, const struct manifest *m, const struct apply_job *job)
{
	static const char *const ROLES[] = { "kernel", "initrd", "system", "overlay", "bootloader" };
	line_add(l, "type", m->type);
	line_add(l, "version", m->version);
	line_add(l, "name", m->name);
	line_add(l, "description", m->description);
	line_add(l, "flavor", m->flavor);
	line_add(l, "build", m->build);
	line_add(l, "current_build", job->current_build);
	line_add(l, "current_flavor", job->current_flavor);
	for (size_t i = 0; i < sizeof ROLES / sizeof *ROLES; i++)
		line_add_u64(l, ROLES[i], find_manifest_file(m, ROLES[i]) != NULL);
	line_add_u64(l, "size", measure_package(m));
}

/* PACKAGE_INFO: accepted with the developer mode's key, not the builder's. */
static void add_signer_field(struct line *l, const struct package *pkg)
{
	line_add_u64(l, "developer", (unsigned long long)pkg->is_developer_signed);
}

/* An add-on zip (addon.h) shares PACKAGE_INFO and APPLY_PACKAGE: it is told by its content. It is not signed. */
static const char *handle_addon_info(const struct request *q)
{
	struct apply_job job;
	struct addon_zip zip;
	const char *error = open_running(q, &job);
	error = error ? error : open_addon_zip(&zip, q->fd);
	if (error)
		return error;
	line_add(q->ok, "type", "addon");
	line_add(q->ok, "name", zip.name);
	line_add(q->ok, "description", zip.title);
	line_add_u64(q->ok, "size", zip.image_size);
	return NULL;
}

/* The Google apps add-on is for the microG edition: over a system that already has Google's apps it would hide the
 * newer ones of the system with its own. */
static const char *check_addon_edition(const struct request *q, const struct addon_zip *zip)
{
	return !strcmp(zip->name, GOOGLE_APPS_ADDON) && !strcmp(find_running_flavor(q->s->env), "gapps") ? "wrong_flavor" : NULL;
}

/* An add-on made for another build than the running system's (is_addon_allowed_on): the first start setup of a
 * 20261228-1403 install downloaded the google-apps add-on of 20261230-1648, and zygote then died at every start (#687).
 * The person updates the system first; its update brings the add-on of its own build. */
static const char *check_addon_build(const struct apply_job *job, const struct addon_zip *zip)
{
	return is_addon_allowed_on(zip, job->current_build) ? NULL : "addon_other_build";
}

static const char *handle_apply_addon(const struct request *q)
{
	struct apply_job job;
	struct addon_zip zip;
	const char *error = open_running(q, &job);
	error = error ? error : open_addon_zip(&zip, q->fd);
	error = error ? error : check_addon_edition(q, &zip);
	error = error ? error : check_addon_build(&job, &zip);
	if (!error)
		run_add_addon(&job, &zip, on_progress, (void *)q, &error);
	q->s->count = 0; /* free space changed */
	if (!error)
		line_add_u64(q->ok, "reboot", 1);
	return error;
}

/* Reads the whole package to check every hash; writes nothing. */
static const char *handle_package_info(const struct request *q)
{
	struct apply_job job;
	struct package pkg = { 0 };
	if (is_addon_zip(q->fd))
		return handle_addon_info(q);
	const char *error = open_request_package(q, &job, &pkg);
	error = error ? error : check_members(&pkg);
	if (!error) {
		job.current_flavor = find_running_flavor(q->s->env);
		add_package_fields(q->ok, &pkg.manifest, &job);
		add_signer_field(q->ok, &pkg);
	}
	close_package(&pkg);
	return error;
}

/* A BCP 47 tag; Android's regional preferences make it long ("es-MX-u-fw-sun-ms-metric-mu-celsius"). */
static int is_valid_locale(const char *locale)
{
	size_t n = strspn(locale, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_");
	return !locale[n] && n < 128;
}

/* Before the ERR line: which partition is short, by how much, and what deleting the previous system gives. */
static void send_room(const struct request *q, const char *error, const struct room_report *room)
{
	struct line l;
	if (!error || strcmp(error, "no_room") || !room->need)
		return;
	line_begin(&l, "ROOM");
	line_add(&l, "disk", room->disk);
	line_add_u64(&l, "free", room->free);
	line_add_u64(&l, "need", room->need);
	line_add_u64(&l, "old", room->old_system_bytes);
	send_line(q, &l);
}

static const char *handle_apply_package(const struct request *q)
{
	struct apply_job job;
	struct package pkg = { 0 };
	char loaders[16] = "";
	if (is_addon_zip(q->fd))
		return handle_apply_addon(q);
	const char *locale = find_field(q->m, "locale") ? find_field(q->m, "locale") : "";
	struct addon_zip zip;
	const char *error = is_valid_locale(locale) ? open_request_package(q, &job, &pkg) : "bad_request";
	/* A second descriptor: the google-apps add-on that goes in with this update (apply.h, job.addon). */
	error = error || q->addon_fd < 0 ? error : open_addon_zip(&zip, q->addon_fd);
	job.addon = !error && q->addon_fd >= 0 ? &zip : NULL;
	if (!error) {
		struct room_report room = { 0 };
		job.locale = locale;
		job.current_flavor = find_running_flavor(q->s->env);
		job.room = &room;
		job.loaders = loaders;
		run_apply(&job, &pkg, on_progress, (void *)q, &error);
		q->s->count = 0; /* free space changed */
		send_room(q, error, &room);
	}
	close_package(&pkg);
	if (!error)
		line_add_u64(q->ok, "reboot", 1);
	if (!error && *loaders)
		line_add(q->ok, "loaders", loaders);
	return error;
}

static const char *handle_reinstall_loaders(const struct request *q)
{
	struct apply_job job;
	char loaders[16] = "";
	const char *error = open_running(q, &job);
	job.loaders = loaders;
	if (!error)
		run_reinstall_loaders(&job, &error);
	if (!error)
		line_add(q->ok, "loaders", *loaders ? loaders : "failed");
	return error;
}

static const char *handle_loaders(const struct request *q)
{
	struct apply_job job;
	int is_kept = 0;
	const char *error = open_running(q, &job);
	if (!error && has_kept_loaders(&job, &is_kept))
		error = "mount_failed";
	if (!error)
		line_add_u64(q->ok, "loaders_kept", (unsigned long long)is_kept);
	return error;
}

static const char *handle_drop_previous(const struct request *q)
{
	struct apply_job job;
	unsigned long long freed = 0;
	const char *error = open_running(q, &job);
	if (!error)
		run_drop_previous(&job, &freed, &error);
	q->s->count = 0; /* free space changed */
	if (!error)
		line_add_u64(q->ok, "freed", freed);
	return error;
}

/* What "Remove previous systems" would free; nothing while the previous system runs. */
static const char *handle_previous(const struct request *q)
{
	struct apply_job job;
	unsigned long long bytes = 0;
	const char *error = open_running(q, &job);
	if (!error && measure_previous(&job, &bytes))
		error = "mount_failed";
	if (!error) {
		line_add_u64(q->ok, "bytes", bytes);
		line_add_u64(q->ok, "running_previous", (unsigned long long)job.is_previous);
	}
	return error;
}

static void send_patch(void *ctx, const struct manifest *patch)
{
	const struct request *q = ctx;
	struct line l;
	line_begin(&l, "PATCH");
	line_add(&l, "name", patch->name);
	line_add(&l, "version", patch->version);
	line_add(&l, "description", patch->description);
	line_add_u64(&l, "kernel", find_manifest_file(patch, "kernel") != NULL);
	line_add_u64(&l, "initrd", find_manifest_file(patch, "initrd") != NULL);
	line_add_u64(&l, "developer", (unsigned long long)patch->is_developer_signed);
	send_line(q, &l);
}

static const char *handle_patches(const struct request *q)
{
	struct apply_job job;
	const char *error = open_running(q, &job);
	if (error)
		return error;
	return list_patches(&job, send_patch, (void *)q) ? "mount_failed" : NULL;
}

static const char *handle_remove_patch(const struct request *q)
{
	struct apply_job job;
	const char *name = find_field(q->m, "name");
	const char *error = name && is_valid_patch_name(name) ? open_running(q, &job) : "bad_request";
	if (!error)
		run_remove_patch(&job, name, &error);
	if (!error)
		line_add_u64(q->ok, "reboot", 1);
	return error;
}

/* ---- the developer mode (docs/UPDATES.md, "Developer mode") --------------------------- */

#define DEVELOPER_KEY_MAX_BYTES (16 * 1024)

/* The whole small file behind fd (the public key the person picked); -1 when empty, unreadable or larger. */
static int read_fd_file(int fd, size_t max, unsigned char **data, size_t *len)
{
	unsigned char *buf = malloc(max + 1);
	size_t got = 0;
	for (ssize_t n = 1; buf && n > 0 && got <= max; got += n > 0 ? (size_t)n : 0)
		n = read(fd, buf + got, max + 1 - got);
	if (!buf || !got || got > max) {
		free(buf);
		return -1;
	}
	*data = buf;
	*len = got;
	return 0;
}

/* OK enabled=0/1 fingerprint=: whether patches signed with the person's own key are accepted, and that key. */
static const char *handle_developer_mode(const struct request *q)
{
	struct apply_job job;
	unsigned char *der = NULL;
	size_t len = 0;
	char fingerprint[SHA256_HEX] = "";
	const char *error = open_running(q, &job);
	int state = error ? -1 : read_developer_key(&job, &der, &len);
	if (error || state < 0)
		return error ? error : "mount_failed";
	int is_on = state == 0 && !read_key_fingerprint(der, len, fingerprint);
	free(der);
	line_add_u64(q->ok, "enabled", (unsigned long long)is_on);
	line_add(q->ok, "fingerprint", fingerprint);
	return NULL;
}

/* +fd: the person's public key (DER SubjectPublicKeyInfo or certificate, RSA of 2048 bits or more). Turns the mode
 * on, or replaces the key. OK fingerprint=. */
static const char *handle_set_developer_key(const struct request *q)
{
	struct apply_job job;
	unsigned char *der = NULL;
	size_t len = 0;
	char fingerprint[SHA256_HEX] = "";
	const char *error = q->fd < 0 ? "bad_request" : open_running(q, &job);
	if (!error && (read_fd_file(q->fd, DEVELOPER_KEY_MAX_BYTES, &der, &len) || read_key_fingerprint(der, len, fingerprint)))
		error = "bad_key";
	if (!error)
		run_save_developer_key(&job, der, len, &error);
	free(der);
	if (!error)
		line_add(q->ok, "fingerprint", fingerprint);
	return error;
}

/* Turns the mode off: the patches signed with the key go, then the key. OK reboot=0/1. */
static const char *handle_remove_developer_key(const struct request *q)
{
	struct apply_job job;
	int removed = 0;
	const char *error = open_running(q, &job);
	if (!error)
		run_remove_developer_key(&job, &removed, &error);
	q->s->count = 0; /* free space changed */
	if (!error)
		line_add_u64(q->ok, "reboot", removed > 0);
	return error;
}

static void send_addon(void *ctx, const struct addon_info *addon)
{
	const struct request *q = ctx;
	struct line l;
	line_begin(&l, "ADDON");
	line_add(&l, "name", addon->name);
	line_add(&l, "title", addon->title);
	line_add(&l, "version", addon->version);
	line_add(&l, "requires", addon->requires);
	line_add_u64(&l, "size", addon->size);
	line_add_u64(&l, "bundled", (unsigned long long)addon->is_bundled);
	send_line(q, &l);
}

static const char *handle_addons(const struct request *q)
{
	struct apply_job job;
	const char *error = open_running(q, &job);
	if (error)
		return error;
	return list_addons(&job, send_addon, (void *)q) ? "mount_failed" : NULL;
}

static const char *handle_remove_addon(const struct request *q)
{
	struct apply_job job;
	const char *name = find_field(q->m, "name");
	const char *error = name && is_valid_patch_name(name) ? open_running(q, &job) : "bad_request";
	if (!error)
		run_remove_addon(&job, name, &error);
	if (!error)
		line_add_u64(q->ok, "reboot", 1);
	return error;
}

/* ---- the boot menu screen (menuadmin.h) ----------------------------------------------- */

static struct menu_admin build_admin(struct server *s)
{
	int installed = !ensure_running(s);
	if (!s->count)
		refresh_partitions(s);
	return (struct menu_admin){ s->env, s->ops, s->parts, s->count, installed ? &s->running : NULL,
				    installed ? find_partition(s->parts, s->count, s->running.part) : NULL };
}

/* NULL when it cannot be allocated; the caller frees it. */
static struct boot_menu *read_request_menu(const struct request *q, int *has_menus)
{
	struct menu_admin a = build_admin(q->s);
	struct boot_menu *m = malloc(sizeof *m);
	if (m)
		*has_menus = !read_boot_menu(&a, m);
	return m;
}

static void send_boot_entry(const struct request *q, const struct boot_entry *e)
{
	static const char *const KINDS[] = { "other", "lineage" };
	struct line l;
	line_begin(&l, "ENTRY");
	line_add(&l, "key", e->key);
	line_add(&l, "kind", e->is_copy ? "copy" : KINDS[e->is_install != 0]);
	line_add(&l, "title", e->title);
	line_add(&l, "id", e->id);
	line_add(&l, "part", e->part);
	line_add(&l, "folder", *e->part ? e->folder : "");
	line_add_u64(&l, "found", *e->part != 0);
	line_add_u64(&l, "running", (unsigned long long)e->is_running);
	line_add_u64(&l, "hidden", (unsigned long long)e->is_hidden);
	line_add_u64(&l, "default", (unsigned long long)e->is_default);
	line_add_u64(&l, "in_menu", (unsigned long long)(e->is_in_menu || !e->is_install));
	line_add_u64(&l, "copy", (unsigned long long)e->is_copy);
	line_add(&l, "base", e->base);
	line_add(&l, "name", e->name);
	line_add(&l, "params", e->params);
	line_add(&l, "cmdline", e->cmdline);
	send_line(q, &l);
}

/* Whether GRUB can save the last choice in every menu directory: 0 when one sits on a file system it cannot write. */
static int can_remember_in_menus(const struct boot_menu *m)
{
	for (int i = 0; i < m->scan.place_count; i++) {
		const struct menu_place *p = &m->scan.places[i];
		if (!is_env_fs(p->part->fs) || (p->is_efi && !(p->caps & GRUB_CAP_ENV)))
			return 0;
	}
	return 1;
}

/* Whether every ESP's GRUB has fonts to choose the text size from (a GRUB from before #203 has none). */
static int can_size_text_in_menus(const struct boot_menu *m)
{
	int has_efi = 0;
	for (int i = 0; i < m->scan.place_count; i++) {
		const struct menu_place *p = &m->scan.places[i];
		has_efi |= p->is_efi;
		if (p->is_efi && !(p->caps & ~(GRUB_CAP_ENV | GRUB_CAP_THEME | GRUB_CAP_SLEEP)))
			return 0;
	}
	return has_efi;
}

/* Some EFI menu has a GRUB with the theme built in. */
static int can_theme_menus(const struct boot_menu *m)
{
	for (int i = 0; i < m->scan.place_count; i++)
		if (m->scan.places[i].is_efi && (m->scan.places[i].caps & GRUB_CAP_THEME))
			return 1;
	return 0;
}

static const char *handle_boot_menu(const struct request *q)
{
	int has_menus = 0;
	struct boot_menu *m = read_request_menu(q, &has_menus);
	if (!m)
		return "io_error";
	struct line l;
	line_begin(&l, "MENU");
	line_add_u64(&l, "menus", (unsigned long long)m->scan.place_count);
	line_add_u64(&l, "timeout", (unsigned long long)m->settings.timeout);
	line_add_u64(&l, "hide_menu", (unsigned long long)(m->settings.is_hidden_menu != 0));
	line_add_u64(&l, "remember", (unsigned long long)(m->settings.is_remembered != 0));
	line_add_u64(&l, "remember_ok", (unsigned long long)can_remember_in_menus(m));
	line_add_u64(&l, "text_size", (unsigned long long)m->settings.text_size);
	line_add_u64(&l, "text_size_ok", (unsigned long long)can_size_text_in_menus(m));
	line_add_u64(&l, "theme", (unsigned long long)(!m->settings.is_theme_off));
	line_add_u64(&l, "theme_ok", (unsigned long long)can_theme_menus(m));
	line_add(&l, "options", m->settings.options);
	send_line(q, &l);
	for (int i = 0; i < m->count; i++)
		send_boot_entry(q, &m->entries[i]);
	free(m);
	return NULL;
}

typedef const char *(*menu_change)(const struct request *q, const struct boot_menu *m, struct menu_settings *s);

/* Reads the menus, lets change edit their settings, then writes them into every menu and rebuilds each. */
static const char *run_menu_change(const struct request *q, menu_change change)
{
	int has_menus = 0;
	struct boot_menu *m = read_request_menu(q, &has_menus);
	struct menu_settings settings;
	const char *error = !m ? "io_error" : !has_menus ? "no_menu" : NULL;
	if (!error) {
		settings = m->settings;
		error = change(q, m, &settings);
	}
	if (!error && apply_menu_settings(q->s->env, q->s->ops, &m->scan, &settings))
		error = "menu_failed";
	free(m);
	return error;
}

/* Only what the menu lists can start by default: an install that lost its entry is not there. */
static int is_choosable(const struct boot_entry *e) { return e && (!e->is_install || e->is_in_menu); }

/* 0 or 1 in field name: -1 when it is not there, -2 when it is something else. */
static int find_flag_field(const struct msg *m, const char *name)
{
	const char *v = find_field(m, name);
	if (!v)
		return -1;
	return strspn(v, "01") == 1 && !v[1] ? *v - '0' : -2;
}

/* 0 is the automatic choice; the others are the sizes the GRUB's fonts come in. */
static int is_text_size(unsigned long long size)
{
	for (int i = 0; i < GRUB_FONT_COUNT; i++)
		if (size == (unsigned long long)GRUB_FONT_SIZES[i])
			return 1;
	return 0;
}

static const char *change_choice(const struct request *q, const struct boot_menu *m, struct menu_settings *s)
{
	const char *key = find_field(q->m, "default");
	unsigned long long timeout = 0;
	int has_timeout = !find_u64(q->m, "timeout", &timeout);
	int hide = find_flag_field(q->m, "hide_menu"), remember = find_flag_field(q->m, "remember");
	unsigned long long size = 0;
	int has_size = !find_u64(q->m, "text_size", &size), theme = find_flag_field(q->m, "theme");
	/* The person's own kernel options: what GRUB would read as syntax, or too long, is refused; empty clears them. */
	const char *options = find_field(q->m, "options");
	if (!key && !has_timeout && hide == -1 && remember == -1 && !has_size && theme == -1 && !options)
		return "bad_request";
	if (options && apply_boot_options(s, options))
		return "bad_request";
	if (has_size && size && !is_text_size(size))
		return "bad_request";
	if ((key && !is_choosable(find_boot_entry(m, key))) || (has_timeout && (!timeout || timeout > MAX_TIMEOUT)) ||
	    hide == -2 || remember == -2 || theme == -2)
		return "bad_request";
	if (key)
		apply_default_entry(s, key);
	s->timeout = has_timeout ? (int)timeout : s->timeout;
	s->is_hidden_menu = hide >= 0 ? hide : s->is_hidden_menu;
	s->is_remembered = remember >= 0 ? remember : s->is_remembered;
	s->text_size = has_size ? (int)size : s->text_size;
	s->is_theme_off = theme >= 0 ? !theme : s->is_theme_off;
	return NULL;
}

static const char *handle_set_boot_menu(const struct request *q) { return run_menu_change(q, change_choice); }

/* The running install stays visible: it is the way back to this screen. */
static const char *change_hidden(const struct request *q, const struct boot_menu *m, struct menu_settings *s)
{
	const char *key = find_field(q->m, "key"), *hidden = find_field(q->m, "hidden");
	const struct boot_entry *e = key ? find_boot_entry(m, key) : NULL;
	if (!e || !hidden || strspn(hidden, "01") != 1 || hidden[1])
		return "bad_request";
	if (e->is_running && *hidden == '1')
		return "running_system";
	apply_hidden_entry(s, key, *hidden == '1');
	return NULL;
}

static const char *handle_hide_boot_entry(const struct request *q) { return run_menu_change(q, change_hidden); }

/* A title or arguments typed by the person reach grub.cfg: only what GRUB reads as plain text gets through. */
static const char *check_entry_texts(const char *name, const char *params)
{
	int is_name_ok = !name || !*name || is_valid_entry_title(name);
	int is_params_ok = !params || is_valid_entry_params(params);
	return is_name_ok && is_params_ok ? NULL : "bad_request";
}

/* Arguments only go to an entry that starts a kernel: an install or a copy. */
static int has_kernel_line(const struct boot_entry *e) { return e->is_install || e->is_copy; }

static const char *change_entry(const struct request *q, const struct boot_menu *m, struct menu_settings *s)
{
	const char *key = find_field(q->m, "key"), *name = find_field(q->m, "name"), *params = find_field(q->m, "params");
	const struct boot_entry *e = key ? find_boot_entry(m, key) : NULL;
	const char *error = check_entry_texts(name, params);
	if (!e || (!name && !params) || error || (params && *params && !has_kernel_line(e)))
		return "bad_request";
	/* A copy's title is its name: it cannot be empty. */
	if (e->is_copy && name && !*name)
		return "bad_request";
	return apply_entry_tweak(s, key, name, params) ? "menu_failed" : NULL;
}

static const char *handle_set_boot_entry(const struct request *q) { return run_menu_change(q, change_entry); }

static const char *change_add_copy(const struct request *q, const struct boot_menu *m, struct menu_settings *s)
{
	const char *base = find_field(q->m, "base"), *name = find_field(q->m, "name"), *params = find_field(q->m, "params");
	const struct boot_entry *e = base ? find_boot_entry(m, base) : NULL;
	char key[MENU_KEY_MAX];
	if (!e || !e->is_install || !e->is_in_menu || !name || !*name || check_entry_texts(name, params))
		return "bad_request";
	if (apply_entry_copy(s, base, name, params ? params : "", key, sizeof key))
		return "menu_failed";
	line_add(q->ok, "key", key);
	return NULL;
}

static const char *handle_add_boot_copy(const struct request *q) { return run_menu_change(q, change_add_copy); }

static const char *change_drop_copy(const struct request *q, const struct boot_menu *m, struct menu_settings *s)
{
	const char *key = find_field(q->m, "key");
	const struct boot_entry *e = key ? find_boot_entry(m, key) : NULL;
	if (!e || !e->is_copy)
		return "bad_request";
	drop_entry_copy(s, key);
	return NULL;
}

static const char *handle_remove_boot_copy(const struct request *q) { return run_menu_change(q, change_drop_copy); }

/* The whole order is kept, so a later install or copy lands after the entries the person placed. */
static const char *change_order(const struct request *q, const struct boot_menu *m, struct menu_settings *s)
{
	const char *key = find_field(q->m, "key"), *keys[MAX_BOOT_ENTRIES];
	unsigned long long to = 0;
	if (!key || !find_boot_entry(m, key) || find_u64(q->m, "to", &to) || to >= MAX_ORDER || m->count > MAX_ORDER)
		return "bad_request";
	for (int i = 0; i < m->count; i++)
		keys[i] = m->entries[i].key;
	apply_entry_move(s, keys, m->count, key, (int)to);
	return NULL;
}

static const char *handle_set_boot_order(const struct request *q) { return run_menu_change(q, change_order); }

/* "Restart to": only an entry the menu shows, and only where GRUB can empty next_entry again after the start. */
static const char *check_next_entry(const struct request *q, const struct boot_menu *m, struct menu_settings *s)
{
	const char *key = find_field(q->m, "key");
	if (!key || !is_choosable(find_boot_entry(m, key)) || is_hidden_entry(s, key))
		return "bad_request";
	return can_remember_in_menus(m) ? NULL : "no_env";
}

/* The rebuild first, so every grub.cfg reads next_entry and every menu has its grubenv; then the key in each. */
static const char *handle_set_next_boot(const struct request *q)
{
	const char *error = run_menu_change(q, check_next_entry);
	if (error)
		return error;
	int has_menus = 0;
	struct boot_menu *m = read_request_menu(q, &has_menus);
	error = !m ? "io_error" : apply_next_entry(q->s->env, q->s->ops, &m->scan, find_field(q->m, "key")) ? "menu_failed" : NULL;
	free(m);
	return error;
}

/* Its folder is gone (or on a disk that cannot be read now): only the menu entry goes. */
static const char *forget_install(const struct request *q, const struct boot_entry *e)
{
	const char *error = NULL;
	struct plan_request req = { .data_form = "keep", .system_form = "image" };
	struct install_job job = build_job(q, NULL, &req);
	run_forget(&job, e->id, &error);
	return error;
}

/* The folder holds this install-<id>.id (read_boot_menu found it there), so it is an install, never the user's. */
static const char *remove_found_install(const struct request *q, const struct boot_entry *e)
{
	const char *error = NULL;
	const struct partition *p = find_partition(q->s->parts, q->s->count, e->part);
	if (!p)
		return "unknown_partition";
	if (!is_valid_folder(e->folder))
		return "bad_folder";
	if (is_running_install(q->s, p->name, e->folder))
		return "running_system";
	struct plan_request req = { .data_form = "keep", .system_form = "image" };
	snprintf(req.folder, sizeof req.folder, "%s", e->folder);
	snprintf(req.part, sizeof req.part, "%s", p->name);
	struct install_job job = build_job(q, p, &req);
	run_uninstall(&job, on_progress, (void *)q, &error);
	return error;
}

static const char *handle_remove_install(const struct request *q)
{
	static const char *(*const REMOVERS[])(const struct request *, const struct boot_entry *) = {
		forget_install, remove_found_install
	};
	const char *id = find_field(q->m, "id");
	char key[MENU_KEY_MAX + 64];
	int has_menus = 0;
	build_install_key(key, sizeof key, id ? id : "");
	if (!id || !*id || !is_valid_menu_key(key))
		return "bad_request";
	struct boot_menu *m = read_request_menu(q, &has_menus);
	const struct boot_entry *e = m ? find_boot_entry(m, key) : NULL;
	const char *error = !m ? "io_error" : !e ? "not_installed" : e->is_running ? "running_system" : NULL;
	error = error ? error : REMOVERS[*e->part != 0](q, e);
	free(m);
	q->s->count = 0; /* free space changed */
	return error;
}

/* ---- the start check (grubcfg.h) ----------------------------------------------------- */

/* The running install's count in every menu that keeps one. */
static const char *apply_running_tries(struct server *s, const char *value)
{
	if (ensure_running(s) || !*s->running.id)
		return "not_installed";
	if (!s->count)
		refresh_partitions(s);
	struct machine_scan *scan = malloc(sizeof *scan);
	if (!scan)
		return "io_error";
	scan_machine_with(s->env, s->ops, s->parts, s->count, find_partition(s->parts, s->count, s->running.part), scan);
	int failed = apply_install_tries(s->env, s->ops, scan, s->running.id, value);
	free(scan);
	return failed ? "menu_failed" : NULL;
}

/* The update was written by the pc-installd of the system before it, with that build's variants (grubcfg.c VARIANTS):
 * the first completed start of the new system writes the entry again with its own, so a variant a build dropped (the
 * NVIDIA one) leaves the menu now, not after one more update. Only logged when it fails: the count is already done. */
static void refresh_running_entry(const struct request *q)
{
	struct apply_job job;
	const char *error = open_running(q, &job);
	if (!error && !job.is_previous)
		run_refresh_entry(&job, &error);
	if (error)
		log_line("pc-installd: the menu entry of the running install was not refreshed (%s)", error);
}

static void keep_running_entry(const struct request *q) { (void)q; }

/* done: a start completed (init, pc-installd --boot-done); retry: two more starts of the new system; keep: the
 * previous system goes on starting, without the message. */
static const struct {
	const char *state;
	const char *value;
	void (*after)(const struct request *);
} TRIES_STATES[] = { { "done", NULL, refresh_running_entry },
		     { "retry", TRIES_ARMED, keep_running_entry },
		     { "keep", TRIES_KEEP, keep_running_entry } };

static const char *handle_set_boot_tries(const struct request *q)
{
	const char *state = find_field(q->m, "state");
	for (size_t i = 0; state && i < sizeof TRIES_STATES / sizeof *TRIES_STATES; i++) {
		if (strcmp(state, TRIES_STATES[i].state))
			continue;
		const char *error = apply_running_tries(q->s, TRIES_STATES[i].value);
		if (!error)
			TRIES_STATES[i].after(q);
		return error;
	}
	return "bad_request";
}

/* ---- dispatch ------------------------------------------------------------------------- */

static const struct {
	const char *word;
	const char *(*handle)(const struct request *);
} HANDLERS[] = {
	{ "INFO", handle_info },	 { "LIST", handle_list },	    { "INSPECT", handle_inspect },
	{ "CHECK", handle_check },	 { "INSTALL", handle_install },	    { "UNINSTALL", handle_uninstall },
	{ "FIND_UPDATE", handle_find_update }, { "ENROLL_KEY", handle_enroll_key },
	{ "PACKAGE_INFO", handle_package_info }, { "APPLY_PACKAGE", handle_apply_package },
	{ "LOADERS", handle_loaders }, { "REINSTALL_LOADERS", handle_reinstall_loaders },
	{ "DROP_PREVIOUS", handle_drop_previous }, { "PREVIOUS", handle_previous },
	{ "PATCHES", handle_patches },	 { "REMOVE_PATCH", handle_remove_patch },
	{ "ADDONS", handle_addons },	 { "REMOVE_ADDON", handle_remove_addon },
	{ "BOOT_MENU", handle_boot_menu }, { "SET_BOOT_MENU", handle_set_boot_menu },
	{ "HIDE_BOOT_ENTRY", handle_hide_boot_entry },
	{ "SET_BOOT_ENTRY", handle_set_boot_entry }, { "ADD_BOOT_COPY", handle_add_boot_copy },
	{ "REMOVE_BOOT_COPY", handle_remove_boot_copy }, { "SET_BOOT_ORDER", handle_set_boot_order }, { "REMOVE_INSTALL", handle_remove_install },
	{ "SET_BOOT_TRIES", handle_set_boot_tries }, { "SET_NEXT_BOOT", handle_set_next_boot },
	{ "DEVELOPER_MODE", handle_developer_mode }, { "SET_DEVELOPER_KEY", handle_set_developer_key },
	{ "REMOVE_DEVELOPER_KEY", handle_remove_developer_key },
};

static const char *dispatch(const struct request *q)
{
	for (size_t i = 0; i < sizeof HANDLERS / sizeof *HANDLERS; i++)
		if (!strcmp(HANDLERS[i].word, q->m->word))
			return HANDLERS[i].handle(q);
	return "bad_request";
}

void handle_line_with_fds(struct server *s, const char *line, const int *fds, int count, reply_fn reply, void *ctx)
{
	struct msg m;
	struct line ok;
	struct request q = { s, &m, reply, ctx, count > 0 ? fds[0] : -1, count > 1 ? fds[1] : -1, &ok };
	line_begin(&ok, "OK");
	const char *error = parse_msg(line, &m) ? "bad_request" : dispatch(&q);
	if (error) {
		send_error(&q, error);
		return;
	}
	send_line(&q, &ok);
}

void handle_line_with_fd(struct server *s, const char *line, int fd, reply_fn reply, void *ctx)
{
	handle_line_with_fds(s, line, &fd, 1, reply, ctx);
}

void handle_line(struct server *s, const char *line, reply_fn reply, void *ctx)
{
	handle_line_with_fd(s, line, -1, reply, ctx);
}
