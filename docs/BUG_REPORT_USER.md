# 用户报的适配 bug（2026-11-25）

来源：用户在“先只做仿 iOS 资源库”后发来两张截图 + 口述。已转交给依赖审计员并入 EXTRACTION_AUDIT.md“已知适配 bug”一节追根因。

## 现象（用户原话）

在资源库界面打开应用，再返回桌面的时候，画面会卡一下。

用户补充：除了这个，八成还有其他的 bug，都好好查查。

## 截图证据

- 正常态：`~/workspace/user/files/2344_0_xhcq.jpg`
  顶部“搜索应用”搜索栏 + 彩色圆点按钮；分类文件夹两列排列：社交通讯、工具、拍摄美化、影音娱乐、购物与美食、游戏……画面干净，无重叠。
- 故障态：`~/workspace/user/files/2343_1_5im2.jpg`
  返回桌面过渡中抓到的画面：分类文件夹互相重叠错位（拍摄美化/影音娱乐两组上下叠在一起）、分类名文字重叠错位（“社交”与“工具”一行的字被截断/叠字）、壁纸（雪山）直接透出来、“问小布”胶囊压在分类文件夹上、部分图标疑似双份偏移。像是返回过渡动画那一帧，旧面板没收干净、新面板又贴上来了。

## 待查方向（审计时追，不先下结论）

1. 从应用返回的链路：`LauncherCategoryPageHooker` 里的 retainAppReturn / retainExpandedFolder / home transition / StateManager / app-close caller deoptimization（`ModernHookRuntime.requireModule().deoptimize` 那几处）、Category app return animation。
2. `LauncherCategoryPageRules.retainAppReturn`、`retainExpandedFolder` 的判定条件是否漏了返回场景（文件夹展开态返回、搜索态返回、抽屉模式返回）。
3. 返回时面板状态重建是否异步/竞态：`LauncherCategoryPanel` 内容刷新、`LauncherCategoryStateReapply`、`notifyCategoryPageUpdate` / `syncCategoryPageFingerprintAfterFolderReorder` 的触发时机。
4. 同类扫一遍：进入/退出手势抢占、文件夹展开后返回、搜索框 + 输入法、壁纸模糊（`LauncherCategoryTopBlur`）、抽屉模式 vs 标准模式差异。
5. 上游自认状态：该功能在 ONEXTBox 里标注“仿 IOS 资源库（实验性）……此功能目前尚未完善”，先把上游 README/Issues 里提过的已知问题也对一遍。

## 处理原则

- 抽出来的独立模块里，能修的 bug 随模块一起修，不要原样把 bug 也抽出来。
- 每个疑点都要有真机复现/验证方法才算查完，不凭代码猜测结案。
- 修完后由用户在 PME110（Find X9s Pro，ColorOS 17）上实测验收。
