# 澄音进度 · 2026-12-28

**当前接续点为 1.5.0-alpha.5 / 21 整合源码。** 未生成新 APK。公开分支使用单次快照，以下短哈希指本地原始开发历史。下一步按 [新版矩阵](docs/ACCEPTANCE_155.md) 冻结整合 SHA，再在隔离副本验收。

| 原始节点 | 已有证据 | 仍不能推出 |
|---|---|---|
| alpha.2 / 18，M0 | 歌单、文件夹、M3U、备份和暂停队列恢复已有部分验收。迷你条下曲目区从 71.6% 修至特定配置 77.25% | 23 组整组签字、所有分辨率和全量迁移 |
| 12 月 28 日 alpha.3 / 19，31ef9f6、Core154 412b113 | 模拟器分类重排、调音台缩放、独立外观页。真机 17 轨 SACD 文本与目录封面、303 个 ID 与 139 条旧校正保留、360/412dp 导航 | 真实 DST、跨卷及所有版本 |
| alpha.4 / 20，938614d | K17 1.05 专用 RAW 实际开流。64 用两张 DSF 专辑和未压缩 ISO 抽样，128/256/512 用合成信号。反馈锁定且采样窗口零欠载。WAV/FLAC 44.1/16、WAV 192/32 参考 CRC 相符 | 普通 Native 和 AUTO 未认 RAW。24 位协商失败，ALAC16 无首写，WV 未入库。物理输出未测 |
| alpha.5 / 21，6822585、b4d1188，独立 QA 至 55f5124 | 按独立报告，完整双 ABI 构建、JNI 加载、23 项脚本/JVM、模拟器启动。ARM64 Lint 0 错误、85 警告、3 提示 | 未在手机安装，不能借用 alpha.4 结论。23 项脚本不同于 23 组产品验收 |
| 今日整合 73b0867 → 8a385eb → 55cd4d9 | 合入 f905ab7 的 24 位适配和 55f5124 的合成 DST 边界检查。修订独占错误处理、切歌和旧源释放，统一 WV，补 ABI 参数、AIFF 用例和许可材料 | 只完成源码和资料整理。新整合树的构建、脚本、模拟器、手机、DAC、物理输出全部未执行 |

DST 旧报告中关于起始帧前数据计数的推断已由合成用例纠正，不重复改动解析顺序。真实压缩音频仍需对照参考位流。爆音未定位，不能归因于内存大小。

## 历史日志

下列记录仅说明当时状态。当前任务、人员和版本以页首及 [路线图](ROADMAP.md) 为准。


## v1.5.0-alpha.2 · versionCode 18

本地功能分支 feature/library-150，应用代码 0ddb41a。原计划中的第二、三批界面功能提前合并，送测版统一使用 alpha.2。[独立测试计划](docs/TEST_150_ALPHA2.md) · [原开发清单](docs/PLAN_150.md)

- [x] 已写入歌单编辑、跨分类选歌、统一加入面板和工具页跳转，见 d1a5eb3 及后续整合。
- [x] 已写入音乐文件夹平铺、层级查看、最近与固定、曲库紧凑布局、字号与列数、底栏编辑和调音台入口。
- [x] ARM64 / x86_64 QA 编译。Android 14 模拟器开发期间冒烟观察到建单添加三首、文件夹列表、三列网格、底栏编辑和调音台。最终安装后可见该三首歌单。
- [ ] 23 组独立验收待执行。未在用户手机上安装本版，未进行实际播放、全量回归或硬件测量。旧版底栏配置保留，可长按底栏编辑。

## 先前基线


开发快照 v1.5.0-alpha.1（17）。[路线图](ROADMAP.md) · [验收范围](docs/INTEGRATION_150.md) · [下一阶段 23 项清单](docs/PLAN_150.md)

- [x] 合并资料匹配、音频可靠性和曲库管理代码。
- [x] 独立 ARM64 QA 包、软件回归、Android 14 模拟器页面和 Android 16 部分真机验证。各项边界见验收记录。
- [ ] alpha.2 优先验收自建歌单全流程，尤其是空单选歌、手动顺序、跨页刷新和冷启动恢复。
- [ ] alpha.3 文件夹直达与曲库首屏。
- [ ] alpha.4 字号、显示方式及底部导航。
- [ ] Beta 前完成真实专辑正例、封面跨页、备份恢复、USB 热插拔、焦点和物理同步专项。
- [ ] 签名升级兼容、独立回归及发布审批。

测试记录区分实现、编译、JVM、模拟器、真机与物理硬件。未执行的验证保持未勾选。

## v1.5.0-alpha.2 独立验收与修复（2026-12-27，独立分支 feature/integration-150）

- [x] 交接包核验（SHA256SUMS 8/8），从 `a89ada9` 建独立工作树 `Chengyin-Integration150` / `feature/integration-150`；未改 audio/playback/USB/版本号，未合并 main、未打标签、未推送。
- [x] 修复提交：`7e33c54`（底栏取消/恢复默认/commit/移除当前入口回退/曲库状态保留、按视图独立显示偏好、排序预览、删除失败提示、歌单页 M3U 统一编码）、`df4f7dd`（PlaylistStore 串行化与单次提交批量恢复、ImportOutcome 区分写入失败、M3U baseFolder、SAF 授权释放、MaintenanceApplier 同锁）。
- [x] 软件回归全部 PASS：AlbumCheck、AlbumGroupingCheck、SortingCheck、LocalMetadataCheck、CandidateCheck、M3uCheck(268)、PlaylistStoreJvmCheck(111)、MaintenanceCheck、ApplierProbe、BackupCheck(223)、PlaybackStateCheck、check_audio.py、check_migration_6_7.py、server/test_metadata.py；CoverCheck.kt 为 Android-only 夹具未运行。
- [x] arm64 QA 构建 SUCCESS（83,768,222 B，SHA-256 `35a49bdcf82153326075073f39621c286dd0a6b9abffe87b912ac92b6d769eac`），lint 0 errors / 74 warnings / 4 hints；x86_64 验证包 SHA-256 `47c7db03395035341fa38706b30e0b1565a1cc0eef9926cd50ba796dca50e708`。
- [x] 模拟器逐项验收（emulator-5580 Android 14 x86_64）：P01–P08 可执行主链路（建单/跨分类选择/去重/拖动/撤销/强停冷启动复扫 C A B/点击 A 队列当前一致/编辑不影响播放/队列保存/M3U 预览合并与导出/备份恢复撤销/移动文件哈希不变）、F01–F03 平铺/树/递归/搜索/固定/最近/批量加入、L01–L03（首屏完整行 3→8；滚动歌曲区有迷你条 71.6% 未达 75%，无迷你条 81.1%）、D01–D03（列数/字号/降列/独立视图键/48dp 抽样）、N01 全通过（取消/恢复默认/旧配置/未知/重复/截断/移除当前入口）、N02 11 入口与调音台无副作用、B01 在线查询不可用保序、B02 软件与 alpha.1↔alpha.2 数据保留。
- [x] 真机 WiFi ADB 补充验收（2026-12-27 23:23–23:30，PFEM10 Android 16 360dp，全新安装 arm64 QA）：独立歌单新建/选歌/拖动排序/重命名/删除/撤销、360dp+130% 自动降 2 列与恢复默认、底栏编辑取消、M3U 导出→真机选择器导入预览→合并去重均通过；全程未打断现场 UAC 直连（LINK20）播放，未改真实文件/曲库，已清理合成测试样本与导出临时文件，保留独立测试歌单 `QA_Real2`。
- [x] 真机有声播放与 UAC 直连补充验收（2026-12-27 23:32–23:36，用户确认“耳机已离耳且音量安全”）：`QA_Real2` 第 2 首 UAC 直连播放（源 USB、队列 3 首/index=1）、Logcat `bp=Verified`、48 kHz/16-bit 源与链路速率一致、暂停/恢复/下一首/上一首、播放中调音台保持 DSP 关/旁路且不改变 USB 路径、播放中编辑歌单不改队列/当前项/进度、强停后不自动播放；真机复现 USB 跨进程队列不重建（已知 I-11）；已恢复原播放状态备份并清理敏感临时文件/测试导出文件。
- [ ] 尚未闭环：真机 DSD64/128/256 DoP、DAC 拔插、96/192 kHz 采样率切换、系统抢焦、物理输出/延迟测量；真机在线真实专辑匹配/备份恢复；USB 跨进程队列恢复（I-11）；真实缺图专辑正例与封面跨页一致性；TalkBack/横屏/分屏/浅深主题/系统大字；第二存储卷/中文日文目录/SAF 重叠/撤销授权/离线；备份并发、预览后并发编辑、恢复中强停、写入失败 UI 注入；M3U 替换模式；新 ID 重关联动态演练；长列表拖动/置顶上移下移/下一首队列逐项；自建歌单封面；CoverCheck 仪器测试。
- [ ] Beta 结论：暂不具备直接进入 Beta 的放行条件；已完成软件/模拟器修复与回归，作为 Beta 候选待补齐真机、硬件与真实专辑证据（详见 `docs/ACCEPTANCE_REPORT-150-alpha2.md`）。

## 本地 M0 集成增量

请从 [集成验收记录](docs/M0_INTEGRATION.md) 继续。保留原独立验收口径，未变更发布版本。

## v1.5.0-alpha.3 界面改造（2026-12-28，独立分支 feature/ui-150-alpha3，基线 b380c1c）

详见交接报告 [UI_150_ALPHA3.md](docs/UI_150_ALPHA3.md)。

- [x] UI-01/02/03/04/05 分类栏自由排列：新增稳定 `LibraryTab` 枚举与 `tab_order` 持久化；长按分类打开 `TabOrderDialog`，支持横向左右拖动、可见上移/下移按钮与自定义无障碍动作、恢复默认排列；曲库显示设置提供“分类栏自定义”；选中分类、搜索、排序键（legacyIndex）、滚动位置与播放状态保持不变；默认顺序兼容旧版。提交 `0aa2541`；`tools/LibraryTabsCheck.kt` PASS。
- [x] UI-06/07/08 调音台动画：取消平台 Dialog 上下滑/遮罩，改为应用窗口内全屏覆盖层 + `scaleIn(0.92→1.0, 240ms)+fadeIn` / `scaleOut(1.0→0.94, 180ms)+fadeOut`，等待退出完成后移除，支持返回键与底层点击拦截；横屏短高度隐藏曲线卡/底部说明。录屏抽帧无黑屏低谷。提交 `aee65aa`。
- [x] UI-09/10/11 外观与壁纸独立页面：以全屏 `AppearanceScreen` 替换混入 7 个无关入口的旧 `AppearanceDialog`；仅保留主题模式、播放页面外观、本地壁纸（选择/移除、显示范围、裁切/适配、不透明度遮罩）、恢复默认外观；其他功能仍在 Settings 主页分组；作者与 GitHub 保留。提交 `2aad92a`。
- [x] UI-12 兼容性抽样：浅色/深色、横屏 2400×1080、系统 fontScale 1.3 下新页面与对话框正常；fontScale 2.0/分屏/TalkBack 听测未执行。
- [x] UI-13 编译与软件验证：x86_64/arm64 QA `assembleDebug` SUCCESS；arm64 lint 0 errors / 81 warnings / 3 hints；15 项软件检查全 PASS（M3uCheck 268、PlaylistStore 111、Backup 223、LibraryTabs 等）；提交 `ce31010` 同步 M0 `PlaylistStore.remove` 签名核对。
- [x] UI-14/15 版本与交付：versionCode 19 / 1.5.0-alpha.3（`fca6b39`）；独立 QA APK 已归档至 `产出\澄音-v1.5.0-alpha.3-qa-arm64.apk`（87,135,665 B，SHA-256 `c75d6a4124493e2017fabd41838f5cecd568aa046ffb77bfaffc0ca6c1ef447c`）与 `产出\澄音-v1.5.0-alpha.3-qa-x86_64.apk`（87,821,599 B，SHA-256 `aca62847eecace2e0592ebe9af81c72e581e10e3cd0d97bc8b797b23c700fd11`）；证据目录 `产出\澄音v1.5.0-alpha.3-UI-证据\`。未合并 main、未打标签、未推送、未操作真机、未启动播放。

## 1.5.0-alpha.4 / 20 · 938614d

从 412b113 建独立分支 feature/audio-150-alpha4。详见 [音频验收与后续计划](docs/AUDIO_150_ALPHA4.md)。

- [x] 独立 git archive 副本 ARM64 QA assembleDebug，v2 调试签名，包名 dev.localaudio.player.qa.integration，84064374 B，SHA-256 950EDC2DE6A60433EBC371E145C320905EB3F8633143BCA5CF138B35A5F94640。
- [x] tools/check_audio.py 七组通过。含 RF64 长度、ALAC 配置、DSF 两种位序、DSF/DFF 64–512、尾帧、Native 适配器与 DoP；合成输入 CRC 9F905D52。仅软件层，未覆盖 Android 平台实际解码或驱动线序。
- [x] 对照随附 SDK 校验缓冲配置范围。未测量真机延时。
- [ ] 本版模拟器、手机、USB 实际开流、物理输出和爆音复现尚未执行。不得沿用 alpha.3 的硬件通过结论。

## v1.5.0-alpha.5 / 21 · 独立源码开发

基于 07fcddf，分支 feature/audio-150-alpha5。当前交给 DOT 真机验收的仍为 alpha.4 / 20（938614d）。以下代码未构建、未运行，保留全部验收框。

- [ ] 5014555 在实际 openStream 返回、适配器第一次接受数据、播放计数推进时分别记录。按段采样读取耗时、反馈失锁、欠载、丢帧、超时、错误和削波。检查 Seek 后旧段统计清零，暂停不误报，零写入时仍能更新。事件时间为采样观察时间，不能直接认定为爆音原因。
- [ ] 468e17f 增加 AIFF 和未压缩 AIFC（NONE/twos/sowt）16/24/32 位 USB 直读。检查大小端、非零 SSND 偏移、奇数块填充、截断、压缩拒绝、精确定位、参考 CRC 与原 WAV 回归。WavPack 单独识别，未包含独立解码器。
- [ ] DOT 完成 alpha.4 证据采集后，独立副本构建 alpha.5 并跑音频检查；不得未经确认替换正在验收的版本。用同一素材对照，有复现证据再决定缓冲与驱动调整。

### alpha.5 第二批源码 · 42fa9cf

- a63cce3 新增随附 FFmpeg 的本地整数解码、DST 原始位流及离线构建路径。
- 46404db 增加相同输出规格的有序 USB PCM 提前解码及共享流切换。
- 42fa9cf 增加 DST 定位取消及构建路径处理。

### alpha.5 第三批源码 · 6822585

- 502932a 顺序及列表循环的同规格 DSD 流复用、PCM 与 DSD 各自的跨规格排空换流。预读未就绪时仍可能常规重开。
- 1b33446 libwavpack 5.9.0 独立 JNI。混合模式仅接受授权目录中唯一同名校正文件并逐块核验。
- 6822585 手动选择合并、定位刷新、DSD 等待曲间切换时继续供数。
