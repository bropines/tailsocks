# Shared library portion of hev-socks5-tunnel/Android.mk, adapted for TailSocks.
# Copyright (C) 2021 The Android Open Source Project
# Licensed under the Apache License, Version 2.0
# https://www.apache.org/licenses/LICENSE-2.0
# Distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.
HEV_DIR := $(TAILSOCKS_JNI)/hev-socks5-tunnel
include $(HEV_DIR)/third-part/yaml/Android.mk
include $(HEV_DIR)/third-part/lwip/Android.mk
include $(HEV_DIR)/third-part/hev-task-system/Android.mk

LOCAL_PATH := $(TAILSOCKS_JNI)
include $(CLEAR_VARS)
SRCDIR := $(HEV_DIR)/src
include $(HEV_DIR)/build.mk
LOCAL_MODULE := hev-socks5-tunnel
LOCAL_SRC_FILES := hev-android.c $(patsubst $(LOCAL_PATH)/%,%,$(filter-out $(SRCDIR)/hev-jni.c,$(SRCFILES)))
LOCAL_C_INCLUDES := $(SRCDIR) $(SRCDIR)/misc $(SRCDIR)/core/include \
    $(HEV_DIR)/third-part/yaml/include $(HEV_DIR)/third-part/lwip/src/include \
    $(HEV_DIR)/third-part/lwip/src/ports/include $(HEV_DIR)/third-part/hev-task-system/include
LOCAL_CFLAGS += -DFD_SET_DEFINED -DSOCKLEN_T_DEFINED -DENABLE_LIBRARY $(VERSION_CFLAGS)
ifeq ($(TARGET_ARCH_ABI),armeabi-v7a)
LOCAL_CFLAGS += -mfpu=neon
endif
# hev-main.c calls run only between successful tunnel_init and tunnel_fini.
LOCAL_LDFLAGS += -Wl,--wrap=hev_socks5_tunnel_run -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384
LOCAL_STATIC_LIBRARIES := yaml lwip hev-task-system
include $(BUILD_SHARED_LIBRARY)
