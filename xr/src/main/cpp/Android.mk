LOCAL_PATH := $(call my-dir)

# The Khronos OpenXR loader, unpacked from its package on Maven Central by the unpackOpenxr task.
OPENXR := $(LOCAL_PATH)/../../../build/openxr

include $(CLEAR_VARS)
LOCAL_MODULE := openxr_loader
LOCAL_SRC_FILES := $(OPENXR)/jni/$(TARGET_ARCH_ABI)/libopenxr_loader.so
LOCAL_EXPORT_C_INCLUDES := $(OPENXR)/prefab/modules/headers/include
include $(PREBUILT_SHARED_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := stormlightxr
LOCAL_SRC_FILES := xr.cpp
LOCAL_CPPFLAGS := -std=c++17 -Wall
LOCAL_LDLIBS := -llog -lEGL -lGLESv3
LOCAL_SHARED_LIBRARIES := openxr_loader
include $(BUILD_SHARED_LIBRARY)
