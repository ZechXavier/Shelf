# 路线三独立内容预览

这是普通应用页面的原型，**不是桌面模块或末页滑动测试包**。包名 `dev.roy.shelf.preview` 与 Shelf (`dev.roy.applibrary`) 不同，不覆盖原应用，不请求权限，不声明 HOME/LSPosed/Xposed 入口，也不依赖其安装或启用。只包含两个示例分类、示例图标和标签；点击只显示名称提示，不枚举或启动实际应用，不读桌面模式数据。

## 预览可验证的内容

- 分类总览 →「查看全部」→ 返回分类；卡片仅展示前四个示例图标。
- 输入「相机」或「音乐」搜索，再取消；清空后检查结果与焦点。系统 Back 优先关闭当前页面的搜索/分类状态，离开预览后仍由 Android 管理。
- 跟随设备主题字体、配色和原生控件外观。预览窗口自行应用安全边距；内容页选择 `ParentManaged`，不叠加相同的 Insets。它不证明 ColorOS 拖拽层也适用同样的窗口边距。

## 本地离线构建

```bash
./gradlew -PshelfRoute3Preview=true :route3-preview:assembleDebug
python3 tools/check_route3_preview_apk.py --aapt2 /path/to/aapt2 \
  route3-preview/build/outputs/apk/debug/route3-preview-debug.apk
```

预览项目显式依赖路线三页面的同源 Kotlin 文件，不依赖 `:app`、其 schema、LauncherApps 目录、宿主挂载或资源；默认构建不包含该项目。本次对签名、独立包名、唯一可启动 Activity、无权限、无 framework 入口、无本地库与 DEX 组件边界做了产物检查。同时默认 Shelf 保持无 Hook；145 项 JVM 与 29 项 Python 测试通过。没有安装或运行任何 APK，主题、IME、布局和触摸的实际画面未验证。

下一步把宿主允许访问的应用快照接到同页面的独立投影，并覆盖包变化、资料空间及中断时的释放。独立预览即便通过，也不能代替首次 Home、真实末页输入、宿主 slot 或原生应用返场验收。
