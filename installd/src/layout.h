/*
 * The install folder beyond the system and the data: what updates and patches leave there
 * (device/pc/pc_x86_64/docs/UPDATES.md). Every final name is reached by a rename of a complete file.
 */
#pragma once

#define KERNEL_FILE "kernel"
#define KERNEL_OLD "kernel.old"
#define INITRD_FILE "initrd.img"
#define INITRD_OLD "initrd.old.img"
#define SYSTEM_NEW_IMAGE "system.new.img"
#define SYSTEM_NEW_DIR "system.new"
#define PATCHES_DIR "patches"
#define UPDATE_LOCALE "update-locale"
/* The builder's certificate, kept in the install folder too: it checks update packages when no ESP of the
 * install's disk has EFI/LineageOS (a BIOS install, or a disk whose only ESP is elsewhere). */
#define UPDATE_KEY "ENROLL_THIS_KEY_IN_MOKMANAGER.der"
/* The developer mode's public key (DER), only while the mode is on: patches signed with it are accepted
 * (docs/UPDATES.md, "Developer mode"). Mode 0600; turning the mode off deletes it with the patches it signed. */
#define DEVELOPER_KEY "developer-key.der"

/* PREVIOUS_* flags (grubcfg.h) from what the folder at dir holds: a previous or staged system, and the
 * kernel and initrd from before the last update or kernel patch. */
int read_previous_flags(const char *dir);
/* dir/name.tmp is complete and takes name's place; the file it replaces becomes old_name, or is
 * dropped when old_name is NULL. */
int swap_in_file(const char *dir, const char *name, const char *old_name);
/* dir/old_name becomes name again, when it exists. */
int restore_old_file(const char *dir, const char *name, const char *old_name);
/* An update waiting for the next boot (system.new*, update-locale) and what a cut-off write left
 * (*.tmp). */
int remove_staged_update(const char *dir);
/* An update waits in dir for the next boot (system.new.img or system.new/): the next start runs its build. */
int is_update_staged(const char *dir);

/* "Remove previous systems" (DROP_PREVIOUS): what the running install may drop to free space. */
struct previous_keep {
	int is_previous;    /* the running system is the previous one (pc.previous=1: pc-init started system.old) */
	int kernel_patched; /* a patch replaced the kernel: kernel.old is the one REMOVE_PATCH puts back */
	int initrd_patched; /* the same for initrd.old.img */
};
#define PREVIOUS_FILES_MAX 4
/* The names in dir that hold only the previous system: system.old.img or system.old/, and kernel.old and
 * initrd.old.img it starts with. Nothing while the previous system runs; the kernel and initrd stay while an update
 * is staged (the next start makes this system the previous one, started with them) or while a patch holds them.
 * Never the system, the data, a staged update, patches, add-ons or the kept loaders. Returns the count. */
int find_previous_files(const char *dir, const struct previous_keep *keep, const char *out[PREVIOUS_FILES_MAX]);
/* Bytes the names in dir hold (directories walked, hardlinks once). */
unsigned long long measure_previous_files(const char *dir, const char *const *names, int count);
int remove_patches(const char *dir);
