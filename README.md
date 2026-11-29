# Shelf v2.1.0

ColorOS 17 仿 iOS 资源库独立模块（基于 Modern Xposed API 102，作用域仅 `com.android.launcher`）。

## v2.1.0 核心架构：100% ONEXT 原生体验基线 + 6 项底层确定性根因修复

以 ONEXT 原版（`MiToverG422/ONEXTBox` commit `0e7eaaa`）的完整原生链路为基线——100% 保留原生 `OplusLauncherAllAppsContainerView`、`AnimatorPlaybackController` 跟手阻尼与全屏壁纸毛玻璃合成、原生 `CategoryMoveHelper` 数据库分类与已解析主题图标、原生 `COUISearchBar` 搜索与色盘过滤、长按拖拽分类卡片排序、以及原生 `CategoryFolder` 展开/收起动画——并在此基础上精准修复了原版存在的 6 个底层缺陷：

1. **子文件夹动态回退时间阈值 (`0s ~ 15s` 可调，默认 `5s`)**：
   - **阈值内返回**：保持子文件夹展开，退出动画精准飞回子文件夹内部对应的应用图标。
   - **超时后返回**：在退出动画第 0 帧前同步收起并清理子文件夹，将 `getFirstMatchForAppClose` 目标平滑重定向至外层 $2\times2$ 分类文件夹卡片对应的象限子槽位，彻底消除图标悬停卡死。
2. **锁定 `OplusAllAppsTransitionController` 纵向位移为 `0px` + 保持返回时 `progress = 0f` 全屏壁纸模糊**：
   - 解决了应用返回时 `mTranslateAppsView` 产生纵向 `mShiftRange` 偏移导致飞回的图标向下错位半格（`2450.jpg`）以及返回途中全屏壁纸模糊丢失（`2449.jpg`）的问题。
3. **子文件夹展开态与底层分类网格严格互斥**：
   - 当子文件夹保持展开时，底层两列分类卡片 `CategoryRecyclerView` 与搜索栏严格保持 `alpha = 0f` 隐藏，杜绝子文件夹与底层分类卡片叠罗汉（`2442.jpg`）。
4. **子文件夹内上滑底部小白条触发向心缩放关闭**：
   - 拦截 `CategoryFolder.closeQuitAllApp` 瀑布下坠动画（`2451.jpg`），统一重定向为 `folder.close(true)` 向心缩放回外层 $2\times2$ 分类卡片。
5. **双控制器隔离 + 单向 `AllAppsStore` 同步**：
   - 资源库激活期间严格屏蔽原生 `drawerController` 抢占，且仅允许 `drawerStore -> panel.store` 单向同步，彻底根治跳出自带空白应用抽屉（`2438.jpg`）。
6. **主界面全局下拉直接搜索 + 闲置左滑零回弹 + LuckyTool Reborn / KernelSU 规范管理界面**：
   - 资源库主界面任意位置下拉 `52dp` 即刻呼出搜索与键盘；移除 `canClaimSwipe` 400ms 长按误杀并在 `ACTION_DOWN` 预热面板，解决闲置后左滑多次回弹；管理界面支持状态栏安全避让、右上角一键重启桌面作用域、实时 Binder 心跳生效检测、浅色/深色/OLED 纯黑模式。
