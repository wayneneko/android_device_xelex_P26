/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include <cstring>
#include <unistd.h>

#define _REALLY_INCLUDE_SYS__SYSTEM_PROPERTIES_H_
#include <sys/_system_properties.h>

#include "vendor_init.h"

namespace {

bool is_normal_boot() {
#ifdef RECOVERY
    return false;
#else
    return access("/system/bin/recovery", F_OK) != 0;
#endif
}

void property_override(const char* prop, const char* value, bool add = true) {
    auto pi = const_cast<prop_info*>(__system_property_find(prop));
    if (pi != nullptr) {
        __system_property_update(pi, value, strlen(value));
    } else if (add) {
        __system_property_add(prop, strlen(prop), value, strlen(value));
    }
}

void sanitize_bootloader_props() {
    if (!is_normal_boot()) {
        return;
    }

    property_override("ro.boot.verifiedbootstate", "green");
    property_override("ro.boot.flash.locked", "1");
    property_override("ro.boot.vbmeta.device_state", "locked");
    property_override("ro.boot.veritymode", "enforcing");
    property_override("ro.boot.warranty_bit", "0");
    property_override("ro.warranty_bit", "0");
    property_override("ro.is_ever_orange", "0");
}

}  // namespace

void vendor_process_bootenv() {
    sanitize_bootloader_props();
}

void vendor_load_properties() {
    if (!is_normal_boot()) {
        return;
    }

    sanitize_bootloader_props();
    property_override(
            "ro.system.build.fingerprint",
            "Xelex/Xelex10_Ultra/Xelex10_Ultra:14/20240427/UP1v:user/release-keys");
}
