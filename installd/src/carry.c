#include "carry.h"

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/xattr.h>
#include <unistd.h>

#include "util.h"

#define SYSTEM_UID 1000
#define WIFI_UID 1010
#define CARRY_FILE "misc/pc-setup/carry.conf"
#define WIFI_FILE "misc/apexdata/com.android.wifi/WifiConfigStore.xml"

/* ---- request -------------------------------------------------------------------------- */

static int is_valid_line(const char *line, size_t len)
{
	size_t key = strspn(line, "abcdefghijklmnopqrstuvwxyz_");
	if (!key || key >= len || line[key] != '=')
		return 0;
	for (size_t i = key + 1; i < len; i++)
		if ((unsigned char)line[i] < ' ' || line[i] == 0x7f)
			return 0;
	return 1;
}

int is_valid_carry(const char *blob)
{
	size_t total = strlen(blob);
	if (!total || total > CARRY_MAX || blob[total - 1] != '\n')
		return 0;
	for (const char *line = blob; *line;) {
		const char *end = strchr(line, '\n');
		if (!end || !is_valid_line(line, (size_t)(end - line)))
			return 0;
		line = end + 1;
	}
	return 1;
}

void read_carry(const struct msg *m, struct plan_request *r)
{
	const char *flag = find_field(m, "keep_settings");
	char key[16];
	r->keep_settings = 0;
	r->carry[0] = 0;
	if (!flag || strcmp(flag, "1"))
		return;
	for (int i = 0; i < CARRY_PIECES; i++) {
		snprintf(key, sizeof key, "carry%d", i);
		const char *piece = find_field(m, key);
		if (piece && strlen(r->carry) + strlen(piece) > CARRY_MAX) {
			log_line("settings to keep are too long, dropped");
			r->carry[0] = 0;
			return;
		}
		if (piece)
			strcat(r->carry, piece);
	}
	r->keep_settings = is_valid_carry(r->carry);
	if (!r->keep_settings) {
		log_line("settings to keep are not valid, dropped");
		r->carry[0] = 0;
	}
}

/* ---- files ---------------------------------------------------------------------------- */

/* Creates what is missing of root/rel; the folders already there are left as they are. */
static int make_owned_dirs(const char *root, const char *rel, unsigned mode, unsigned uid)
{
	char path[PATH_MAX / 2], full[PATH_MAX];
	snprintf(path, sizeof path, "%s", rel);
	for (char *slash = strchr(path, '/'); ; slash = strchr(slash + 1, '/')) {
		if (slash)
			*slash = 0;
		snprintf(full, sizeof full, "%s/%s", root, path);
		int made = !mkdir(full, mode);
		if (!made && errno != EEXIST)
			return -1;
		if (made && (chown(full, uid, uid) || chmod(full, mode)))
			return -1;
		if (!slash)
			return 0;
		*slash = '/';
	}
}

static int save_owned_file(const char *path, const void *data, size_t len, unsigned uid)
{
	int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC | O_NOFOLLOW | O_CLOEXEC, 0600);
	int failed = fd < 0 || write_all(fd, data, len) || fchown(fd, uid, uid) || fchmod(fd, 0600);
	if (fd >= 0 && close(fd))
		failed = 1;
	return failed ? -1 : 0;
}

static int save_in(const char *root, const char *rel, const void *data, size_t len, unsigned uid)
{
	char dir[PATH_MAX / 2], path[PATH_MAX];
	snprintf(dir, sizeof dir, "%s", rel);
	*strrchr(dir, '/') = 0;
	snprintf(path, sizeof path, "%s/%s", root, rel);
	return make_owned_dirs(root, dir, 0770, SYSTEM_UID) || save_owned_file(path, data, len, uid);
}

/* The networks are best effort: no store (a live session that never joined one) is not a failure. */
static void save_wifi_store(const char *root, const char *wifi_store)
{
	unsigned char *data = NULL;
	size_t len = 0;
	if (!wifi_store || load_file(wifi_store, WIFI_STORE_MAX, &data, &len))
		return;
	if (save_in(root, WIFI_FILE, data, len, WIFI_UID))
		log_line("Wi-Fi networks not copied");
	free(data);
}

/* What the carried files and their folders are labeled in the running system (system/sepolicy and device/pc
 * file_contexts). Made here by this daemon, they took the install folder's pc_install_file, and under enforcing vold,
 * logd and vold_prepare_subdirs could not even search /data/misc of the new install. */
static const struct {
	const char *rel;
	const char *label;
} CARRY_LABELS[] = {
	{ "misc", "u:object_r:system_data_file:s0" },
	{ "misc/pc-setup", "u:object_r:pc_setup_data_file:s0" },
	{ CARRY_FILE, "u:object_r:pc_setup_data_file:s0" },
	{ "misc/apexdata", "u:object_r:apex_module_data_file:s0" },
	{ "misc/apexdata/com.android.wifi", "u:object_r:apex_wifi_data_file:s0" },
	{ WIFI_FILE, "u:object_r:apex_wifi_data_file:s0" },
};

static void label_carry_files(const char *root)
{
	char path[PATH_MAX];
	for (size_t i = 0; i < sizeof CARRY_LABELS / sizeof *CARRY_LABELS; i++) {
		snprintf(path, sizeof path, "%s/%s", root, CARRY_LABELS[i].rel);
		const char *label = CARRY_LABELS[i].label;
		if (lsetxattr(path, "security.selinux", label, strlen(label) + 1, 0) && errno != ENOENT)
			log_line("cannot label %s: %s", CARRY_LABELS[i].rel, strerror(errno));
	}
}

int save_carry_files(const char *root, const char *blob, const char *wifi_store)
{
	if (!is_valid_carry(blob) || save_in(root, CARRY_FILE, blob, strlen(blob), SYSTEM_UID))
		return -1;
	save_wifi_store(root, wifi_store);
	label_carry_files(root);
	return 0;
}
