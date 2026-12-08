/*
 * The panel's size, for the size of the GRUB menu's text. GRUB draws the menu with a font built into its image
 * (grubcfg.c writes the lines, bootfiles.h says which sizes the GRUB on the ESP has).
 */
#pragma once
#include "sysops.h"

/* The short side in pixels of the preferred mode of the built-in panel (eDP, LVDS, DSI), else of the first
 * connected output (sysfs/class/drm/<connector>/{status,modes}); 0 when none is known. */
int read_display_size(const struct sys_env *env);
/* The text size in pixels for a panel (0 keeps the firmware's console: small screens). */
int find_auto_text_size(int short_side);
/* The size to use: the person's choice (0 = automatic) or the panel's, then the nearest size the GRUB has
 * (caps from read_grub_caps); 0 when there is no font to use. */
int pick_text_size(int chosen, int short_side, unsigned caps);
