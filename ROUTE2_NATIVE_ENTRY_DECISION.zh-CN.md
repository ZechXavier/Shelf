# ADR：放弃 Shelf 自建 playback；先验证抽屉模式的原生终端请求

状态：**路线二仍隔离。** 本 ADR 选定的是下一步实验，不是安装包的功能或真机结果。

## 真实 ColorOS 17.3.12 的边界

目标 APK `af89139f18857f5c9e130cd492f08dc1a3e26b131aec74490432b2c590ac972e`。只分析本地副本。

| 接入口 | 结论和理由 |
|---|---|
| `com.android.launcher.Launcher.showAllAppsFromIntent(boolean)` | **不能在标准模式使用。** 实际调用 `LauncherModeUtil.switchLauncherModeWithoutNotify(..., Drawer, ...)`，涉及停止 loader、重置数据加载、切换布局数据来源和真实模式。已在 Drawer 的分支会委托 Quickstep；Quickstep 又关闭系统窗口，基类关闭浮层，不是期望的窄请求。参考 `Launcher` 7603–7612、`LauncherModeUtil` 374–406、`LauncherModeManager` 685–703 和 `fc.b`。 |
| `StateManager.goToState(BaseState, boolean)` | 是原生打开抽屉路径的内部调用。仅考虑**宿主本来处于稳定 Drawer 模式**的候选；在 Standard/Simple 的拒绝判断之前已有改动序列与目标字段的副作用，不能当只读探针。在模式例外中借 `isBackHome` 或 Overview 也不是末页入口。参考 `StateManager` 776–882、`StateManagerInjector` 397–408。 |
| OEM `OplusPortraitStatesTouchController` | 原生使用固定纵轴及完整触摸序列。普通 NORMAL 只有 Drawer 会把该方向映射到 ALL_APPS，Standard DOWN 通常拒绝。返回 `true` 只证明消费/识别触摸，不证明原生 drawer 展开。这不支持复制控制器、变换坐标、补发 MOVE/UP 或接管系统白条。参考 `OplusPortraitStatesTouchController` 175–183、408–449 和 `AbstractStateChangeTouchController` 355–480。 |
| `switchToTab(1)` / `SHOW_WORK_APPS` | 分页 setter 不是打开或成功证明。第二页可能是工作空间，对它编造分类来源会破坏资料边界。原生还有默认页 snap 和延迟可见性，不将选页和打开异步拼成“原子接口”。 |

结论：**当前没有核实到保留标准模式的合法打开合同。故目前 Standard/Simple 不能参与功能实验、更不能上线；不动用户桌面模式。** 仍可研究新的原生合同或同一数据源的其它设计，但不能假定一个 flag 能解决。

## 候选实验的明确定义

1. 前置唯一条件：独立环境已有同版本默认 Launcher 在运行，Home 正常呈现、聚焦，记录测试进程代次。默认隔离包不应能激活实验。
2. 观察真实 Activity 的原始触摸完整流，**DOWN/MOVE/UP/CANCEL 均交 OEM**；不打断系统手势，不重复 `proceed`，不转发伪造事件。只对已确认末页、轴向明确、非系统保留区的真实序列在原生终端返回后尝试。来源、触点、窗口、workspace 或模式变了就丢弃。
3. 只在现有 Drawer、非切换模式、NORMAL 稳定且无 user-controlled animation、无搜索/IME/悬浮层/工作区加载时发一次 OEM 请求。当前未注册的 Android 端口仅在显式授权的测试窗口接受真实单指触屏，要求当前页与下一页一致、OEM 滚动位置等于当前页锚点、有效末页 ID；从工作区几何排除强制系统手势/insets，保守避开 Widget 及可横滚子树。它不修改 MotionEvent、不读逐帧宿主状态。第一阶段验证 **打开 OEM 默认抽屉页面**，不选类别、不建立 Shelf 分类租约、不实现跟手；已实现的状态验证仍不能替代实机呈现。
4. 只允许原生自己创建、启动、取消和结束播放。具体使用 `StateManager.goToState(BaseState, boolean, long, Animator.AnimatorListener)`，目标 `ALL_APPS`、原生动画、延迟 `0L`。已从 `StateManager` 439–456 确认监听器加入这次生成的 AnimatorSet；跟踪同一监听器收到的同一 AnimatorSet 的 start→end，排除 cancel，并读取 `getSequenceId()` 拒绝被新 `goToState` 抢占的完成。结束后在主线程下一次观察检查同窗口、稳定、展开和原生容器几何可见。没有 start、`onAnimationEnd(null)`、序号更换或其它身份未知都不算成功；实际呈现仍须独立实机取证。OEM failure 可能在 build/register 前后部分改变宿主，**直接停止我们的写入，禁止调用第二次 `goToState`、`reapplyState` 或本模块 reset**。
5. 输出四类：未请求／请求已提交未证实／观察到原生默认抽屉呈现／失败或不确定。最后一类不自动重试、不改为成功。原生 Back/Home 自行处理；Shelf 保留模式和首选页。正常展开稳定且资料策略可证后，再单独验证「能否借用现有分类」的下一阶段。

这不是用缩小首发矩阵粉饰完整目标。它首先解开「末页输入」「原生打开」「分类显示」「系统返回」的多个合同；一个合同有失败可能，不应通过修改多个全局状态来同步补偿。
