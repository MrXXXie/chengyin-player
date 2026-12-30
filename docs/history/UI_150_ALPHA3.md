# 澄音 v1.5.0-alpha.3 · 界面改造交接报告

- 基线：`b380c1c`（`integration/m0-150`，versionCode 18）
- 开发分支：`feature/ui-150-alpha3`（独立工作树 `Chengyin-UI153`，未合并 main、未打标签、未推送）
- 版本：`1.5.0-alpha.3` / versionCode `19` / QA 包名 `dev.localaudio.player.qa.integration`（debug 签名，仅验收）
- 提交：
  - `aee65aa` feat(eq): use center scale and fade transition for console
  - `ce31010` test(m3u): sync PlaylistStore.remove signature check with M0 atomic guard
  - `0aa2541` feat(library): decouple tab identity from order and add reorder UI
  - `2aad92a` feat(appearance): make wallpaper page an independent appearance-only screen
  - `fca6b39` chore(version): bump to 1.5.0-alpha.3 (versionCode 19)
  - 文档提交：本文件与 `CHENGYIN_PROGRESS.md` 所在提交（`git log -1`）

## 1. 完成情况（UI-01~UI-15）

| 编号 | 状态 | 完成内容与证据 |
|---|---|---|
| UI-01 分类业务身份与显示顺序解耦 | [x] | 新增 `ui/LibraryTabs.kt`：稳定枚举 `LibraryTab`（`songs/folders/artists/albums/playlists/recent`），`legacyIndex` 仅用于保持旧版 `style_N`、`view_N_*` 偏好兼容；`Collection.kt` 内部所有 `tab==0..5` 改为枚举比较、`when(tab)` 和业务集合判断；`BrowseSnapshot` 也改为枚举。 |
| UI-02 分类拖动排序 | [x] | 新增 `ui/TabOrderEditor.kt`：长按任意分类标签（`combinedClickable`，`onLongClickLabel="自定义分类栏"`）打开“分类栏自定义”；上方横向分类条可左右拖动（`detectDragGestures`，56dp 步长），下方提供显式“上移/下移”按钮及自定义无障碍动作（`CustomAccessibilityAction`）；模拟器实测拖动“歌单”从第 5 位到第 3 位、再用“上移”到第 2 位并保存成功。 |
| UI-03 分类顺序持久化 | [x] | 顺序写入 `library_view` 的 `tab_order`（逗号分隔稳定 id）；`LibraryTab.parseOrder/normalizeOrder` 忽略未知/重复项、补齐缺失分类；实测保存后 `tab_order=songs,playlists,folders,artists,albums,recent`，强制停止冷启动、切换页面后保持；恢复后仍为 `songs,folders,artists,albums,playlists,recent`。 |
| UI-04 分类恢复默认 | [x] | `TabOrderDialog` 提供“恢复默认排列”（默认顺序 `DEFAULT_ORDER`，空序时禁用），保存后写回默认；实测对话框恢复默认→保存后 `tab_order` 回到默认，页面顺序与内容恢复兼容旧版。 |
| UI-05 调整后页面状态保持 | [x] | 保存顺序不修改 `tabName`、搜索词、`library_sort` 键（仍按 `legacyIndex`）、`SaveableStateProvider` 滚动键（`tab.id`）；实测选中文件夹时调整其位置后仍停留文件夹且内容正确；歌曲列表向下滚动后重排，首个可见曲目（Tree Artist / Deep Six 附近）位置不变；无播放/队列操作。 |
| UI-06 取消上下滑动动画 | [x] | `EqScreen.kt` 移除 `Dialog` 弹窗，改为应用窗口内全屏覆盖层，取消平台窗口动画/遮罩；不再出现上下滑动或窗口压暗过渡。 |
| UI-07 缩放渐显动画 | [x] | `EqScreen` 使用 `scaleIn(initialScale=0.92f, tween(240, FastOutSlowInEasing)) + fadeIn(tween(240))`；全屏内容以中心缩放展开；退出 `scaleOut(targetScale=0.94f, tween(180, FastOutSlowInEasing)) + fadeOut(tween(180))`；`AnimatedVisibility(visibleState=...)` 等待退出完成后才调用 `onDismiss()`。录屏抽帧验证（`animations/transition-metrics.txt`）：打开 48–53 帧（约 250ms）平滑过渡，全帧平均亮度 22.9→23.7，无黑屏/白屏低谷（早期 Dialog 方案曾出现 7.9 亮度低谷）；退出 45–48 帧约 200ms 平滑回到曲库。 |
| UI-08 退出及快速切换稳定 | [x] | `BackHandler` 与关闭按钮统一 `requestClose()`；`visibility.targetState` 防重复关闭；内容层之外保留底层拦截层（位于内容下方，只消费未被内容子控件处理的触摸），实测调音台打开时点击底层底栏不会切换页面；快速连点/返回关闭无重复页面；覆盖层退出后回到原曲库页面。 |
| UI-09 外观与壁纸独立二级页面 | [x] | `Appearance.kt` 将原 `AppearanceDialog` 替换为全屏 `AppearanceScreen`（由 `PlayerApp` 的 `FullScreenOverlay` 承载）：包含主题模式（跟随系统/浅色/深色）、播放页面外观（曜石黄铜/纯净极简/沉浸氛围，附专辑封面动态取色说明）、本地壁纸（选择/更换/移除、显示范围 首页/播放页/两者、裁切/适配、不透明度遮罩 10%–75%）、恢复默认外观；顶栏“应用”仅在改动时可用。实测浅色切换、沉浸氛围、恢复默认、本地壁纸选择（CyMarkTest.png）并应用成功。 |
| UI-10 清除外观页无关入口 | [x] | 已删除旧外观弹窗底部全部无关入口：底部导航、睡眠定时、曲库导入扫描、音乐资料管理、音频输出 USB DAC、调音台 EQ、诊断信号链；新页面仅保留上述外观功能。`AppearanceDialog` 及旧回调签名已移除。 |
| UI-11 其他设置功能仍可访问 | [x] | Settings 主页保持分组与入口：外观（主题/界面风格/外观与壁纸/底部导航）、播放（队列记忆/睡眠定时/调音台）、曲库与资料（导入音乐/音乐资料管理/曲库与备份工具）、输出与设备（音频输出·USB DAC/诊断·信号链）；作者 `作者：MrXXXie` 顶栏与“关于澄音”GitHub 链接保留。实测设置页、导入/资料/备份/输出/诊断/底部导航/调音台入口均仍可见且未删除。 |
| UI-12 深浅色、横屏、大字体兼容 | [x]（抽样） | 浅色主题下外观页、分类对话框、调音台可读并截图；横屏（ROTATION_90，2400×1080）设置/外观页滚动正常，调音台隐藏曲线卡与底部说明后参数区由 76px 提升到 683px 可滚动；系统 fontScale 1.3 下外观页与分类编辑弹窗无裁切、可完整操作；恢复 fontScale 1.0 与竖屏后正常。未做 TalkBack 听测与 fontScale 2.0/分屏矩阵（列入遗留）。 |
| UI-13 编译及基本软件验证 | [x] | x86_64 QA `assembleDebug` SUCCESS；arm64 QA `assembleDebug` SUCCESS；arm64 `lintDebug` **0 errors / 81 warnings / 3 hints**；15 项软件检查全 PASS（含新增 `LibraryTabsCheck`）。详见 §3。 |
| UI-14 独立 QA APK 打包 | [x] | arm64：`产出\澄音-v1.5.0-alpha.3-qa-arm64.apk`（87,135,665 B，SHA-256 `c75d6a4124493e2017fabd41838f5cecd568aa046ffb77bfaffc0ca6c1ef447c`，v2 签名验证通过）；x86_64：`产出\澄音-v1.5.0-alpha.3-qa-x86_64.apk`（87,821,599 B，SHA-256 `aca62847eecace2e0592ebe9af81c72e581e10e3cd0d97bc8b797b23c700fd11`）。均为 `dev.localaudio.player.qa.integration` / 19 / 1.5.0-alpha.3；不覆盖正式应用。 |
| UI-15 更新开发记录与 Git 提交 | [x] | 本交接报告、`CHENGYIN_PROGRESS.md` 新增 section；每项主要修改独立提交（见上）；未推送/未打标签。 |

## 2. 修改内容与涉及文件

### 2.1 分类栏自由排列
- 新增 `app/src/main/java/dev/localaudio/player/ui/LibraryTabs.kt`
- 新增 `app/src/main/java/dev/localaudio/player/ui/TabOrderEditor.kt`
- 修改 `ui/Collection.kt`：分类身份全部改为 `LibraryTab`；加载/保存 `tab_order`；长按分类进入编辑；显示排序按 `legacyIndex` 保持旧偏好；滚动/锚点键使用稳定 id。
- 修改 `ui/LibraryDisplay.kt`：显示对话框新增“分类栏自定义”入口（无常驻编辑按钮）。
- 修改 `ui/PlayerApp.kt`：底栏快捷入口/工具页跳转/曲库页状态改为 `LibraryTab`（`shortcuts: Map<MainTab, LibraryTab>`，`libraryPage` 保存稳定 id，`request: Pair<LibraryTab,String>?`）。
- 新增 `tools/LibraryTabsCheck.kt`：纯 JVM 检查稳定 id、默认兼容、持久化解析、未知/重复/缺失规范化、移动。

### 2.2 调音台动画
- 修改 `ui/EqScreen.kt`：应用窗口内全屏覆盖层 + `AnimatedVisibility` + `scaleIn/scaleOut/fadeIn/fadeOut`；关闭等待退出完成后移除；`BackHandler`；底层拦截层不抢占内容滚动/滑块/图表手势；短高度（横屏）隐藏曲线卡与底部说明，保留可滚动参数区。
- 未修改 `audio/`、`playback/`、USB 驱动或任何 DSP 默认值；打开/关闭调音台不写 `audio_fx_prefs`、不改 `usb_direct_prefs`、不改 `transport.xml`。

### 2.3 外观与壁纸
- 修改 `ui/Appearance.kt`：`AppearanceDialog`（旧混入入口）替换为 `AppearanceScreen` 独立全屏页面；保留 `Look` 持久化与 `Wallpaper`/`wallpaper()` 既有机制；新增 `AppearanceSectionHeader`/`AppearanceSegmented` 等组件。
- 修改 `ui/PlayerApp.kt`：`legacyAppearance` → `appearanceOpen`；从设置进入独立 `AppearanceScreen`。

### 2.4 其他
- 修改 `tools/M3uCheck.kt`：同步 M0 `PlaylistStore.remove(prefs, name, expected: List<Long>? = null)` 新签名（基线 b380c1c 的 M3uCheck 源码核对未同步，导致 1/268 失败；本轮仅修测试核对，未改 M3U 逻辑）。
- 修改 `app/build.gradle.kts`：versionCode 19、versionName 1.5.0-alpha.3。

## 3. 验证结果

### 3.1 编译与静态检查
- x86_64 QA（隔离副本 `cyUI153emu`，替换 ABI/JNI 库）：`assembleDebug` SUCCESS。
- arm64 QA（隔离副本 `cyUI153arm`）：`assembleDebug` SUCCESS；`lintDebug` 0 errors / 81 warnings / 3 hints（基线 alpha.2/M0 约 74–75 warnings；新增告警为正常的 Compose/Commit/配置提醒，无 error）。
- APK 校验：`aapt2 dump badging` 两个包均为 `dev.localaudio.player.qa.integration` / versionCode 19 / 1.5.0-alpha.3；`apksigner verify` v2 通过；dex 含 `LibraryTab`、`TabOrderDialog`、`AppearanceScreen`、`scaleIn`。

### 3.2 软件检查（`_work/run_ui153_checks.py`，全部 PASS）
AlbumCheck、AlbumGroupingCheck、SortingCheck、LocalMetadataCheck、CandidateCheck、M3uCheck（268）、PlaylistStoreJvmCheck（111）、MaintenanceCheck、ApplierProbe、BackupCheck（223）、PlaybackStateCheck、LibraryTabsCheck（新增）、check_audio.py、check_migration_6_7.py、server/test_metadata.py。

### 3.3 模拟器实测（`emulator-5580`，Android 14 x86_64，1080×2400，440dpi，20 首合成曲库）
- 分类栏：长按标签打开对话框；横向拖动/上移/下移；保存 `tab_order`；切换分类内容正确（歌曲→歌曲列表、文件夹→文件夹平铺）；选中分类重排后仍选中；滚动位置保持；强制停止冷启动后顺序保持；显示设置“分类栏自定义”入口；恢复默认排列；未启动播放、未改 DSP/队列。
- 调音台：从底栏/设置打开，录屏抽帧确认中心缩放+渐显，无上下滑动/黑屏低谷；关闭按钮/返回键退出并按反向动画消失；打开时点击底层底栏不穿透；内部“耳机库”列表滚动正常；横屏参数区可滚动；打开/关闭前后 `audio_fx_prefs.xml` 不存在、`usb_direct_prefs.xml` 保持 `enabled=false`、`transport.xml` 保持 `ORDER`。
- 外观与壁纸：页面只含外观项；浅色/深色/跟随系统可切换并应用；界面风格 0/1/2 可切换；本地壁纸选择、范围（首页/播放页/两者）、裁切/适配、不透明度滑块、移除壁纸、恢复默认外观均可用并写回 `appearance.xml`；横屏与 fontScale 1.3 下布局正常；作者与 GitHub 仍保留在设置/关于。
- 测试后已恢复模拟器原始 `shared_prefs`（备份还原），删除测试产生的 `appearance.xml`、`audio_fx_prefs.xml` 和壁纸临时文件；恢复 fontScale 1.0/竖屏；未动模拟器数据库。

### 3.4 证据目录
`<本地证据目录>/澄音v1.5.0-alpha.3-UI-证据\`
- `screenshots\`：`before-01-library-tabs.png`、`before-02-appearance.png`、`before-03-appearance-bottom.png`、`before-04-eq.png`；`after-01-library-tabs-default.png`、`after-02-tab-order-dialog.png`、`after-03-tab-reordered.png`、`after-04-tab-dialog-light.png`、`after-05-tab-dialog-largefont.png`、`after-06-appearance.png`、`after-07-appearance-light.png`、`after-08-appearance-landscape.png`、`after-09-appearance-largefont.png`、`after-10-appearance-wallpaper.png`、`after-11-appearance-wallpaper-bottom.png`、`after-12-eq.png`、`after-13-eq-light.png`、`after-14-eq-landscape-compact.png`
- `animations\`：`before-eq-open.mp4`、`after-eq-open.mp4`、`after-eq-close.mp4`、对应帧联系图与 `transition-metrics.txt`
- `logs\`：15 项软件检查、构建/lint 日志、`apk-info.txt`
- `testdata\`：`LibraryTabsCheck.kt`

## 4. 未完成事项与已知问题

1. TalkBack 逐焦点朗读与自定义动作听测未执行（已在对话框中提供可见“上移/下移”按钮与 `CustomAccessibilityAction`）。
2. 系统 fontScale 2.0、分屏、折叠屏/多窗口矩阵未逐一执行；已执行 fontScale 1.3、横屏、浅/深色抽样。
3. 横屏短高度下调音台隐藏“当前曲线”摘要卡和底部说明，只保留可操作参数区；如需横屏同时展示摘要卡需另做折叠/抽屉布局。
4. 分类顺序保存使用 `SharedPreferences.apply()`（与其他 UI 偏好一致）；极端立即强停可能丢失最后一次保存，已实测正常间隔下冷启动保持。
5. 调音台图表区域拖动仍是原有 EQ 增益交互（非滚动）；需在非图表区域（标题/列表/耳机库）滚动，调用方不要在图表上期望纵向滚动。
6. 未做真机本轮测试（用户要求本轮优先模拟器、不操作手机；未启动任何音乐播放）；真机/物理硬件仍沿用既有 BLOCKED 记录。
7. 未推送 GitHub、未创建标签、未合并 main；分支 `feature/ui-150-alpha3` 待主开发 Codex 审核。

## 5. 交接建议

- 审核重点：`ui/LibraryTabs.kt` 的稳定身份与旧偏好映射；`Collection.kt` 中全部 `LibraryTab` 分支；`EqScreen.kt` 的覆盖层与后台拦截/滚动；`Appearance.kt` 是否只含外观项；`PlayerApp.kt` 的请求类型与外观入口。
- 建议 Codex 合并前在最新集成树上复跑 `_work/run_ui153_checks.py`（或等价的 15 项检查），并用 x86_64 QA 在模拟器复核分类长按拖动与调音台动画。
- 版本号：本分支已从 18 升至 19 / 1.5.0-alpha.3；如主开发分支已占用 19，请在合并时按实际冲突再递增并在新构建中重新验证 APK。
