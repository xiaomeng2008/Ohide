APP_ABI      := arm64-v8a
APP_PLATFORM := android-29
APP_STL      := c++_static
# Release 配置：作者代码不使用异常/RTTI；关闭后去掉 .gcc_except_table/.eh_frame 与 RTTI 明文字符串
APP_CPPFLAGS := -std=c++17 -fno-exceptions -fno-rtti -fvisibility=hidden -O2
APP_STRIP_MODE := --strip-all
