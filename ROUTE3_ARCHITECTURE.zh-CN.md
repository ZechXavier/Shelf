# Shelf 路线三：ColorOS 标准桌面的自有内容与宿主交接

## 目标与范围

标准桌面保持当前模式。Shelf 在同一个 Launcher Activity 的宿主窗口中提供自有资源库内容，优先使用 ColorOS 字体、颜色、图标与经过验证的原生资源。分类、搜索、文件夹与页面状态由 Shelf 所有；系统桌面、导航、实际应用窗口和 Quickstep 仍由宿主所有。该设计保留原有系统抽屉对象，避免复制抽屉控制器或在运行时交换 Launcher 的应用视图字段。

当前目标只在离线工作区实现和验证。默认构建仍为无 Hook 的隔离版；`-PshelfLegacyClone` 和路线二观察工具均为历史用途。用户已授权路线三，但没有授权 Android shell、ADB、安装、重启、改桌面模式或远端发布。

## 模块与所有权

| 部分 | 持有状态 | 宿主交接 |
|---|---|---|
| 可见应用仓库 | `ComponentName + UserHandle`、标签、快照代次与错误状态 | 仅系统授予当前进程可见的 LauncherApps/activity 与 profile；受限或查询失败返回 Unknown，不伪装成完整空列表 |
| 内容模型 | 分类、排序、查询、展开文件夹以及不持 View 的滚动位置 | 一个快照作为输入，更新/删除时按稳定身份重映射；旧查询不覆盖新快照 |
| Shelf 页面 | 唯一自有 root 与可虚拟化的列表，适用系统主题与 insets | 懒创建，只有已验证可用的当前 Activity/window 和明确入口申请时附加；页面只移除自己的子 View |
| 页面会话 | 当前 window identity、入口事务、已展示内容及失效代次 | 允许已证实的状态转移；pause/overview/rotation/disable/destroy 先让 token 失效，系统原生 Home 继续 |
| 右侧输入 | 一条真实触摸序列 | 只在宿主已具备安全页面 slot 与手势交接合同后启用；CANCEL、重入与多个指针必须经故障注入；系统导航保留区始终由原生处理 |
| 应用启动与返场 | 源身份和原生请求的短生命周期证据 | 启动先通过宿主验证过的路径；原生动画找不到可靠目标时使用宿主自身回退，不伪造 ItemInfo、cookie 或动画目标 |

## 与 ONEXT 的关系

ONEXT 使用 ColorOS `all_apps` 布局并创建新的容器、store、控制器，短暂改写 Launcher 的 `mAppsView`/`mAllAppsController` 和 StateManager handlers，并为 Standard 调整加载与 scoped mode 查询。这是原生组件的实际使用参考，不证明当前固件所有异步阶段都稳定。路线三先独立拥有内容和页面，逐个验证哪些原生视觉资源、图标和点击启动适合窄调用；不把整套抽屉对象作为页面承载。来源：[原生页面源码](https://github.com/MiToverG422/ONextBox/blob/0e7eaaa9f53ad0cf92aaece54f5adf1fb23962a6/app/src/main/java/com/mi/onextbox/lsp/LauncherCategoryPanel.kt)、[入口与状态源码](https://github.com/MiToverG422/ONextBox/blob/0e7eaaa9f53ad0cf92aaece54f5adf1fb23962a6/app/src/main/java/com/mi/onextbox/lsp/LauncherCategoryPageHooker.kt)。

## 首个 Home 与页面 slot

版本 17 的录屏显示还没进入资源库时，从 Shelf 设置页就无法回桌面；具体根因尚无现场系统日志。因而初始化时不能创建页面、加载应用、改变视图层级或拦截原生事件。用户明确要求路线三，但这些代码仍需默认隔离。先在独立可恢复环境证明「未使用 Shelf 时的普通 Home」及目标窗口生命周期，再验证最小 slot 的添加/删除、正常 Home 和后台回前台。仅凭 `onResume`、进程存在、Binder 心跳或窗口焦点不足以证明 Home 画面已呈现。

本机 APK 的 `Launcher.getDragLayer()` 返回 `OplusDragLayer`，继承自 `BaseDragLayer` / `InsettableFrameLayout`。仅从类型判断满足 `FrameLayout`。已读 OEM `InsettableFrameLayout` 的 `addView` 会把宿主 `mInsets` 写入非 Insettable 子 View 的 layout margin，随后 `setInsets` 也会调整；页面再按 WindowInsets 添加同一边距可能重复。BaseDragLayer 的触摸先由宿主浮层和控制器判断，dispatch 返回值也不能证明 Shelf 收到完整流；它有自定义 child 绘制顺序。必须在独立环境核对坐标空间、布局、z-order 与首个 Home。新增 surface helper 尚未注册到模块，也没有任何默认入口；不得将它视为已经可用。

## 推进顺序

1. 纯会话与输入模型：取消、同步重入、重复回调、window 更换、native takeover 先做故障注入。
2. 独立应用仓库与搜索/分类投影：不绑系统桌面生命周期，每次快照精确区分 Unknown 和 Empty；异步回调不能跨代污染 UI。
3. 自有页面最小 UI：仅在构造函数接收数据、图标与 click callback，不主动启动应用。先用离线示例验证布局和无障碍。
4. 标准模式 slot 评估及实验入口：先确认普通 Home 无干预，再只测出现/取消/退出，无全局字段替换。
5. 系统交互：把搜索/IME、文件夹、Back、Home、Overview、应用启动和原生返场逐一验证并明确回退；独立测试机结果以前不发布安装包。

## 记录

- 2026-11-27 09:27 北京时间，用户明确选择路线三。本地 `route3-coloros` 工作树从 `route2-native-content` 已提交基线分出；原路线二有未提交的暂停 Demo 文件，留在原工作树，没有覆盖或混入新分支。
- 09:27 起实现了可见应用仓库、自有内容页、窗口会话、页面几何和独立子视图租约。页面接受最多两组明确的示例分类，按需复用列表行，搜索仍覆盖传入的全部应用。目录只反映 LauncherApps 对宿主给出的可见清单；原生图标尚未接入，点击只发业务事件。
- 下一步：先把现有目录与内容页接成不触及系统桌面的独立预览，验证数据更新与 UI 释放；再明确实验适配器的精确 `getDragLayer()` 实例校验、宿主已应用的 Insets、未提交预览的可点击／无障碍限制以及首个 Home 的独立呈现证据。View 租约本身既不识别手势，也不证明页面已呈现；不接管系统导航或 App 返回。
- 10:03–10:49 开发独立预览；10:04 左右到 10:33 会话中断，不计有效开发时间。预览只复用页面 Kotlin 文件，独立包名、不含权限、设备应用目录、宿主代码和 Xposed 入口；仅显示示例卡片。默认 APK 仍无 Hook。145 JVM、29 Python、两 APK 签名及边界检查通过，未安装或实机验证。[预览与验证](ROUTE3_PREVIEW.zh-CN.md)。
- 10:51–11:03 接通目录到页面的绑定层，按当前资料／其他可见资料投影两组，保持 `ComponentName + UserHandle`。源变化回调即废弃旧快照、排队显示空的读取状态；主线程通知合并，只有最新快照能参与点击，关闭后丢弃排队结果；失败与成功空目录分别显示。绑定不注册桌面入口、也不启动应用；样例 APK 不包含此目录层。148 JVM、29 Python 和两 APK 边界检查通过。下一步用可替换的父级适配器对 Shelf 视图挂载／失焦／撤销做故障注入（包括原生 `removeView` 抛错），然后再规划真实同窗交接。
- 11:04–11:10 把 Android 挂载逻辑的实际实现接到可模拟的视图租约：`addView` 返回后才确认租约，撤销或抛错后核对父级并清理刚尝试加入的 Shelf 视图。移除失败时停止该实例继续挂载，尝试隐藏仍属于本槽的 Shelf 子视图，保留供显式释放再次尝试；不动宿主或已被其他父级接管的视图。九项故障测试（含窗口会话组合）通过；累计 157 JVM／29 Python，默认 APK 无 Hook。下一步定义真实宿主精确 slot 证据，并把可见与可交互拆开，防止预览提前拿焦点或接收输入；不在未验证固件上注册入口。
- 11:12 起修正精确拖拽层与预览交互边界：只读绑定已附着的 `Launcher.getDragLayer()` 返回对象，后续要求 Activity/Decor、token 与父级同一；旧父级不再通过验证。根节点未提交前阻断自身触摸、按键、悬停、通用输入、后代焦点及无障碍暴露；确认交接后且翻入到位、已有布局才开放，不主动抢焦点，失焦后不复活。固件副本检查确认公开返回类型和父类链；161 JVM／32 Python 与隔离构建通过。它还不是实机的输入或呈现证据。下一轮优先为原生已处理的手势设计一次性终端验证与会话接线，不安装或抢占系统输入。
- 11:21 后提取共用末页识别器，并将路线三的原生终端申请接入会话状态机。原始触摸始终先执行，不改返回值；合格 UP 只能在已验证首次 Home 的同一窗口准备一次。布局和交接确认后才有提交机会，预览前后都核对页、模式实例及宿主导航序号。重入、异常或新触摸竞争不重放原生；撤销精确 Shelf token。新增九项组合测试，累计 170 JVM／32 Python，默认 APK 仍无 Hook。仍缺正确绑定标准模式 OEM 证据的 Android 读取适配器与实际 input 试验，后续先实现只读适配器而不安装。
- 11:31 后将末页申请接到未注册的 Android 只读适配器：当前 OEM 窗口、同一标准模式对象、原生稳定 NORMAL、无拖动／转场／浮层／IME，末页锚点与安全区域读前读后核对；拒绝嵌套横滚与小组件。模式管理器采用已存在的原生字段，避免调用会初始化单例或模式对象的 getter。保存的 OEM 固件通过 28 个公开读接口、两个私有字段与 NORMAL 的精确声明检查；173 JVM／32 Python、隔离 APK 通过。它仍不提供首次 Home 的真实呈现或手势交接证明，也不证明没有外部不抢焦点的 overlay。后续实现只操作 Shelf 的宿主协调器，统一页面准备、布局就绪、撤销与关闭。
- 夜间 01:19–08:15 会话中断，没有持续开发证据；原请求的八小时有效迭代尚未完成。
