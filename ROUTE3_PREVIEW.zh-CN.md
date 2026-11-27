# 路线三独立内容预览 0.2.0

这只是普通应用页面，**不是桌面模块或末页滑动测试包**。独立包名 `dev.roy.shelf.preview`，不替换正式 Shelf (`dev.roy.applibrary`)，不请求权限，不声明 HOME／LSPosed／Xposed 入口。若已装此前同签名的 0.1.0 预览，可直接升级独立预览。支持 Android 15 及以上。

新版有 6 个分类、20 个示例条目，含模拟工作资料的便签和日历。卡片和应用行间距更紧凑。深浅色随预览的 Android 配置切换，使用记录的静态 COUI 参考值；系统字体、输入框和按钮仍用当前 Android 主题。预览不查询已安装应用，也不读 Launcher 主题、桌面模式或真实资料空间。点击仅弹出示例名称。

## 建议先手测

1. 滚动分类，点「影像与影音 → 查看全部」，确认卡片最多显示四个快捷图标，但展开可见包括相机在内的五个条目。再返回分类。
2. 展开「日常工具」后搜索「便签」，应同时看到普通便签与标明工作示例的便签；点击其中一个只弹出名称。键盘打开时先用系统 Back 收键盘，再返回分类或取消搜索，观察焦点是否自然。
3. 系统浅色与深色下打开预览，检查搜索提示、按钮、状态栏和卡片是否易读；也可用大字体重试。告诉我们具体哪一屏的间距、颜色或可点击区域不合适。

## 本地离线构建

```bash
./gradlew -PshelfRoute3Preview=true :route3-preview:assembleDebug
python3 tools/check_route3_preview_apk.py --aapt2 /path/to/aapt2 \
  route3-preview/build/outputs/apk/debug/route3-preview-debug.apk
```

预览只共用内容页代码，不依赖 `:app`、LauncherApps 目录、宿主挂载或宿主资源。默认构建不包含预览模块。验证重点为独立包名、版本提升、与 0.1.0 的签名连续性、唯一可启动 Activity、无权限、无 framework 入口、无本地库以及 DEX 组件边界；默认 Shelf 也继续保持无 Hook。未安装或运行 APK；主题、IME、布局和触摸没有真机结论。

独立预览即便通过，也不能代替首次 Home、末页手势、桌面挂载或原生应用返场验收。
