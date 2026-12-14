# The HEV submodule supplies the tunnel, not its fire-and-forget JNI wrapper.
TAILSOCKS_JNI := $(call my-dir)
include $(TAILSOCKS_JNI)/byedpi/Android.mk
include $(TAILSOCKS_JNI)/hev-android.mk
