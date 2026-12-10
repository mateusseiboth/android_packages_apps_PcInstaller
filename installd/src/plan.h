/* Checks an install request against the partition, the live source and what is already there. */
#pragma once
#include "model.h"

#define CARRY_MAX 1024

#define PLAN_MARGIN (256ULL << 20)
#define PLAN_MIN_DATA (2ULL << 30)
/* Empty file in the install folder's metadata/ (pc-init: /metadata) that asks for encrypted new data. */
#define ENCRYPT_MARKER "pc-encrypt"

struct fs_rule {
	const char *type;
	const char *reason;     /* NULL when usable, else the error code */
	int allows_folders;     /* extracted system/ and userdata/ need Linux permissions and xattrs */
	unsigned long long max_file;
	const char *mount_type; /* kernel file system name */
};

struct plan_request {
	char part[32];
	char folder[128];
	const char *system_form; /* image | folder */
	const char *data_form;   /* image | folder | keep */
	unsigned long long data_size;
	int encrypt;             /* new data is encrypted (file-based encryption); 0 for an update */
	int keep_settings;       /* a live install: the session's settings go to the new data (carry.h) */
	char carry[CARRY_MAX + 1]; /* their key=value lines, validated; empty without keep_settings */
};

struct plan_result {
	const char *error; /* error code, see the repository README, "Errors" */
	const char *mode;  /* install | update */
	unsigned long long need;
};

const struct fs_rule *find_fs_rule(const char *type);
/* The kernel's name for a probed file system (ntfs is mounted with ntfs3). */
const char *find_mount_type(const char *fs);
/* The error for a partition that could not be mounted: mount_failed (the Windows hint) only for the file systems
 * Windows leaves locked (ntfs, exfat, bitlocker), mount_failed_generic for the rest. */
const char *find_mount_error(const char *fs);
int is_valid_folder(const char *folder);
/* 0 when the plan can run; else -1 with out->error set. */
int validate_plan(const struct plan_request *r, const struct partition *p, const struct source_sizes *src,
		  const struct install_state *state, const struct machine *m, struct plan_result *out);
