# 路线二第一阶段：ColorOS 17.3.12 原生单实例资源库

> 历史记录，不是当前安装或启用指南。版本 15/17 的抢占式手势、回调重定向和自建播放器已退役；默认版本 18 仍隔离。当前决策见 [原生入口 ADR](ROUTE2_NATIVE_ENTRY_DECISION.zh-CN.md) 和 [架构台账](ROUTE2_ARCHITECTURE.zh-CN.md)。

**决策：**用 ColorOS 的分类内容作为资源库入口，保留原生应用图标、资料策略、搜索和文件夹，不再制造第二个 All Apps 容器或控制器。当前是隔离开发原型，未安装新包、未启动新的 Hook，也未证明真实转场已经流畅。

**目标宿主：**实机通过包管理器确认 `com.android.launcher 17.3.12 (170030012)`，单一 APK，7 个 DEX；系统 APK 与本地研究副本 SHA-256 一致：`af89139f18857f5c9e130cd492f08dc1a3e26b131aec74490432b2c590ac972e`。机上 Shelf 仍是 `1.5.0-interaction-debug.1 (13)`。研究副本和反编译输出均在本机，未纳入项目，也不随模块分发。已核对 APK 的静态逻辑，用户当前选择的桌面模式及工作资料状态没有读到；下面没有据此假定当前配置。

## 宿主合同与直接影响

| 证据：方法级核查 | 设计决策 |
|---|---|
| `Launcher.setupViews` 从布局取得 `apps_view`，原生 `bindAllApplications` 写它自己的 store；`BaseAllAppsContainerView` 内部创建 store 和 holders。`rebindAdapters` 会解绑旧 RV、替换内部布局、建立绑定、注册图标容器。 | Activity、container、controller、store 一次捕获，以引用身份验证；内部 RV 可能合法重建，发布新 holder 代次，旧位置和动画目标作废。模块不接管 `setApps`、不换 Activity 字段、不复制图标容器，不在手势临界帧 `rebindAdapters(true)`。 |
| `getAppsForCategory/getCategoryRecyclerView` 用 holder **2**；分类绑定在 pager **第 1 页**（从 0 计数）。启用工作分页时，holder 1 接工作列表，holder 2 的 RecyclerView 被置空。`FeatureOption.isNeedShowDrawerCategory` 还排除受管资料模式。`updateCategoryTabVisibility` 只改变已有列表的可见性。 | `EntryOrigin = NativeDrawer | Library`，只对明确的 Library 事务选择实际已绑定的分类页；不从页码或 `ALL_APPS` 推定来源。工作页已占用或宿主分类功能不可用时原生放行。不能通过强开全局 feature 或关掉工作分页“修复”。 |
| `LauncherAllAppsContainerView` 接受原生触摸需要真实 `ALL_APPS`；`OplusLauncherAllAppsContainerView.setSearchResults` 的非空查询在非 `ALL_APPS` 状态返回。搜索结果用 holder 3，动画用 holder 4；公开 `onSearchBarClick` 可能选择本地、全局等原生路径。 | 输入框、IME、查询完成与列表展示分别观测。复用原生完整入口，保留用户搜索策略；只承诺已经在该模式验证的行为。搜索/颜色/文件夹展开期间，不以 `grid.alpha` 判断网格故障。 |
| `StateManager.goToState` 在标准／简易模式通常拒绝 `NORMAL → ALL_APPS`（有返回场景例外）；`StateManagerInjector.injectReapplyState` 在非抽屉模式可能把 `ALL_APPS` 送回 `NORMAL`。搜索动画和颜色初始化也各自检查 drawer mode。 | **抽屉模式是第一个候选实验条件；标准模式是单独的可行性门槛。** 不改用户设置，不把全局 mode 伪装成抽屉。若标准模式没有足够窄的完整入口，明确该模式当前不支持，并另评估仅内容层的替代方案。 |
| `StateManager.createAnimationToNewWorkspace(target,config)` 创建 user-controlled playback，收集原生 handlers 写入同一动画，start/cancel/end 由原生 listener 管理；`OplusAllAppsTransitionController.setProgress` 等还管纵轴、透明度、背景、搜索/颜色以及端点可见性。 | 一次交互只允许一个宿主动画事务，末帧不再补一次 `goToState/reapply`。playback 能创建不等于横滑成立；横向通道、原生纵向位移、背景和取消后的状态恢复必须各有唯一写入者，实测前门槛保持关闭。 |
| `Launcher.onNewIntent` 同一次 HOME 流程可先调用分类文件夹关闭，再由携带同一 Intent 的 `Runnable` 执行后续 `goToState(NORMAL)`。`Runnable` 可立即执行，也可延迟；真实引用还显示 `closeQuitAllApp` 也被拖拽、加应用等非 Home 路径调用。 | 不拦所有 `closeQuitAllApp` 或 `NORMAL`。只考虑已通过原生来源判断、对应本次 Library、窗口和文件夹代次的 HOME 请求；请求身份要能跨 Runnable。只处理本次的收起意图，下一次 Home、概览、快速切换、未知来源仍然原生。模块不得绕过宿主原有安全或资料检查。 |
| DEX 引用显示应用关闭目标函数存在来自 `QuickstepTransitionManager.findLauncherView`、`FloatingSurfaceView.updateIconLocation` 与手势处理器的不同调用路径。旧代码假设的 `com.android.quickstep.r3` 在本版本实际是 Back 动画更新监听器。 | 按真实 owner、参数、返回值和调用语境探测，不凭可加载的混淆类名判定。优先保留系统图标查找和动画回退；待实测证明某一路未找到正确目标再加最窄适配。 |

## 第一阶段原型

- 第一阶段的 `Route2Coordinator`、`Route2Capabilities` 和 `Route2EntryGate` 是独立原型，未接入原生入口。现在已删除，窗口代次和内容归属由实际接线的窗口会话、原生对象身份和分类页租约分别证明，原生请求则由被动实验链验证，见 [路线二架构台账](ROUTE2_ARCHITECTURE.zh-CN.md)。
- `Route2ContentProbe`：仅供只读观察构建调用的 UI 线程适配器，读 native getter / 当前页 / 分类 RV 的 adapter、挂载和布局状态，不改 tab、可见性、偏好或应用数据。只能在确认旧克隆路径完全未启用的基线上绑定，否则不能证明捕获的是原始 surface。观察构建以编译开关 `-PshelfRoute2Probe=true` 精确选择入口：版本 14 只装只读观察器，失败也不回落到旧克隆。仅从 Launcher resume 与原生状态完成回调取得窗口，在手动录制期间异步采样；不接管输入、不改写状态、不创建或绑定第二个抽屉。观察模式内没有可滑入的 Shelf 资源库。控制核心及可写 adapter 目前均未接入运行路径。
- Home 因果模型：独立于应用启动 token，以窗口、请求身份和文件夹代次关联 `NORMAL` 请求；自然动画完成与目的地决策分开。窄适配器仍需实机验证，不能将静态调用关系当作实际同因的证明。

### 可选的只读基线观察

观察 APK 使用同包名并替代旧模块代码；只有用户自愿更新并使桌面进程加载此版本后才生效。观察期间没有 Shelf 末页功能，也不要求改变当前桌面模式。启用模块诊断，在设置中点「路线二原生观察 · 开始 / 导出」，返回桌面，按当前原生使用方式操作一次（没有抽屉就不用打开），再回设置停止并导出。不要先重启桌面。`R2_NATIVE_CONTENT` 中 value=1 resume／2 状态完成后／3 开始录制，aux 是当前页，flags 低两位为 1 抽屉、2 标准、0 其它；4 三个宿主对象保持身份、8 工作分页、16 分类允许、32 分类 recycler 已绑定、64 已挂载布局、128 搜索态、256 颜色态。`R2_PROBE_UNAVAILABLE` value=1 版本不符，2 绑定或采样失败，3 查询异常。不记录用户资料名称、应用列表、查询词、截图或图标。没有采样事件时不能判断支持或不支持。

## 功能原型 `1.5.0-route2-entry.1`

本轮已把只读观察扩展成隔离的功能入口，编译开关 `-PshelfRoute2Library=true` 生成版本 15。它只在当前桌面版本 `17.3.12` 上安装路线二入口，旧版克隆 Hook 与观察入口互斥。

- 标准模式模型准备调用原生 `OplusStandardLoaderResults` 的原有预绑定阶段，沿原生 `CategoryMoveHelper` 和 `s2.l` 投影应用分类。它没有创建第二份 store，也没有在 UI 线程枚举应用。
- 每个 Activity 捕获原始 container/controller/store，只有分类 holder 已绑定、数据非空、列表完成布局、工作资料未占第二页、搜索/颜色/原生浮层关闭时才允许尝试进入。
- 右滑候选经过末页、页已稳定、系统手势保留区、桌面拖动、原生横向可滚动子内容和宿主对象代次检查。未通过时原生收到完整事件。
- 方向确认后先创建同一份宿主 user-controlled playback 并只 seek 其预览进度，成功后才向原生输入发一次 CANCEL。提交时才 dispatch 原生 start 并 start 这份 playback。没有新的 `goToState`、`reapply`、裸 `AnimatorSet` 或逐帧改宿主 progress。
- 取消只对本次仍拥有的 playback 执行一次受控 reset，并检查原状态、播放器分数和原生可见性。如果无法证明恢复，结果为 `Uncertain`，本窗口停止接管，后续手势原生放行。
- 目前不接系统白条、Home、概览、应用返场、搜索、颜色或文件夹关闭。文件夹和应用返回仍由 ColorOS 原生路径决定。资源库页面的“右滑”实际上驱动宿主的原生 All Apps 转场，分类页在 commit 后通过原生 page 1 选择，暂不承诺独立的 iOS 横向视觉。

这版的功能范围很窄，目的在于验证单一原生 surface 和单一 playback 是否能稳定承载入口。它不等于已经修复旧版所有问题，也不代表标准模式下原生 `ALL_APPS` 的每条 OEM 分支都能接受这条路径。首次真机测试应优先观察能否进入、取消能否回桌面、普通抽屉是否仍可用。出现空白、异常回桌面或原生状态不确定时立即停用模块，导出交互日志。

## 故障修复 `1.5.0-route2-entry.3`

首个功能原型的 Activity `onPause` 路径会无条件调用播放器 `abort()`。而播放器在原生 `dispatchOnStart` / `start()` 之后已属于 StateManager/Quickstep，Shelf 此时调用 `AnimationState.reset()` 会递归产生原生 cancel/end 回调，可能打断 Home/概览接管，让 StateManager 停留在不完整转场。本次把所有提交后暂停、超时或异常路径改为释放 Shelf 的观察权，不再重置已开始的原生播放；由宿主拥有后续取消或完成。预提交仍只取消本次匹配的播放器并要求严格证明回到源状态。

作用域心跳另在 Launcher `onResume` 补充绑定 Activity 的应用 Context，覆盖模块注入时 Application 已完成 `onCreate` 的情况。底部再保留 48dp 的系统手势保护区，以免 ColorOS 某些布局回报零 inset 时 Shelf 认领白条流。**这只是额外防护，不是已确认的白条根因。** 此修复包仍需短测白条 Home、概览、普通 All Apps 与入口取消。当前没有新的手机诊断或重现日志来确认原故障唯一根因，因而将 StateManager 所有权冲突视为强源码风险和本次修复目标，而不是已完成实机因果证明。

## 下一步验证顺序与退出条件

1. **独立实验入口先只观察。** 已实现互斥的观察构建；真机验证仍待进行。 同一桌面进程中旧克隆与路线二观察／实验入口必须互斥；对正常抽屉记录首次可用的原生 controller/store/container 身份与内容绑定。绑定/权限/宿主版本不明则不开始操作。禁止将测试用代理残留在生产路径。
2. **证明内容来源而非加布局。** 首先证明分类 holder 正确绑定、按来源选择分类页、退出后恢复用户原来的入口/默认页，原生个人/工作抽屉和主题保持可用。不同模式分别判定，不强切系统设置，也不修改原生默认分类页偏好。
3. **证明有取消的右侧转场。** 用一份原生 playback 试滑入、取消、快速反向和退出；观察是否还叠加系统纵向位移、背景泄漏或末帧第二次提交。无法划分属性所有权则停在原型，不靠逐帧重置属性。
4. **证明 Home 与返场三条闭环。** 文件夹内一次前台 HOME 沿原卡收起，第二次 HOME 到桌面；长划概览／快速切换继续由系统决定；从网格／搜索／文件夹启动应用，返回目标按稳定身份和实际可见 view 校验。无可靠目标时用原生回退。
5. **回归再放行。** 冷/热进入，连续取消，页面滚动，搜索与 IME，颜色，角标／应用增删，旋转，停用，工作资料；对照已有 FrameTimeline 测进出末帧及返场重绑。不以 JVM 测试数或编译成功作为真机放行依据。

## 证据限制

JADX 全量还原及尝试全量资源解析遇到反编译错误／内存限制，后改用定向还原、原始 DEX 方法引用和 AAPT2 XML 检查。`CategoryFolderManager.showCategoryAnimation` 的巨大方法未可靠还原；反编译占位的 `throw` 不是设备运行时结论。实现前需确认关键回调的动态时序、设备实际模式及运行时对象。研究材料不可作为系统 APK 的源码分发。
