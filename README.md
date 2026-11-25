# Shelf

仿 iOS 资源库独立模块：把桌面最后一页左滑变成 iOS 风格的应用资源库。

本模块从 [ONEXTBox](https://github.com/MiToverG422/ONextBox)（MiToverG422，GPL-3.0，commit `0e7eaaa`）中独立抽取，仅含“仿 iOS 资源库”一个功能，不含 ONEXTBox 的其他功能。

## 功能

- 在桌面最后一页继续左滑进入资源库，应用按分类排列
- 标准模式与抽屉模式
- 分类文件夹，支持打开文件夹内应用并按时间阈值返回
- 资源库页面下拉打开应用搜索
- 设置页显示框架侧开关与桌面端 hook 状态

## 环境要求

- ColorOS 系统桌面（`com.android.launcher`）
- Root + Vector / LSPosed（libxposed API 102）
- Android 15+（minSdk 35）

## 安装

1. 安装 Release 里的 APK
2. 在 Vector / LSPosed 中启用本模块，作用域只勾选系统桌面（`com.android.launcher`），不要勾选其他应用
3. 打开 Shelf 设置页，打开“启用仿 iOS 资源库”开关
4. 在 Vector / LSPosed 里对本模块点“重启作用域”（或重启手机）
5. 设置页显示“桌面端状态：已安装”后，在桌面最后一页左滑即可进入资源库

注意：测试期间请关闭 ONEXTBox 自身的资源库开关，两个模块同时 hook 同一个桌面方法会互相干扰。

## 构建

```bash
./gradlew assembleDebug
```

需要 JDK 21 与 Android SDK（compileSdk 37）。单元测试：

```bash
./gradlew testDebugUnitTest
```

## 状态

当前版本 v1.0.3（2026-11-25），在 OPPO Find X9s Pro（PME110，天玑 9500，ColorOS 17，Vector 2.2）上实测通过。已知事项与测试计划见 [USABILITY_TEST_PLAN.md](USABILITY_TEST_PLAN.md)，构建记录见 [BUILD_NOTES.md](BUILD_NOTES.md)。

## 来源与许可

- 本模块是 ONEXTBox（GPL-3.0）的衍生作品，完整许可见 [LICENSE](LICENSE)，来源说明见 [NOTICE.md](NOTICE.md)
- 抽取过程的审计记录见 [docs/EXTRACTION_AUDIT.md](docs/EXTRACTION_AUDIT.md)，返回动画问题分析见 [docs/RETURN_BUG_ANALYSIS.md](docs/RETURN_BUG_ANALYSIS.md)
