/*
 * The loaders we put on the ESP. EFI/LineageOS holds shim (Microsoft-signed), MokManager, our signed
 * GRUB and the builder's key; the fallback path EFI/BOOT gets shim as BOOTX64.EFI with GRUB and MokManager
 * next to it (shim loads them from its own directory), only when it is free or already ours.
 */
#pragma once

#define EFI_MENU_DIR "EFI/LineageOS"
#define EFI_FALLBACK_DIR "EFI/BOOT"

/* Copies the loaders from the live source folder into <esp>/EFI/LineageOS. */
int save_efi_files(const char *src_dir, const char *esp);
/* EFI/BOOT holds our loader: our GRUB as BOOTX64.EFI (older installs), or our GRUB next to shim. */
int is_our_fallback(const char *esp);
/* No BOOTX64.EFI yet, or ours; decide before save_efi_files replaces our GRUB. */
int is_fallback_free(const char *esp);
int save_fallback_files(const char *src_dir, const char *esp);
/* Bytes save_efi_files (and save_fallback_files with with_fallback) still need on the mounted ESP: every loader in whole
 * clusters, less what our own copy there already takes, plus room for the menus. */
unsigned long long find_efi_need(const char *src_dir, const char *esp, int with_fallback, unsigned long long cluster);
/* EFI/BOOT/grub.cfg, which hands over to the menu in EFI/LineageOS. */
int save_fallback_menu(const char *esp);
void remove_fallback_files(const char *esp);

/*
 * 32-bit UEFI on a 64-bit PC (Bay Trail tablets such as the Linx 1020, #762) starts only 32-bit loaders. There is no
 * 32-bit shim: our GRUB for i386-efi, unsigned (these PCs boot with Secure Boot off), goes to EFI/LineageOS as
 * grubia32.efi, and to EFI/BOOT as BOOTIA32.EFI only when that is free or ours. Its embedded config finds
 * EFI/LineageOS/grub.cfg from either place, the same menu the 64-bit GRUB reads.
 */
#define EFI_IA32_GRUB "grubia32.efi"
#define EFI_IA32_FALLBACK "BOOTIA32.EFI"

/* The firmware is 32-bit UEFI: <sysfs>/firmware/efi/fw_platform_size reads 32. */
int is_efi_ia32(const char *sysfs);
/* No BOOTIA32.EFI yet, or ours; decide before save_ia32_files replaces our GRUB. */
int is_ia32_fallback_free(const char *esp);
int save_ia32_files(const char *src_dir, const char *esp, int with_fallback);
/* Bytes save_ia32_files still needs on the mounted ESP, as find_efi_need. */
unsigned long long find_ia32_need(const char *src_dir, const char *esp, int with_fallback, unsigned long long cluster);
/* EFI/BOOT/BOOTIA32.EFI goes when it is ours; call it while EFI/LineageOS/grubia32.efi is still there. */
void remove_ia32_fallback(const char *esp);
