# NOTICE — 仿 iOS 资源库（独立 LSPosed 模块）

本模块为独立抽取的衍生作品，仅含“仿 iOS 资源库”一个功能。

## 来源与许可

- 资源库功能源自 **MiToverG422/ONextBox**（https://github.com/MiToverG422/ONextBox），
  commit `0e7eaaa`，按 **GNU General Public License v3.0** 发布；本模块根目录的
  `LICENSE` 即该许可证全文。本模块同样按 GPL-3.0 发布。
- 抽取的文件：`LauncherCategoryPageHooker`、`LauncherCategoryPanel`、
  `LauncherCategoryTopBlur`、`LauncherCategoryModeScope`、
  `LauncherCategoryStateReapply`、`LauncherCategoryPageRules`、
  `LauncherDexResolver`、`LauncherDynamicTargets`、`LauncherModeApi`、
  `ApkDexSession`、`DexDescriptorStore`、`DexThreadPolicy`、
  `compat/ModernReflect`、`HostClassLookup`（另含 2 个单测文件）。
- ONEXTBox 的其他全部功能均未带入本模块。

## 相对上游的改动

- 包名由 `com.mi.onextbox` 改为 `dev.roy.applibrary`。
- ONEXTBox 的骨架（热重载、适配门控、诊断上报、200+ 功能开关的 LspConfig）
  被 6 个最小 shim 替代（见 `app/src/main/java/dev/roy/applibrary/lsp/` 下的
  HookLog / HotReloadLifecycle / ModernHookRegistry / ModernHookRuntime /
  LspConfig / FeatureConfig）；无热重载，改开关后需重启桌面进程。
- 配置走单源 libxposed RemotePreferences（group `lsp_features`，
  key `launcher_rightmost_categories`，默认关闭），与上游同名以便迁移。
- Bug 修复（详见 `BUILD_NOTES.md`）：B1——救援/收尾的 `goToState`/`reapply`/
  `prepareIconReturn` 包进抽屉作用域；B8——`LauncherCategoryStateReapply`
  的 `.single{}` 改为取首个匹配、找不到则记 warning 后跳过。

## 第三方依赖（仅构建期 / 运行时库）

- io.github.libxposed:api / service 102.0.0（Apache-2.0）
- androidx.core:core-ktx 1.18.0（Apache-2.0）
- org.luckypray:dexkit 2.3.0（LGPL-3.0）
- junit 4.13.2（EPL-1.0，仅测试）
