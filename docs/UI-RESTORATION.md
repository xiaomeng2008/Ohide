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
