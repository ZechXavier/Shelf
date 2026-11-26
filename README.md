# Shelf (v1.1.0)

ColorOS 17 仿 iOS 资源库独立模块（基于 Modern Xposed API 102，作用域仅 `com.android.launcher`）。

## v1.1.0 核心修复与改进

1. **子文件夹动态时间阈值回退机制 (`0s ~ 15s` 可调，默认 `5s`)**：
   - **阈值时间内退出应用**：保持展开的子文件夹，窗口关闭动画精准回退至子文件夹内的应用图标位置。
   - **超过阈值时间退出应用**：在退回动画开始前主动收起子文件夹并清理 RenderNode，同时将 `getFirstMatchForAppClose` 动画落点平滑重定向至资源库外层分类文件夹卡片 (`mFolderIcon`)，彻底解决子文件夹已关闭但动画仍停留在原子文件夹坐标卡死的 Bug。
2. **修复退出应用后出现「应用抽屉空白界面」**：
   - 将 `LauncherCategoryPanel.syncStore` 改为严格的单向同步（仅 `drawerStore -> panel.store`），杜绝资源库分类/搜索态下的子集列表反向污染原生抽屉 `drawerStore`。
   - 新增原生抽屉全量应用快照保护 (`lastHealthyDrawerApps`) 与 `ensureHealthyNativeDrawer()`，在切回原生抽屉时自动校验并恢复 `MainRecyclerView` 可见性与数据绑定。
3. **修复资源库退出应用时「背景与顶栏模糊卡一下才加载」**：
   - `LauncherCategoryTopBlur` 缓存 `OplusViewBackgroundRenderEffect` 反射方法句柄与预构建的 `RenderEffect` 图层，在 `prepareIconReturn()` 及 `onAttachedToWindow()` 时同步预热绑定 (`warmUpBlur()`)，消除 `post {}` 延迟一帧导致的模糊跳变。
   - 在 `onStateTransitionStart` 阶段提前将 `NORMAL` 回退目标改写为 `ALL_APPS`，并在回退动画期间暂缓 `syncStore` 重绑列表，消除画面重叠与掉帧。
4. **真正的跨进程实时生效检测 (`ShelfStatusProvider` + `Binder` 双向心跳)**：
   - 解决了 API 102 下被 Hook 进程 (`com.android.launcher`) 内的 `RemotePreferences` 为只读镜像、无法回写状态导致永远显示「尚未上报」的问题。
   - 桌面进程启动并加载 Hook 后通过 `ContentResolver.call("content://dev.roy.applibrary.status", ...)` 传递存活 `Binder` 心跳与桌面 `PID`，管理端实时感知桌面进程存活、激活状态及是否需要重启作用域。
5. **LuckyTool Reborn / KernelSU / Shark 风格 UI 与全新自适应图标**：
   - 顶栏右上角内置 **一键重启桌面作用域（电源按钮）** 与 **关于说明（信息按钮）**。
   - 顶部大圆角 Tonal 状态主卡片 + 右下角半裁切粗线条对勾圆环水印 (`HeroCheckWatermarkView`)。
   - 完整支持 **跟随系统 / 浅色模式 / 深色模式** 以及独立的 **深色模式 OLED 纯黑 (`#000000`)** 开关。
   - 全新绘制的 iOS 资源库毛玻璃九宫格自适应桌面图标。
