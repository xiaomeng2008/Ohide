LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE     := normsg_hide
LOCAL_SRC_FILES  := zygisk_hide.cpp
# Release 配置：关闭异常/RTTI，去掉 .gcc_except_table、.eh_frame 与 RTTI 类型名字符串（减少指纹）
LOCAL_CPPFLAGS   := -std=c++17 -O2 -fvisibility=hidden -fno-exceptions -fno-rtti -Wall -DWXH_ENABLE_LOG
LOCAL_LDLIBS     :=
LOCAL_LDFLAGS   := -Wl,--exclude-libs,ALL -Wl,-soname,libnormsg_hide.so
include $(BUILD_SHARED_LIBRARY)
