# Ohide 修改规则

## 设计基准与保护范围

用户认可的界面基准是 `93cf893739d81228d45b4c1eca38a35098dc31f9`（v1.2 功能已在其中）。保留 Comma 液态玻璃 + MIUIX 排版，以及首页 / 设置 / 关于三个入口。`7bf02d2` 的尺寸塌陷修复与按需失效优化可以保留；它不授权重新设计。

以下文件属于受保护 UI（路径均相对仓库根目录）：
- `panel/app/src/main/java/dev/probe/normsg/MainActivity.kt`：页面、导航、组件，也包含功能事件处理，必须逐段区分。
- 同目录的 `Glass.kt`、`GlassTabBar.kt`、`BackgroundView.kt`、`UiPrefs.kt`。
- `panel/app/src/main/java/surf/comma/android/ui/`：现有玻璃渲染与动画实现。
- `panel/app/src/main/res/` 与 `panel/app/src/main/AndroidManifest.xml` 中影响外观、主题、图标的内容。
- `panel/app/build.gradle.kts`、`panel/build.gradle.kts`、`panel/settings.gradle.kts` 中的 UI 依赖和插件配置。

## 执行约束

1. 功能需求不等于 UI 改版授权。需要改变配色、字重、间距、圆角、玻璃材质、动画、页面顺序或导航时，先列出具体变化并征得用户明确同意，再写代码。
2. 禁止整文件重写 UI、重新排版、拆分/合并页面，禁止换玻璃库或新增 UI 依赖，禁止重新引入 `com.qyin.liquidglass`。不得以“优化”“恢复原生”“统一风格”为由绕过授权。
3. 新功能只做最小增量改动，复用 `GlassPanel`、`GlassCapsuleButton`、`GlassChip`、`GlassPatch`、`GlassTabBar` 及现有 MIUIX 组件和行样式；保持现有尺寸和布局。
4. `MainActivity.kt` 混合 UI 与功能逻辑：只修改必要状态、回调和新增入口，不得借机格式化或替换整页。UI 恢复也不能回退 Hook、风险捕获、六目标开关、黑名单、属性桥接、脚本或配置。
5. 修复 UI 缺陷时先说明触发条件，限于缺陷所在最小代码段；外观变化仍须用户同意。无真机/模拟器时明确说明，不能声称视觉验收通过。

## 提交前检查清单

- 查看 `git diff --stat` 和逐文件 diff，只保留需求必需改动；逐一列出碰到的 UI 文件及原因。
- 用 `git diff 93cf8937 -- panel/app/src/main/java/dev/probe/normsg/` 核对设计差异，解释每项必要偏离。
- 确认 `rg 'com\.qyin\.liquidglass' panel/` 无引用；检查依赖未擅自增加。
- 在 `panel/` 执行 `gradle :app:assembleDebug`（或可用的 Gradle 路径），报告真实命令和结果；失败就报告原因，不可虚报通过。
- 有设备时检查三页导航、浅/深主题、背景图、玻璃按钮/标签、滚动收起标题/底栏、六目标开关、黑名单输入及状态刷新；区分编译通过与真机验证。
- 提交说明列出恢复的设计、保留的功能、验证证据和未验证风险；不得自行合并或发布。
