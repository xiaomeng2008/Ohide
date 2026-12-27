# v1.2 界面恢复核对

## 原因与恢复范围

`87da5ca` 把原有 Comma 玻璃宿主与三页导航替换成 Qyin 玻璃、独立顶部模糊层和四页导航；`8488c64` 只把部分控件换回原生 MIUIX，仍未恢复原设计。

本次以 `feat/v1.2-lean` 的 `8488c64` 为起点：
- `MainActivity.kt`：恢复 `93cf8937` 的宿主、三页布局、MIUIX 行组件与原有功能入口。
- `Glass.kt`、`GlassTabBar.kt`：恢复 Comma 材质与原底栏。
- `UiPrefs.kt`：恢复原有主题、背景图、模糊与滚动偏好，删除 Qyin 专用材质偏好 API；不清除用户存储。
- 删除 `com/qyin/liquidglass/` 的 13 个源码文件。Gradle 对比表明后续提交只变了版本号，没有增加新玻璃 Maven 依赖；所以不删原有 MIUIX/Comma 依赖，保留当前版本号 1.2.4 (7)。

相对设计基准的唯一源码偏离来自 `7bf02d2`：胶囊与标签以内容参与测量，避免 `matchParentSize` 尺寸塌陷；只在玻璃区域移动/尺寸变化时刷新宿主，并在底栏布局变化时刷新。保留原尺寸、字号、间距及三页结构。应用源码整体与 `7bf02d2` 一致。

## 功能保留证据

`git diff 93cf8937 -- panel/app/src/main/java/dev/probe/normsg/*.java zygisk panel/app/src/main/AndroidManifest.xml panel/app/src/main/res docs/LEAN-ARCHITECTURE.md` 应无输出。

以下业务文件与 `8488c64`、`93cf8937` 均保持一致：
- `CapturedRiskStore.java`：捕获记录、黑名单增删、包名与受保护包检查。
- `PackageHideConfig.java`、`PackageHideHook.java`：六目标范围与 fail-safe 包管理隐藏。
- `Config.java`、`ConfigProvider.java`、`Settings.java`：配置、跨进程同步与目标开关。
- `PhoneManagerBoost.java`、`FamilyGuardBlock.java`、`ProbeHook.java`：增强项、风险事件捕获、Hook 接入。
- `StatusProbe.kt`：属性桥接和 Hook 状态读取。
- `zygisk/module/module.prop`、`post-fs-data.sh`、`service.sh`、`zygisk/package_props.py`：纯属性桥接与打包脚本。
- `AndroidManifest.xml`、`res/values/arrays.xml`：配置提供器与六目标 scope。

`MainActivity.kt` 的六目标开关、手工增删黑名单、风险记录刷新/清空/拉黑、状态异步刷新逻辑均保留在原页面位置。后续提交只是把这些功能搬到新页面，没有新增业务能力。

## 静态检查

```sh
git diff --check
git diff 7bf02d2 -- panel/app/src/main/java
rg 'com\.qyin\.liquidglass|Qyin' panel/
```

前两项无输出；最后一项无匹配（退出码 1）。`UiPrefs.kt`、原有 `surf/comma/android/ui/` 与设计基准一致。

## 设备验收范围

编译通过不能证明视觉一致或 LSPosed/Root 功能正常。仍需在 Android 13+ 真机检查三页导航、浅深主题、背景图、玻璃折射、滚动收起行为、黑名单输入、六目标开关与真实目标进程 Hook。未安装真机，不能宣称已完成视觉或 Hook 验收。

## 沙箱构建结果（2026-12-27）

使用 Temurin JDK 21.0.13.1、Gradle 9.3.1，SDK Manager 安装 `platforms;android-37.0`、`build-tools;36.0.0`、`platform-tools`。未改 Gradle 配置或降低 SDK/依赖版本。

在仓库根目录执行（工具下载到本地忽略目录 `.tools/`）：

```sh
export JAVA_HOME="$PWD/.tools/jdk-21.0.13.1+2"
export ANDROID_HOME="$PWD/.tools/android-sdk"
.tools/gradle-9.3.1/bin/gradle -p panel :app:assembleDebug \
  --no-daemon --max-workers=2 --info \
  -Dorg.gradle.jvmargs='-Xmx1400m -Dfile.encoding=UTF-8' \
  -Dorg.gradle.internal.http.connectionTimeout=10000 \
  -Dorg.gradle.internal.http.socketTimeout=10000
```

结果：`BUILD SUCCESSFUL in 11m 2s`，`37 actionable tasks: 32 executed, 5 from cache`。Kotlin 与 Java 编译、DEX、APK 打包全部通过。Kotlin 警告为旧 TextField API 弃用、一个冗余 Elvis 表达式；未为消警告改动 UI。首次启动构建因依赖下载慢而中断重试，此处记录的是最终完整运行。

产物：`panel/app/build/outputs/apk/debug/app-debug.apk`，`dev.probe.normsg`，版本 `1.2.4 (7)`，debug 签名。`apksigner verify --verbose` 验证通过（v2）。SHA-256：

```text
05d48f62ca68af3d10a4fa1dd890437ed70196ed580d9755bf68dffc0e6e2b95
```

APK 已附在任务交付消息，不提交二进制到源码。`adb devices` 无设备，未作视觉验收。debug 签名产物不能证明可覆盖安装现有不同签名版本。
