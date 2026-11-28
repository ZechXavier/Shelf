# 路线三：优先复用 ColorOS 桌面组件

路线三不是用 Shelf 的 Activity 或普通卡片仿造桌面。扩展页须处于 ColorOS Launcher 的标准桌面会话。Shelf 持有分类、搜索结果和分组数据；原生桌面继续持有模式、导航、桌面数据库和窗口动画。0.2.0 独立预览及首页 PNG 是交互／构图讨论材料，不是原生组件实现，也不是下一版 APK 的验收依据。

## 产品验收线：与标准桌面融合，不低于 ONEXT

- 图标必须来自同版本 Launcher 按**当前主题、图标形状、尺寸和资料空间**实际解析的结果；不是包默认图标、自制示例、通用位图，或仅换成 OEM 类名。对比同一应用在标准桌面和 Shelf 的表现，至少覆盖原生主题切换后的图标、对比度、标签和资料标记。某类图标效果未验证就明确标未完成，不用替代素材通过验收。
- 分组容器、文件夹素材、文字、搜索、按压反馈与展开／退出等同样以 ColorOS 标准桌面和 ONEXT 的实机观感与操作为对照。优先复用已验证的原生组件、Drawable、样式与尺寸，而不是手绘一套相近风格。Shelf 的分类、搜索、只读分组数据继续自有，不要求使用真实桌面文件夹的数据或写入系统桌面。
- 最低门槛是**在同设备、同 Launcher 版本、同主题和显示设置下，视觉与基本操作不低于 ONEXT**，并独立核对第一次 Home、末页进入、系统 Back／概览、启动和原生退回。证据缺失就是未达验收，不提前宣称更好或发布新的仿制样机。

## 17.3.12 固件静态核对

读取已保存的 Launcher `170030012` APK（SHA-256 `af89139f18857f5c9e130cd492f08dc1a3e26b131aec74490432b2c590ac972e`），比对 AAPT2 二进制布局、DEX 声明及目标方法的反编译。整类反编译存在错误，以下只采用可读方法体的证据；类存在不代表在新父级上可用。

| 对象 | 原生行为与边界 | 路线三处理 |
|---|---|---|
| `res/layout/app_icon.xml` | 根是 `OplusBubbleTextView`，`iconDisplay=0`，有双阴影和随壁纸改变文字颜色的属性。基类构造依赖 `ActivityContext` 和 `DeviceProfile`；`iconDisplay=0` 走桌面图标配置。 | 桌面末页优先研究这套图标呈现，不从 `all_apps` 借抽屉显示模式。先验证宿主 context、深浅背景文字和真实 attach/detach。 |
| `all_apps_icon` / `all_apps_icon_twoline` | 图标同族但 `iconDisplay=1`，两行版是基类 `BubbleTextView`；会使用 `DeviceProfile.allapps()`。 | 说明只复用类名并不会得到桌面行为。不能把抽屉图标的配置称作已兼容标准桌面。 |
| `BubbleTextView.setIcon(Drawable)` / `OplusBubbleTextView.setTag` | `setIcon` 先走 OEM 扩展拦截，再更新 drawable 和 badge bounds；原生 `ItemInfoWithIcon` tag 会进入额外分支。`OplusBubbleTextView.setTag` 在非抽屉时可触发 `OplusLauncherModel.checkItemInfo`。 | 首个可验证目标是仅显示真实图标与文字，不造 `ItemInfo`，不抢 OEM 标签，不写原生模型。优先复用实际图标 drawable 或经验证的样式；完整图标 View 不是默认启用项。 |
| `BubbleTextView.onTouchEvent` 和附着 | 即使还没触发 click，`ACTION_DOWN` 也可能关闭 Launcher 当前抽屉的搜索弹层、标记跨屏输入繁忙并触发预加载路径。附着和分离还进入 OEM 扩展。 | 不能只换 click listener、关闭长按就把它当安全的可触摸图标；不转发合成触摸。先沿扩展的生命周期做核对。若采用独立输入层，也须明确验证 TalkBack、焦点、按压反馈和 OEM 输入副作用。 |
| `OplusFolder` / `FolderIcon` | `OplusFolder` attach 时注册 StateManager listener，detach 时移除；可见拖放代码涉及 `FolderInfo`、Workspace 和数据库位置更新。`FolderIcon` 暴露 OEM folder/model。 | 不把完整桌面文件夹当自动分类数据的容器，不伪造桌面文件夹，也不写系统数据库。先核对原生 folder 背景 drawable、字号与 icon layout 这些布局资源能否脱离该控制器复用；折叠/展开交互由已验证的最小宿主能力决定。 |

## 单图标候选：仅显示，不把桌面交互一起移植

- `BubbleTextView` 构造时创建 OEM 扩展、读取真实 `ActivityContext`／`DeviceProfile`、接入宿主无障碍委托。桌面模式的壁纸配色函数 `e1.h(TextView)` 在所读方法体中为该 View 设置文字外观和阴影，还可能按原生偏好隐藏标签；不能据此声称注册了全局壁纸 observer，也不能假定深色实底上一定可读。
- `BubbleTextViewExtImplOplus.createExtWith` 会按机型和配置建立原生渲染链（下载、通知点、部分机型的预览／选中效果）与触摸链。attach 向当前渲染器分发回调；只有真实 `WorkspaceItemInfo` 标签才走这里的安装占位分支。detach 取消该图标的加载请求、分发渲染器清理；`OplusBubbleTextView` 另销毁图标变化动画管理器。这不是可以认定无副作用的普通 TextView 生命周期。
- `RenderManager.onInterceptSetIcon` 只有收到 `OplusFastBitmapDrawable` 才保留其类型；通用 `BitmapDrawable` 不能证明完整保留了 OEM 图标主题和渲染效果。没有证据前，不直接把现有平台 badged bitmap 称作原生桌面图标，也不借用原桌面可见图标的 View 或共享的可变 Drawable。
- 先在离线结构上区分「原生布局与视图」和「原生图标素材」。未来最小显示实验只允许一个由 OEM 桌面模板新建的 View、确切同窗、只显示标签和独立 drawable，不绑定 `ItemInfo`、不传入触摸，也不使用原生 delegate 对其执行点击／长按；清理后确认普通 Home、原生搜索、原生图标状态无变动。该实验尚无运行入口和实机证据。

可复现结构校验：`python3 -B tools/check_route3_native_icon_dex.py --aapt2 <aapt2> <Launcher.apk>`。它核对三个布局的根类与 `iconDisplay`、桌面独有的壁纸／阴影属性、构造和扩展接口的声明；不将 DEX 声明等同于运行安全。

## 真正的主题图标：来源比外层控件更重要

`BubbleTextView.applyIconAndLabel` 使用原生 `ItemInfoWithIcon.newIcon(context, flags)`。源码确认该方法可能写回 `ItemInfoWithIcon.bitmap`：缺图时设低清占位，支持归档时还经 `LauncherIcons` 重算标志。**不能为 Shelf 在真实共享模型上主动调用这个方法**。低一层的 `BitmapInfo.newIcon` 根据标志和已有蒙版选择占位、`OplusFastBitmapDrawable` 或 `ThemedIconDrawable`；`applyFlags` 会按原生 badge/归档/工作资料/分身分支再次取资源或调用包管理器。所以它不是一个纯位图克隆，也不能用手选参数或其他 profiles 的图标冒充原生结果。

本轮建立单样本接收合同：只接受从实际桌面绑定得到的完整组件＋资料身份，以及同一进程、窗口、目录、主题外观代次、显示与 density 的证据；不接受抽屉、系统默认位图、占位或未知来源。接收端只接管未发布的新产物，不保存原生 View 或 model；若解析期间代次变化、读取失败或重入，释放新产物，不碰原生对象。**采集和原生材料供给尚未接线**。下一步核对宿主现有绑定是否能供给干净、同配置的材料，不能就报「未证实」，不走伪造模型、重调工厂或换用默认图标的回退。不证明所有安装应用都已有可观察的原生桌面绑定位点。

### 标准桌面来源探针（未注册）

`Route3WorkspaceIconCoreRead` 只接收未来采集者从原生绑定取得的 View、原始标签对象与调用代次，不遍历桌面。它要求同一受核验的稳定窗口、已附着图标、`mDisplay=0`、真实 `ShortcutAndWidgetContainer` 与 `CellLayout` 仍属于当前 Workspace；同时核对标准桌面应用条目、原生已存的显式 MAIN/LAUNCHER `Intent` 与 `UserHandle`，不调用可进入 OEM 重定向的 `getTargetComponent()`。读取前后都要核对父级、Drawable、Bitmap、像素 generation 以及宿主和外观代次。

这里只复制已解析、普通无徽标无盖层的 `OplusFastBitmapDrawable` 底层 sRGB 位图，拒绝低清占位、非预期子类、灰显、带颜色滤镜、体积超限或来源变化；不执行 OEM `draw`、不改变原图 bounds、不会替换或重贴标签。结果仅是对照用的不可变基础像素，**不是完整桌面图标、动态反馈、主题对齐或实机显示证据**。当前没有可调用它的采集入口；带原生蒙版分层、主题子类或资料徽标的真正显示还需保真路径，不能靠此探针绕过验收。

### 原生静态矢量徽标候选（未接入页面）

同固件中的工作资料徽标是 Launcher 自己的矢量资源；`FastBitmapDrawable.setBadge` 会重设徽标 callback、更新边界和滤镜，所以不能在原生对象上调用或把共享徽标直接传入。新增的诊断分支只用原生绑定已经存在的底图，复制一份不可变位图与一份独立、未着色的静态矢量徽标，再构造新的 `OplusFastBitmapDrawable`，只让新对象使用 OEM 自己的徽标计算。原尺寸下必须核对底图和徽标的实际位置一致，再复验来源。动画、子层、覆盖层、位移/缩放、灰显、有状态徽标、布局偏差都拒绝。这条候选不是任意主题或工作资料均可用的证明，也没有捕捉显示帧来比对徽标颜色或实际像素；不承诺可持久交付 UI。

### 单图标并排实验的显示端（未注册）

显示端接受同一真实窗口的原生静态样本（无徽标或有经检查的静态矢量徽标），以及通过独立 Home 验证的一次性许可。无徽标来源也以独立像素和新建的同类 OEM Drawable 交付，不贴通用图标或临时徽标；两种来源都比对底图和徽标是否存在及实际位置，不支持的徽标不会静默省略。样本按原像素大小放到实验者独立确认的一块屏幕空白区域，不取代原桌面图标；复用只绘制、不开放触摸、焦点或无障碍的预览阶段，不进入交互提交。最长等待／显示窗口为 3 秒的主线程 uptime，挂载、原生窗口或外观变化、失焦和到期后只清理 Shelf 自有节点与定时任务；显示过的独立位图交由正常回收，不提前 `recycle()`。已提交的 GPU 帧不是由这个计时器验收。

### 可见行中的单图标实验供给（未注册）

`Route3LabIconSource` 可把一枚已观察的静态样本递交到已提交的目录页，交付前核对真实 window token、目录代次、组件与资料身份和独立外观证据。图标句柄带诊断有效性：以交付时的 uptime 起算，3 秒到期、授权读取失败、目录或外观不再匹配后永久无效。页面仅在确有诊断图标时每 100ms 检查，失焦强制撤除，行回收／新数据／离窗取消任务并解除 View 绑定。检查以精确持有对象为准，迟到检查不能擦掉后来绑定的图标。普通平台示例图标不参加轮询；发布过的图标仅释放所有权，不提前回收渲染线程可能持有的位图。

这是主线程排队撤销，实际可见帧可能受主线程或 RenderThread 阻塞影响；3 秒是逻辑有效期，100ms 是检查周期，不宣称硬实时消失或无残影。只允许单枚、一次交付，不能作全应用图标解析器，也不能认为重新滚到该行会自动补图。仍未取得真机运行、原生材料保真或 Home 行为证据。

### 原生绑定交接端（未注册）

保存固件里的 `Launcher.createShortcut` 调用 `Launcher.initShortcutView(BubbleTextView, WorkspaceItemInfo, ViewGroup, boolean)`；初始化不等于图标已加入格子、布局完成或屏幕已呈现。新增 `Route3WorkspaceBindRead` 只接受精确的原生方法、同一 Activity 和原始参数。它围绕未来调用方提供的原始执行观察一次，正常返回后才读现有标签和 drawable；不会反射执行此方法，也不会要求 Launcher 重新绑定。一次只存弱引用，经同一窗口和外观代次检查，至多在记录后 750ms 内取一次；实际父级、已布局、drawable 未换、组件／资料匹配是分开的条件。空参数、失败与重入不会把不确定的原生结果交给显示端。

`Route3IconComparisonRun` 现在组合一次性 Home 许可、原生绑定 relay 与限时显示端。只接受已核验的空白目标区域，大小必须与真实原图相符，且不得覆盖原图视图或系统栏／系统手势范围；不扫描桌面或猜测空格。按实际屏幕位置转到 Shelf 子视图坐标，父级裁剪或几何变换无法一致时不绘制。实验调用方须持续确认来源布局和空白区域未变，这不是通过一个矩形重建桌面占用状态的算法。

单图标实验与原生静态文件夹资源现在还会核对同一个已存在的 Decor、窗口 token、资源对象、Android `Configuration`、显示模式、密度、布局方向以及屏幕几何。观察到任一不一致、窗口不可读或同步重入，旧实验和未使用的材质实例永久失效；即使随后切回相同设置也不复活。此检查不订阅系统、不主动读取壁纸，不能捕捉两次读取之间的所有变化；ColorOS 私有主题、壁纸和图标蒙版仍由独立观测代次证明，不能凭 `Configuration` 相同补齐。

没有桌面启动／刷新强制路径。如果完成首次 Home 后没有新的合格原生绑定，实验应继续留空。当前仍缺独立观测端的注册、同窗外观代次与空位采集、外部呈现取证及设备测试。后续只在独立设备用同一应用、主题、资料与像素大小对照，分别验证徽标位置／颜色和移除后的普通 Home；不能以挂载或 `onDraw` 代替截图或真实新帧。

## 原生大文件夹静态材质（未注册）

`OplusPreviewBackground` 的静态分支按壁纸判断、设备 Taskbar 支持、主题资源和 span 选择背景；活跃样式也可能是主题图层或由 OEM 注册管理的实时模糊。`getNormalDrawable` 会修改自己的圆角／背景组件，`drawBackground` 还会用 DeviceProfile、scale 和路径改变裁剪与 bounds。因此标称 28dp 及背景色不是「当前桌面最终观感」；不能调用这条原生渲染链作为只读查询，也不能用同色静态形状替换模糊或主题分支。

先接入保存固件中可独立加载的四个 **without_smooth** 大文件夹静态 XML 资源。只接受调用方独立确认的同窗、同外观代次、同 density 的原生 2×2 静态选择。使用当前 Launcher 资源表加载自有的 `GradientDrawable` 副本并复验形状、原生颜色引用、圆角值，提供同资源表图标尺寸和内边距，不改原生 View 或背景。原始 Drawable 半透明，只有背景、实际裁剪和呈现也验证后才可用作可见 Shelf 材质。模糊、第三方主题层、平滑 OEM 路径或者未知状态不走静态回退。现在没有采集器、没有挂载这套材质，未达 ONEXT 实机对照标准。结构复验工具是 [check_route3_folder_resources.py](tools/check_route3_folder_resources.py)。

## 搜索图标与颜色入口

保存固件的 `search_container_all_apps.xml` 引用原生搜索容器及独立的 `OplusColorFilterContainerView`；搜索视图和颜色入口分别属于抽屉专用类，结构上不能因此视为可独立挂载。实际 COUI 正常搜索矢量 `coui_search_view_icon_normal` 是 20dp，引用 `couiColorSecondNeutral`。未注册的 Shelf 目录实验可在页面构造时从同一 Launcher 的 Resources／Theme 取得独立 `VectorDrawable` 副本，确认名称、大小、非状态色与搜索底板至少 3:1 的非文字对比度后放入输入框；这只复用放大镜，不复用抽屉容器或证明原生搜索底板与 IME 一致。浅色预览和目标固件其他主题可能拒绝显示该图标；不换 tint 冒充原样。当前无设备运行证据，默认模块没有安装该入口。

参考图右侧圆形图标的功能尚未由用户确认；源码里有颜色筛选类仅说明候选，不据此改变分类或增加入口。

## 与 ONEXT 将如何对照

ONEXT 在原生 `all_apps` 环境里使用原生控件，证明这是有价值的视觉及操作基准，但不证明同一个组件在标准桌面新父级中也能独立工作。Shelf 不复制该抽屉容器、不交换 `mAppsView` 或原生 controller，不把路线三没实现的部分称作更稳定。

第一个运行验证仍只针对**一个真实已解析的原生图标**，不直接接一整页。`OplusFastBitmapDrawable` 基类的 `ConstantState` 构造默认返回 `FastBitmapDrawable`，不能拿通用克隆或合成 `OplusFastBitmapDrawable(Bitmap)` 当已保真。需要验证一份由 Launcher 按当前主题解析、Shelf 独立持有的图标；不借用正在显示的桌面 View 或共享的可变 drawable，不写模型、不转发点击或拖动。只在有独立首次 Home 证据且可恢复的实验条件下验证实际挂载、退出和清理；当前没有运行验证，也不发新的近似视觉 APK。
