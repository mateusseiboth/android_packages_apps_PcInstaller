#define _GNU_SOURCE
#include "display.h"

#include <dirent.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "bootfiles.h"
#include "util.h"

#define MAX_TEXT_SIZE 40

static int is_built_in(const char *name) { return strstr(name, "eDP") || strstr(name, "LVDS") || strstr(name, "DSI"); }

/* The shorter side of "WxH", 0 when it is not that. */
static int parse_short_side(const char *mode)
{
	int w = 0, h = 0;
	char tail = 0;
	if (sscanf(mode, "%dx%d%c", &w, &h, &tail) < 2 || w <= 0 || h <= 0)
		return 0;
	return w < h ? w : h;
}

static int read_connector_size(const char *dir, const char *name)
{
	char path[PATH_MAX + 300], text[64];
	snprintf(path, sizeof path, "%s/%s/status", dir, name);
	if (read_text(path, text, sizeof text) || strcmp(text, "connected"))
		return 0;
	snprintf(path, sizeof path, "%s/%s/modes", dir, name);
	return read_text(path, text, sizeof text) ? 0 : parse_short_side(text);
}

int read_display_size(const struct sys_env *env)
{
	char dir[PATH_MAX];
	int found = 0, is_found_built_in = 0;
	snprintf(dir, sizeof dir, "%s/class/drm", env->sysfs);
	DIR *d = opendir(dir);
	for (struct dirent *e; d && (e = readdir(d));) {
		if (strncmp(e->d_name, "card", 4) || !strchr(e->d_name, '-'))
			continue;
		int size = read_connector_size(dir, e->d_name), is_panel = is_built_in(e->d_name);
		if (size && (!found || (is_panel && !is_found_built_in))) {
			found = size;
			is_found_built_in = is_panel;
		}
	}
	if (d)
		closedir(d);
	return found;
}

/* The smallest font up to 1200 pixels, so every screen gets the themed menu. */
int find_auto_text_size(int short_side)
{
	static const struct {
		int max_side, size;
	} STEPS[] = { { 1200, 16 }, { 1600, 24 }, { 2159, 32 }, { INT_MAX, MAX_TEXT_SIZE } };
	for (size_t i = 0; i < sizeof STEPS / sizeof *STEPS; i++)
		if (short_side <= STEPS[i].max_side)
			return short_side > 0 ? STEPS[i].size : 0;
	return 0;
}

int pick_text_size(int chosen, int short_side, unsigned caps)
{
	int wanted = chosen ? chosen : find_auto_text_size(short_side), best = 0;
	if (!wanted)
		return 0;
	for (int i = 0; i < GRUB_FONT_COUNT; i++) {
		int size = GRUB_FONT_SIZES[i], is_built = caps & GRUB_CAP_FONT_BASE << i;
		/* The largest size up to the wanted one; else the smallest above it. */
		int is_closer = !best || (size <= wanted ? size > best || best > wanted : best > wanted && size < best);
		best = is_built && is_closer ? size : best;
	}
	return best;
}
