/* The partitions pc-installd offers: file system, label, size, free space, ESP and live source. */
#pragma once
#include "model.h"
#include "parttable.h"
#include "sysops.h"

int find_partitions(const struct sys_env *env, const struct sys_ops *ops, struct partition *out, int max);
const struct partition *find_partition(const struct partition *parts, int count, const char *name);
/* The ESP on the target's disk, else the first ESP that is not on the live drive. */
const struct partition *find_esp(const struct partition *parts, int count, const struct partition *target);
/* source: the live source's partition, or its whole disk; every partition on it is marked. */
void apply_source_mark(struct partition *parts, int count, const char *source);
/* Marks every disk with a live system (install-live.id) as the source: the fallback when the medium we booted from is
 * not known. */
void apply_live_markers(struct partition *parts, int count);
/* A disk that leaves with the person: removable media, anything behind USB, or an SD card. */
int is_removable_disk(const struct sys_env *env, const char *disk);
unsigned read_block_size(const struct sys_env *env, const char *disk);
int read_part_table(const struct sys_env *env, const char *disk, struct part_table *t);
