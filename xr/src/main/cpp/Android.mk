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
LOCAL_SRC_FILES := xr.cpp ktx.cpp basis/transcoder/basisu_transcoder.cpp basis/zstd/zstddeclib.c
LOCAL_CPPFLAGS := -std=c++17 -Wall
# (Only plain pictures are wanted from Basis Universal, not the kinds that graphics chips take.)
LOCAL_CFLAGS := -O2 -DBASISD_SUPPORT_KTX2_ZSTD=1 -DBASISD_SUPPORT_DXT1=0 -DBASISD_SUPPORT_DXT5A=0 -DBASISD_SUPPORT_BC7=0 \
    -DBASISD_SUPPORT_BC7_MODE5=0 -DBASISD_SUPPORT_PVRTC1=0 -DBASISD_SUPPORT_PVRTC2=0 -DBASISD_SUPPORT_ETC2_EAC_A8=0 \
    -DBASISD_SUPPORT_ETC2_EAC_RG11=0 -DBASISD_SUPPORT_ATC=0 -DBASISD_SUPPORT_FXT1=0
LOCAL_LDLIBS := -llog -lEGL -lGLESv3
LOCAL_SHARED_LIBRARIES := openxr_loader
include $(BUILD_SHARED_LIBRARY)
