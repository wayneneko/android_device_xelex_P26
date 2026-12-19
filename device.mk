#
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#

# Audio parameter & dual Class-K PA firmware overrides for BlackBerry Q30 stereo speakers
# (must precede common.mk / vendor.mk so first-match-wins PRODUCT_COPY_FILES takes effect)
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/audio/audio_param/AudioParamOptions_vext.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_param/AudioParamOptions_vext.xml \
    $(LOCAL_PATH)/configs/audio/audio_param/PlaybackACF_AudioParam.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_param/PlaybackACF_AudioParam.xml \
    $(LOCAL_PATH)/configs/audio/audio_param/PlaybackDRC_AudioParam.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_param/PlaybackDRC_AudioParam.xml \
    $(LOCAL_PATH)/configs/audio/audio_param/PlaybackVolAna_AudioParam.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_param/PlaybackVolAna_AudioParam.xml \
    $(LOCAL_PATH)/configs/audio/firmware/ocs72xxx_p26_cf.bin:$(TARGET_COPY_OUT_VENDOR)/firmware/ocs72xxx_p26_cf.bin

# ST21NFC power-saving overrides (disable FW debug traces & screen-off/switch-off CE)
# (must precede common.mk / vendor.mk so first-match-wins PRODUCT_COPY_FILES takes effect)
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/nfc/libnfc-hal-st.conf:$(TARGET_COPY_OUT_VENDOR)/etc/libnfc-hal-st.conf \
    $(LOCAL_PATH)/configs/nfc/libnfc-nci.conf:$(TARGET_COPY_OUT_VENDOR)/etc/libnfc-nci.conf

# Inherit from xelex mt6789-common
$(call inherit-product, device/xelex/mt6789-common/common.mk)

# AAPT
PRODUCT_AAPT_CONFIG := normal
PRODUCT_AAPT_PREF_CONFIG := xxhdpi

# Device settings, BB10 Launcher & P26 NFC Wallet
PRODUCT_PACKAGES += \
    BB10Launcher \
    DeviceSettings \
    P26NfcWallet

# Universal square screen & Mini Program compatibility suite
$(call inherit-product, packages/apps/SquareScreenCompat/square_compat.mk)

# Init
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/init/init.p26.rc:$(TARGET_COPY_OUT_VENDOR)/etc/init/init.p26.rc

# Wi-Fi firmware config (screen-off broadcast packet drop filter)
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/wifi/wifi.cfg:$(TARGET_COPY_OUT_VENDOR)/firmware/wifi.cfg

# Keylayout
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/idc/P26-keyboard.idc:$(TARGET_COPY_OUT_VENDOR)/usr/idc/P26-keyboard.idc \
    $(LOCAL_PATH)/configs/idc/qpnp_keypad.idc:$(TARGET_COPY_OUT_VENDOR)/usr/idc/qpnp_keypad.idc \
    $(LOCAL_PATH)/configs/idc/touch_kbd.idc:$(TARGET_COPY_OUT_VENDOR)/usr/idc/touch_kbd.idc \
    $(LOCAL_PATH)/configs/keylayout/P26-keyboard.kl:$(TARGET_COPY_OUT_VENDOR)/usr/keylayout/P26-keyboard.kl \
    $(LOCAL_PATH)/configs/keylayout/touch_display.kl:$(TARGET_COPY_OUT_VENDOR)/usr/keylayout/touch_display.kl

# Overlays
PRODUCT_PACKAGES += \
    CarrierConfigResDevice \
    FrameworksResDevice \
    LineageSDKResDevice \
    NfcNciResDevice \
    SettingsProviderResDevice \
    SettingsResDevice \
    SystemUIOverlayTarget

# Soong namespaces
PRODUCT_SOONG_NAMESPACES += \
    $(LOCAL_PATH)

# Inherit the proprietary files
$(call inherit-product, vendor/xelex/P26/P26-vendor.mk)
