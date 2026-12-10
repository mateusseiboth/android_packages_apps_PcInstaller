/*
 * "Keep the settings from this session": the live session's settings (time zone, language, keyboard, dark mode, the
 * Wi-Fi networks) are written into the new install's data, so the first start finds them. The app sends the
 * settings as key=value lines in the INSTALL line (README, "Keep the settings"); the daemon writes them as root.
 */
#pragma once
#include "plan.h"
#include "proto.h"

/* The Wi-Fi store of the running live session. */
#ifndef LIVE_WIFI_STORE
#define LIVE_WIFI_STORE "/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml"
#endif
#define CARRY_PIECES 7
#define WIFI_STORE_MAX (1ULL << 20)

/* Every line is key=value, key [a-z_]+, value without control characters; at most CARRY_MAX bytes. */
int is_valid_carry(const char *blob);
/* keep_settings=1 and carry0..carry6 (the blob in pieces). A blob that is not valid is dropped, never half kept:
 * the install goes on without the settings. */
void read_carry(const struct msg *m, struct plan_request *r);
/* root: the new data (a mounted data image, or the userdata folder). Writes misc/pc-setup/carry.conf and, when
 * wifi_store is a file of at most WIFI_STORE_MAX bytes, misc/apexdata/com.android.wifi/WifiConfigStore.xml. */
int save_carry_files(const char *root, const char *blob, const char *wifi_store);
