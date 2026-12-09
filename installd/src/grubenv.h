/*
 * GRUB's environment block (grubenv next to grub.cfg): GRUBENV_SIZE bytes, a header line, name=value lines and
 * '#' up to the end. GRUB's save_env rewrites the file in place through its disk blocks, so it never creates or
 * grows one: pc-installd makes it whole (build_grubenv) and edits it only while it stays whole.
 */
#pragma once
#include <stddef.h>

#define GRUBENV_SIZE 1024

/* An empty block, GRUBENV_SIZE bytes and a terminating zero (out holds GRUBENV_SIZE + 1). */
void build_grubenv(char *out);
/* 1 when path is a whole block that GRUB can rewrite. */
int is_grubenv(const char *path);
/* The value of name; -1 when the file is not a whole block or has no such name. */
int read_grubenv_var(const char *path, const char *name, char *out, size_t cap);
/* Sets name to value (NULL removes it) in place. -1 when the file is not a whole block, the name or value has
 * a character GRUB would escape, or the lines no longer fit. */
int save_grubenv_var(const char *path, const char *name, const char *value);
