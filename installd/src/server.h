/* pc-installd's requests: one line in, zero or more data lines out, then OK or ERR code=... */
#pragma once
#include "model.h"
#include "source.h"
#include "sysops.h"

#define PROTOCOL_VERSION 4
#define MAX_PARTITIONS 64

struct server {
	const struct sys_env *env;
	const struct sys_ops *ops;
	struct live_source src;
	int src_state; /* 0 not looked yet, 1 mounted, -1 missing (looked again on the next request, a few times) */
	int src_found; /* the live drive was found behind /, mounted or not: its disk is never a target */
	int src_tries; /* failed attempts so far */
	struct running_install running;
	int running_state; /* 0 not looked yet, 1 an installed system, -1 the live system */
	struct partition parts[MAX_PARTITIONS];
	int count;
};

typedef void (*reply_fn)(void *ctx, const char *line);

void server_init(struct server *s, const struct sys_env *env, const struct sys_ops *ops);
void handle_line(struct server *s, const char *line, reply_fn reply, void *ctx);
/* fd: the file descriptor that came with the line (SCM_RIGHTS), or -1; the caller closes it. */
void handle_line_with_fd(struct server *s, const char *line, int fd, reply_fn reply, void *ctx);
/* fds[0] is the package, fds[1..] (APPLY_PACKAGE of an update) the add-on zips that come with it. */
void handle_line_with_fds(struct server *s, const char *line, const int *fds, int count, reply_fn reply, void *ctx);
