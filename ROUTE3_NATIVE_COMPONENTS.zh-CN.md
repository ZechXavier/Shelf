# 路线三：优先复用 ColorOS 桌面组件

路线三不是用 Shelf 的 Activity 或普通卡片仿造桌面。扩展页须处于 ColorOS Launcher 的标准桌面会话。Shelf 持有分类、搜索结果和分组数据；原生桌面继续持有模式、导航、桌面数据库和窗口动画。0.2.0 独立预览及首页 PNG 是交互／构图讨论材料，不是原生组件实现，也不是下一版 APK 的验收依据。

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

## 与 ONEXT 将如何对照

ONEXT 在原生 `all_apps` 环境里使用原生控件，证明这是有价值的视觉及操作基准，但不证明同一个组件在标准桌面新父级中也能独立工作。Shelf 不复制该抽屉容器、不交换 `mAppsView` 或原生 controller，不把路线三没实现的部分称作更稳定。

下一步先做**一个原生图标的窄验证**，不直接接一整页：由当前已确认的 Launcher window 创建；只利用已验证的图标/文本材料或原生显示接口，不写 model、不走点击或拖动。静态继续查图标扩展的初始化、附着与分离，以及同一图标主题的资源读取。只在有独立首次 Home 证据且可恢复的实验条件下，才能验证这条候选路径的行为。验收至少要能证明取消或关闭后没有副作用，再扩展到分组和真实启动。当前没有运行验证，没有用新 APK替换老预览。
