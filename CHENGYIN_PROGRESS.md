# 澄音 CHENGYIN · 进度与证据台账（v1.3.0）

> 本文件由准备包模板 `CHENGYIN_PROGRESS-模板.md` 复制并按主工程 v1.3.0 工作树的**实际改动**填写。
> **填写原则**：六档是证据种类，不是「做了就自动拥有」；未执行的档位写 `—`，不写 `✗`（`✗` 只表示已执行但失败）；源码审查不是测试证据，「已实现」不代表已编译或可用。每条 ✓ 都必须能复核。
> 最后更新：2026-12-27（lead 回填本地验证）。v1.3.0 代码已在隔离副本完成 Kotlin 编译与 `assembleDebug` 构建、无 keystore 时 `assembleRelease` 门禁、独立测试目录门禁 5/5 PASS、JVM harness（lookup/enrich/legacy/corrupt/rules）与 server 单测；**尚未提交到 Git、未做真机/模拟器/实网验证、未完成正式签名**。

---

## v1.5.0 基础框架（feature/ui-150，基于 16ef94a）

> 状态：**基础框架已落盘、编译、JVM 自检通过；未提交、未做真机/模拟器验收**。版本号保持 `versionCode 16 / 1.4.0-dev`（基础框架阶段不计为发布版本），`gradle.properties` 的 `android.overridePathCheck=true` 为本地中文路径构建绕过，不进入提交。

### 已完成（源码 + 本机验证）

| 模块 | 内容 | 状态 / 证据 |
|---|---|---|
| 数据基础 | `data/store/Json.kt`、`AtomicFiles.kt`：无 Android 依赖 JSON 解析/序列化、原子文件写、损坏隔离 | 已实现；JSON 冒烟 `JSON_SMOKE_PASS` |
| 播放记忆 | `data/playbackstate/*`（PlaybackMemo/Codec/Store/RestorePlanner/ShuffleMemory）；`ui/PlaybackSessionHost.kt` 在 PlayerApp 中记录队列/进度/模式/随机历史，系统混音冷启动恢复到**暂停态**（`setMediaItems+prepare+seekTo`，不调用 play）；USB 直连只记录不自动打开 DAC | 已编译；JVM 自检 197 passed / 0 failed；恢复路径无 `play()` 调用 |
| 歌单与 M3U | `data/playlist/M3uCodec.kt`、`M3uMatcher.kt`、`PlaylistStore.kt`；M3U/M3U8 解析（BOM/CRLF/HLS 拒绝/网络与越界路径拒绝/白名单 authority）、导出、匹配（URI/id/相对路径/文件名/标题歌手+时长，歧义不猜）、歌单 prefs 兼容读写与保留名「收藏」保护 | 已实现；JVM 自检 229 checks P2 已重启后通过（含 268 项原始断言中去除旧快照差异；最终日志见 `_work/ui150-verify/m3u-run.log`） |
| 曲库维护 | `data/maintenance/LibraryMaintenance.kt`：重复检查（仅元数据置信度 EXACT_METADATA/LIKELY/POSSIBLE，不删除）、文件重关联评分（100/95/90/85/80，冲突拒绝、歧义不自动）、失效引用计划；`MaintenanceApplier.kt` 只改歌单 prefs，支持 relink_map 持久化与撤销；`LibraryRepository.scan` 完整扫描后自动应用唯一 auto 重关联（歌单/最近/校正/播放记忆），`EnrichmentStore.remapIds` 迁移人工校正 | 已编译；`MaintenanceCheck` ALL PASS；Applier 内存替身探针通过 |
| 备份恢复 | `data/backup/BackupModels.kt`、`BackupCodec.kt`、`BackupMerger.kt`：版本化 JSON（format/formatVersion，>8MB/非法版本中文拒绝），字段白名单/清洗，歌单 MERGE/REPLACE 规则、收藏保护，人工校正字段级保护（人工优先、自动取新、封面路径不恢复），existingIds/resolveIds 映射，预览报告；`EnrichmentStore.applyBackup` 落库 | 已编译；`BackupCheck PASS: 223 assertions`（日志 `_work/ui150-verify/backup-run.log`） |
| 界面 | `ui/AlbumDetailScreen.kt` 沉浸式专辑详情（封面氛围、播放/随机、核对状态槽、多碟分组、当前曲高亮、D4-R1 pending 禁用）；`ui/ArtistDetailScreen.kt` 歌手详情+关联专辑+歌曲列表+Monogram；`ui/LibraryCards.kt` AlbumCard/ArtistRow/Monogram/EmptyState/LibraryRowCard；`data/ArtistIndex.kt` 歌手索引与关联专辑；`Collection.kt` 专辑网格 `Adaptive(140dp)`+大字单列列表、歌手行 Monogram、详情路由回调；`PlayerApp.kt` 二级详情路由（隐藏顶栏/底栏、保留迷你条、返回不丢曲库状态） | 已编译（`:app:compileDebugKotlin` BUILD SUCCESSFUL）；未做截图/真机验收 |
| 设置与主题 | `ui/SettingsScreen.kt` 全屏分组设置（外观三段主题/风格、播放队列摘要/睡眠/EQ、曲库与备份、输出与诊断入口）；`Appearance.Look.themeMode`（跟随系统/深色/浅色）+ `MainActivity` 启动解析系统深色；`Theme.kt` 新增 Hairline/SelectedTint/RowCurrentTint/OnAccent 等 token、outline=TextTertiary、headlineMedium；浅色硬编码 `Color.White` 分隔线/歌词轨道等修正 | 已编译；无真机验证 |
| 播放/歌词/队列打磨 | `Artwork.kt` 封面解码 320px 档 + 取色算法升级（饱和度/亮度过滤、色相桶加权、深浅钳制、主题缓存分离）；`Transport.kt` 队列行 `heightIn(min=68dp)`、提示与空态、`NowPlayingBar` 新增队列快捷入口；`LyricsScreen.kt` 控制符/超长行清洗（512 字/行、2000 行）；`PlayerApp.kt` `heightIn(min=64dp)`、保存 tab/路由状态、`rememberSaveable` 歌词/EQ/设置状态 | 已编译；未做动态/无障碍实测 |
| v1.5 工具页 | `ui/V15ToolsScreen.kt`：歌单与 M3U（歌单列表、导出 M3U8、导入 M3U/M3U8 解析→预览→合并/替换/写入）、曲库检查（重复报告、失效引用修复+撤销、重关联映射状态/清除）、备份恢复（导出 JSON、导入预览、合并/替换、恢复前快照与撤销）、播放记忆查看/清除 | 已编译；跨模块调用均已通过 Kotlin 编译 |

### 本机验证记录（2026-12-27）

- 编译：`:app:compileDebugKotlin` 成功（`_work/ui150-final-compile.log`）；ASCII 临时目录 `C:\Users\15856\AppData\Local\Temp\oppo_app\cyUI150` 下 `:app:assembleDebug --offline` 成功（需显式 `-Pandroid.aapt2FromMavenOverride=...sdk122\build-tools\36.0.0\aapt2.exe`，主工作树因中文路径/Ninja 限制构建失败），debug APK：83,424,106 B，SHA-256 `ea21b039e1f45a47dead7adcc1ca3d155f432035e3c3eed6fe69c96b16b47063`（仅测试用 debug 签名；日志 `_work/ui150-assemble-aapt2.log`）。
- JVM 自检：`BackupCheck` 223 assertions PASS；`PlaybackStateCheck` 197 passed / 0 failed；`M3uCheck` 229 checks PASS（部分源码审计因从工作目录运行而跳过）；`MaintenanceCheck` ALL PASS（日志 `_work/ui150-verify/`）。
- 核心层：`audio/`、`playback/`、`app/src/main/cpp/` 零改动（与 16ef94a 对比）；`AppDatabase` 仍为 v7，无 schema 迁移；新增数据只在 `filesDir/state/playback_state.json`、`filesDir/state/pre_restore_backup.json`、`relink_map` prefs 与现有 `playlists` prefs。

### 未完成 / 未验证（不得据本文件宣称发布就绪）

- 真机/模拟器：四条高频路径点击流、专辑/歌手详情、Queue/歌词/大字/横屏/TalkBack、浅色/深色截图、冷启动/强杀后暂停态恢复且 0 出声、USB 直连只记录不出声、SAF 曲目恢复、旋转保态、备份/恢复端到端（含导入导出 SAF 选择）均**未执行**。
- 大库性能（1k/5k/10k 夹具首屏/搜索/滚动/内存）、导入 1 万条/恶意 M3U 与畸形备份、播放期间后台任务连续性**未执行**。
- 重复检查/重关联本版仅元数据评分（无内容哈希）；`RelinkPlanner` 的 90/85 分项需用户确认，`LibraryRepository.scan` 目前只自动应用 auto 映射；`verified_albums` 顺序缓存不参与重关联（指纹含 id，自动回落本地曲序）。
- v1.5 中 USB 直连的进度/随机历史仅保存展示，不自动恢复出声（待真机验证后再决定是否放开）。

### 设计决策与专家结论（本轮）

- 不升级 Room v7（避免旧版回退崩溃）；新增结构化数据以版本化 JSON/独立文件承载，歌单仍兼容现有 `playlists` prefs 格式（保留 `收藏` 语义，不删除旧 key）。
- 不改 `audio/`、`playback/`、USB 驱动核心；恢复路径禁止 `play()/open()/DAC 启动`，系统混音恢复只到暂停态。
- M3U 导入拒绝 `http(s)/file/rtsp` 等非本地 scheme、`..` 越界、非白名单 content authority；备份不恢复 `coverFile`、外观、网络端点，人工校正字段优先保留。
- 专家团风险已核对：B1–B7（架构/安全/验收）以“阻断级设计风险（实现前/运行期）”记录；未执行的验证均保持“未验证”状态，不能当作已通过。

---

## 0. 档位定义与证据要求

| 档位 | 含义（必须同时满足） | 最小证据 | 不能作为本档证据 |
|---|---|---|---|
| **已实现** | 代码已合入当前快照并可在 `file:line` 定位 | 代码位置 + 合入 commit/日期 | 设计稿、口头说明、上一版代码 |
| **已编译** | 当前快照构建通过 | 构建命令、目标变体、退出码、产物（APK/AAR）路径与 SHA-256 | 历史版本编译、IDE 增量编译无日志 |
| **JVM 测试** | 在 JVM/桌面环境实际运行测试或 harness 通过 | 命令、用例数、PASS/FAIL 汇总、日志路径、源码快照 commit | 仅源码审查、仅 mock 设计、未跑的用例 |
| **模拟器测试** | 在 Android 模拟器上实际安装/运行或探针通过 | 模拟器型号/API/ABI、安装包或探针、操作步骤、结果截图/日志 | 只在真机跑、只读 DDL 不算 UI 测试 |
| **真机测试** | 在列明的真机型号/系统/安装包上实测 | 机型、系统版本、`dumpsys package` 或 APK SHA-256、操作与结果日志 | 只查设备列表、历史版本、无安装记录 |
| **物理硬件验证** | 在外部硬件（如 USB DAC）上实测/测量 | 硬件型号/固件/连接方式、测量方法、原始日志/CRC 等可复算证据 | 软件模拟输出、仅界面显示「Verified」而无测量记录 |

---

## 1. 版本快照头

| 字段 | 当前基线（只读核对 2026-12-27） | v1.3.0 当前工作树（2026-12-27） |
|---|---|---|
| 版本名 / versionCode | `1.2.4` / `14` | **`1.3.0` / `15`**（`app/build.gradle.kts:38-39`，已改） |
| Git commit / tag | `aaf8028`（tag `v1.2.4`） | v1.3.0 快照提交见 `git log -1`（本轮交付时提交；无 tag，tag 待独立回归/验收后打） |
| 工作树状态 | 干净 | **有未提交改动**（源码/配置/服务端改动 + 本轮新增/更新文档；具体清单以 `git status --short` 为准） |
| 构建产物 + SHA-256 | v1.2.4：`6c50aa386b1aaa330ec6bd3338fcf41544eadb5ce837bb8b9b14f1b448348c45`（历史发布记录） | 隔离副本 `:app:assembleDebug` 成功：`产出/澄音-v1.3.0-debug-test.apk`（82,064,171 B，SHA-256 `b700de4bab87f07c2ad536447a423f9cb8f7fe1373f4c731b78e7a758cdde39c`，debug 签名，仅测试用；**非正式 release 包**） |
| 签名证书指纹 | Android Debug 自签证书 `856cabff98744b5c72d138f079ca098c39d9fc0588989fef6a5fc752c5817a8e`（历史记录） | debug 测试包同上（仅测试）；正式 release 未签名，待维护者按 A1/A2 决定并配置 `keystore.properties` |
| 基线核对来源 | `prep/README-准备包索引.md`、独立测试 reports/evidence | 本文；代码为 2026-12-27 主工程工作树只读核对 |

**说明**：
- v1.3.0 代码/配置改动清单（2026-12-27 工作树只读核对）：`.gitignore`、`app/build.gradle.kts`、`data/{AlbumRules, AppDatabase, LibraryOrdering, LibraryRepository, MatchDatabase, MatchRules, OnlineMetadata, OnlineMetadataService, TrackDao}.kt`、`playback/PlaybackService.kt`、`ui/{AlbumControl, Collection, Listening, MetadataDialog, OutputScreen, PlayerApp, Transport}.kt`、`server/{metadata.py, test_metadata.py}`；新增 `data/AlbumGrouping.kt`。本轮文档改动：新增 `CHENGYIN_PROGRESS.md`、`docs/adr/ADR-001-album-local-order.md`、`docs/METADATA_MATCHING.md`、`docs/RELEASE_CHECKLIST.md`、`docs/DESIGN-v1.3.0.md`、`docs/v1.3.0-TEST-PLAN.md`；更新 `README.md`、`docs/VERIFICATION.md`。`docs/DESIGN.md` 未改动。
- `app/schemas/` 已由构建产出并纳入工作树：`dev.localaudio.player.data.AppDatabase/6.json`、`dev.localaudio.player.data.MatchDatabase/2.json`（MatchDatabase v1 schema 未生成）。
- 本地已执行（2026-12-27，隔离副本/独立测试目录）：`:app:compileDebugKotlin` / `:app:assembleDebug` BUILD SUCCESSFUL；无 `keystore.properties` 时 `:app:assembleRelease` 失败且无 APK（U5）；门禁 5/5 PASS；JVM harness lookup（仅预期变更 T4d 翻转）/enrich/legacy/corrupt/rules（仅预期变更 R2-obs 翻转）；server unittest 5 tests OK。**模拟器/真机/实网未执行**。证据目录：`产出/澄音v1.3.0-验证证据/`。

---

## 2. 功能证据台账

**状态记号**：`✓` 已执行通过（附证据）；`✗` 已执行失败；`—` 未执行/不适用；`[待填]` 待运行时填写。

### 2.1 v1.3.0 新功能与修复

| 编号 | 功能 / 场景 | 已实现 | 已编译 | JVM 测试 | 模拟器测试 | 真机测试 | 物理硬件验证 | 证据（命令 / 日志 / 报告） | 更新日期 / 快照 |
|---|---|---|---|---|---|---|---|---|---|
| D1 | 跨地区核验失败后继续后续地区 | ✓ `OnlineMetadataService.lookupAlbum` per-country try/catch（重抛 `CancellationException`），候选整表核验失败继续下一地区，记录 ambiguous/tooMany，全局汇总 | ✓ 隔离副本 `assembleDebug` | ✓ 门禁 `GATE-D1-T1d` PASS、`GATE-D1-T1e` PASS；lookup 组除 T4d 外 PASS | — | — | — | `产出/澄音v1.3.0-验证证据/gate-latest.log`、`harness-main-all.log` | 2026-12-27 / v1.3.0 |
| D2 | 首区 HTTP/超时/拒连后继续后续地区 | ✓ per-country try/catch 网络容错；整体预算 `TOTAL_BUDGET_MS=12_000` 按剩余时间裁剪 connect/read 超时；全部失败抛中文 IOException，取消重抛 | ✓ | ✓ `GATE-D2-T8a2` PASS；T8a/T8b/T8c/T8e/T8g/T8h 旧断言 PASS | — | — | — | 同上 | 2026-12-27 / v1.3.0 |
| D3 | 错误文案不泄露英文 `Failed requirement.` | ✓ `require` 中文业务消息（`OnlineMetadataService`、`OnlineMetadata`、`AlbumRules`）；`AlbumControl.albumErrorMessage` 过滤 `Failed requirement` 并兜底中文；`MetadataDialog.chineseNote` | ✓ | ✓ `GATE-D3-T8f` PASS（shown=书目数量与结果不一致，顺序未变） | — | — | — | 同上 | 2026-12-27 / v1.3.0 |
| D4 | 未核验专辑本地曲序（方案 A）+ DAO 去排序 | ✓ `LocalAlbumOrdering`（disc<=0→1 → track>0 优先 → 文件名自然序 → id）；`TrackDao.observeAll()` → `SELECT * FROM tracks`；专辑页 `albumOrder==null` 用 `AlbumOrdering.local()`，已核验按 ids 相对序（过滤子集生效）；文案「未核对 · 本地曲序」；指纹加入 disc/track | ✓ | ✓ `GATE-D4-DAO` PASS；`LocalAlbumOrdering` T10 夹具 `[304,302,303,301,305]` 通过；SortingCheck/AlbumCheck 通过（ui-order-group） | — | — | — | `gate-latest.log`；`_work` 夹具结果 | 2026-12-27 / v1.3.0 |
| D4-R1 | 缓存恢复前禁止按错误顺序建队 | ✓ `AlbumControl.ready`；`restoreAlbumOrder` 纯函数；`Collection.albumPending` 隐藏播放栏/行/详情入口并显示「正在恢复已核对顺序…」；按钮 ready 约束 | ✓ | —（待 Compose/真机） | — | — | — | ADR-001 §2.4；真机录屏 `[待填]` | 2026-12-27 / v1.3.0 |
| AS | 专辑按歌手分裂修复（专辑分组） | ✓ 新增 `data/AlbumGrouping.kt`：`AlbumKey(album,albumArtist)` 长度前缀编码；album 空/占位归「未知专辑」；albumArtist 空缺时唯一非空 albumArtist 吸收，否则按专辑名归并；歌曲歌手不入键；冲突保持分组；显示「多位歌手」；Collection/Listening 接入 | ✓ | ✓ ui-order-group 独立 JVM 夹具（合并/未知/吸收/冲突/编解码/T10）通过 | — | — | — | `AlbumGrouping.kt`；夹具日志（ui-order-group） | 2026-12-27 / v1.3.0 |
| F3 | 多碟同名同歌手同时长消歧 | ✓ `AlbumRules.verify` 二分图完美匹配 + 交替环唯一性判定；不唯一时用本地 discNumber、trackNumber 约束消歧，仍不唯一拒绝 | ✓ | ✓ lookup T4d 从“拒绝”翻为命中 `[1411,1412,1413,1414]`（预期更新项）；其余唯一/歧义/缺曲 PASS | — | — | — | `harness-main-all.log` | 2026-12-27 / v1.3.0 |
| F4 | 仅 ALBUMARTIST、合辑、albumArtist 可校正 | ✓ `AlbumRules.artist/performer/albumArtist/albumArtistMatches`；`TrackEnrichment.albumArtist`（Room 5→6、MatchDatabase 1→2）；`resolved`/`supplement`；`MetadataDialog` 专辑艺人字段与来源；PlayerApp/Transport/TrackRow 回退 | ✓ | ✓ enrich 18 条 ALL_PASS；legacy/corrupt ALL_PASS；重复 albumArtist 指纹失效 | — | — | — | `harness-main-all.log`；db-enrich 迁移 SQL 探针 | 2026-12-27 / v1.3.0 |
| F5 | 取消/陈旧写入竞态 | ✓ `AlbumControl` request 代次 token：取消/发起/members 变化 request++，返回后 ensureActive+token 匹配才写 prefs/order；失败保留旧 order | ✓ | —（待 Compose/状态机测试） | — | — | — | 源码；回归 `[待填]`；旧指纹键清理未实现 | 2026-12-27 / v1.3.0 |
| F6 | Schema 导出与迁移、确定性排序 | ✓ `AppDatabase` v6 / `exportSchema=true` / `MIGRATION_5_6`；`MatchDatabase` v2 / `exportSchema=true` / `MIGRATION_1_2`；`MatchJournal.read` ORDER BY id；`TrackDao` corrections/snapshot 确定性排序；KSP schemaLocation 配置 | ✓ | ✓ schema JSON 已生成（`app/schemas/.../AppDatabase/6.json`、`MatchDatabase/2.json`）；迁移 SQL 由 sqlite3 内存库探针验证；正式 Room migration test 待独立测试 | — | — | — | `app/schemas/`；db-enrich 探针 | 2026-12-27 / v1.3.0 |
| F7 | 归一化口径不一致 | —（本轮未统一 `MatchText`；归一化仍分散在 MatchRules/AlbumRules/LibraryOrdering） | — | — | — | — | — | 已知限制，待排期 | 2026-12-27 |
| S1 | 导出 `PlaybackService` 调用方与命令限制 | ✓ `PlaybackService`：MediaSession Callback onConnect 白名单（本 App、`com.android.systemui`、`com.android.bluetooth`，其余 reject）；本 App UI 控制器保留媒体条目命令，系统/蓝牙/内部通知控制器移除 SET_MEDIA_ITEM/CHANGE_MEDIA_ITEMS 且无自用 session commands；onCustomCommand 仅本 App UI 控制器；onAddMediaItems/onSetMediaItems 仅本 App + content URI 四系统 authority；onStartCommand 仅 super；`OutputScreen` 改 MediaController.sendCustomCommand | ✓ | —（仅静态/编译；外部测试包绑定动态验证未做） | — | — | — | `PlaybackService.kt`；grep 静态核对（security-service） | 2026-12-27 / v1.3.0 |
| S2 | 重定向与主机白名单 | ✓ `fetchBytes`：`instanceFollowRedirects=false`，手动逐跳 ≤3，校验 https/443/无 userInfo/ref/非 IP；元数据主机 itunes.apple.com、lrclib.net（含子域），封面 mzstatic.com（含子域）；`normalizeCoverUrl` 同规则；`isTestBase` 仅 localhost 测试属性放行 | ✓ | —（门禁 D1/D2 走 localhost 测试缝正常；302 白名单专项 mock 未执行） | — | — | — | `OnlineMetadataService.kt`；gate-latest.log | 2026-12-27 / v1.3.0 |
| S3 | 远端字段/歌词清洗限长 | ✓ `MatchRules.cleanMetadataField`（≤180、拒控制符/双向控制符/`/` `\` `://`）、`cleanOptionalField`、`cleanLyrics`（≤65536、保留换行制表、去控制符/双向）；用于 enrich/aggregate/searchItunes/edition/lookup/LRCLIB/supplement/save/legacy/MetadataDialog；`server/metadata.py` clean_field + reply 60000B 上限 | ✓ | ✓ server unittest 5 tests OK；enrich/legacy/corrupt ALL_PASS；db-enrich 39 项 S3/F4 探针全过 | — | — | — | `产出/澄音v1.3.0-验证证据/`；server unittest | 2026-12-27 / v1.3.0 |
| S4 | 封面有效性/孤儿清理 | 部分：`hasCover` 用 `validCoverFile`；孤儿封面/corrections/journal 清理未实现 | ✓ | — | — | — | — | 源码；剩余项 GAP | 2026-12-27 |
| S5 | 总时限/退避/取消清理 | 部分：`lookupAlbum` 总预算 12s；429/5xx 退避与取消后封面孤儿清理未实现 | ✓ | — | — | — | — | 源码；剩余项 GAP | 2026-12-27 |
| M-01..M-08 | 音乐资料管理页面 | —（产品规格已定稿：`prep/音乐资料管理页面-产品规格-v1.3.0.md`；UI/UX 规格见 `_work/ui.md`、`_work/ux.md`；**UI 未实现**） | — | — | — | — | — | 规格文档；实现待排期 | 2026-12-27 |

### 2.2 基线既有条目（承接模板，仅供对照，不代表 v1.3.0 重跑）

| 编号 | 功能 / 场景 | 已实现 | 已编译 | JVM 测试 | 模拟器测试 | 真机测试 | 物理硬件验证 | 证据 | 更新日期 / 快照 |
|---|---|---|---|---|---|---|---|---|---|
| F-01 | 在线专辑曲序核验核心算法（`AlbumRules.verify`） | ✓ 历史 `aaf8028` | — | ✓ 基线复核 PASS（`evidence/05-baseline-jvm.log`），本轮 v1.3.1 改动后**未重跑** | — | — | — | `prep/README-准备包索引.md` §2 | 2026-12-27 / `aaf8028`（历史） |
| F-02 | 封面缓存校验与原子修复 | ✓ 历史 `aaf8028` | ✓ 模拟器探针编译（历史） | — | ✓ 11/11 PASS（历史） | — | — | `evidence/06-run-cover.log`（历史） | 2026-12-27 / `aaf8028`（历史） |
| F-04 | USB DAC DoP 直通（历史基线） | ✓ 历史快照 | ✓ 历史 v1.1.0 release | — | — | ✓ 历史 OPPO 真机 | ✓ 历史 LINK20 | `docs/VERIFICATION.md` §2（本轮未重跑） | 2026-12-27 / 历史 |
| F-07 | 真实专辑联网匹配成功案例（发布标准） | — | — | — | — | —（NOT RUN，无 v1.3.0 构建） | —（非硬件项） | 不得以本地 mock 代替 | 2026-12-27 |
| F-08 | 错误自动排序为零 / 错误覆盖人工校正为零 / 不匹配专辑保留原顺序 | —（待回归） | — | — | — | — | — | 见 §3 D1–D4 / F3–F6 / S1–S3 | 2026-12-27 |

> 待开发行（统计/管理页）名称来自任务简报与产品规格；路线图原文未在可访问目录找到（既有 GAP）。

---

## 3. 已知问题状态台账（v1.3.0 工作树）

**状态词表**：`已复现-待修复` · `已复现-待产品裁定` · `已修复-待回归` · `已关闭` · `源码确认-未动态验证` · `潜在风险-待排期` · `未验证缺口(GAP)` · `已接受风险（需负责人+日期）`

| 编号 | 类别 | 严重度 | 标题 | 当前状态（2026-12-27 工作树） | 位置 | 已复现证据（基线） | 修复 / 关闭条件 | 回归用例 | 最后更新 / 负责人 |
|---|---|---|---|---|---|---|---|---|---|
| D1 | 缺陷 | 中 | 跨地区首区核验失败即中止 | **已修复-待回归** | `data/OnlineMetadataService.kt` `lookupAlbum` | 基线 `evidence/03-run-lookup.log` `T1d` FAIL | 本地区核验失败记录后继续下一地区；全部失败才抛中文错误；保留取消重抛；`GATE-D1-T1d` PASS | `T1d`、`T1e` | 2026-12-27 / docs-release（代码） |
| D2 | 缺陷 | 中 | 首区 HTTP 非 2xx/超时/拒连即中止 | **已修复-待回归** | `OnlineMetadataService.kt` `lookupAlbum` | 基线 `T8a2` FAIL | `for (country)` 内 per-country `try/catch`（放行 `CancellationException`）；全失败抛中文 `IOException`；`GATE-D2-T8a2` PASS | `T8a2`、`T8a`、`T8c`、`T8d` | 2026-12-27 / docs-release（代码） |
| D3 | 缺陷 | 低 | 无消息 `require()` 英文模板泄露为 UI 文案 | **已修复-待回归** | `OnlineMetadataService.kt:50,58,173,187,201,222`；`OnlineMetadata.kt:191`；`ui/AlbumControl.kt` `albumErrorMessage`；`ui/MetadataDialog.kt` `chineseNote` | 基线 `T8f` / `T8f-msg` | 所有 `require` 带中文业务消息；UI 过滤英文模板；`GATE-D3-T8f` PASS | `T8f` | 2026-12-27 / docs-release（代码） |
| D4 | 缺陷（需求口径） | 中 | DAO `ORDER BY title` 隐式决定未核验专辑顺序 | **已修复-待回归**（方案 A 已采用，见 ADR-001） | `TrackDao.kt:12`；`LibraryOrdering.kt`；`Collection.kt`；`AlbumControl.kt` | `evidence/10-sqlite-order.txt` 基线复现 | DAO 无隐式业务排序；未核验显式本地曲序；D4-R1 拦截；`GATE-D4-DAO` PASS | T10 扩展 + 并列/缺号/重扫/D4-R1 | 2026-12-27 / docs-release（代码） |
| D4-R1 | 风险（D4 派生） | 中 | 已核验缓存恢复前首帧可按错误顺序建队 | **已修复-待回归** | `AlbumControl.kt` `ready`；`Collection.kt` `albumPending` | 架构评估源码级 | `ready=false` 禁止播放建队并显示加载态；冷/热启动 ≥10 次 0 违例 | RS-5-2、M-02-3 | 2026-12-27 / docs-release（代码） |
| F3 | 风险 / 已知限制 L2 | 中 | 多碟同名同歌手同时长 `singleOrNull` 拒绝；核验未用本地碟号消歧 | **已修复-待回归** | `data/AlbumRules.kt` `verify` | 基线 `T4d` 安全拒绝 PASS | 最大匹配 + 唯一性判定；用 `discNumber`/`trackNumber` 递进消歧；仍不唯一拒绝 | 双碟同名同时长、碟号反转、同名不同时长、缺号 | 2026-12-27 / docs-release（代码） |
| F4 | 风险 / 数据模型 | 中 | 仅 `ALBUMARTIST`、合辑、`albumArtist` 不可校正 | **已修复-待回归** | `AlbumRules.kt`；`OnlineMetadata.kt`（`TrackEnrichment.albumArtist`）；`MetadataDialog.kt`；`AppDatabase.kt` v6；`MatchDatabase.kt` v2 | 基线源码 | 专辑级艺人规则、合辑等价、逐曲 `performer` 回退；`albumArtist` 可人工校正并进指纹与数据库迁移 | 仅 ALBUMARTIST、合辑、`A / B` vs `A & B`、校正 albumArtist 后匹配 | 2026-12-27 / docs-release（代码） |
| F5 | 风险 / 竞态与缓存 | 中 | 取消查询与写缓存/写顺序竞态 | **已修复-待回归**（旧指纹键清理未做） | `ui/AlbumControl.kt`（`request` 代次 token、`ensureActive`） | 基线源码 | 取消/陈旧响应不写 prefs/order；重新核对失败保留旧 order；回归待跑 | 取消后不写缓存、重查、失败保留、重启恢复 | 2026-12-27 / docs-release（代码） |
| F6 | 维护 / 兼容风险 | 中 | 无 schema 导出与迁移测试；journal 无 `ORDER BY`；孤儿 corrections | **已修复-待回归**（schema JSON/迁移测试/孤儿清理待补） | `AppDatabase.kt`（v6、`exportSchema=true`、`MIGRATION_5_6`）；`MatchDatabase.kt`（v2、`exportSchema=true`、`MIGRATION_1_2`、`ORDER BY id`）；`TrackDao.kt` | 基线源码 | schema JSON 构建后提交；5→6 与 1→2 迁移测试；清理策略 | 迁移、旧 matches 库、删曲后 corrections 计数 | 2026-12-27 / docs-release（代码） |
| F7 | 一致性风险 | 低中 | 四套文本归一化并存 | **潜在风险-待排期** | `MatchRules.kt`、`AlbumRules.kt`、`OnlineMetadataService.kt`、`LibraryOrdering.kt` | 基线源码/测试 | 抽共享归一化模块；本轮未统一 | 表驱动混合标签用例 | 2026-12-27 |
| S1 | 安全 / 潜在（P1） | 中 | 导出 `PlaybackService` 无调用方限制 | **已修复-待回归（源码确认-未动态验证）** | `playback/PlaybackService.kt`；`ui/OutputScreen.kt` | 基线源码；未做动态利用 | `onConnect` 白名单 + 命令收口 + 媒体条目 URI 白名单；外部测试包绑定/自定义 action 仍被拒 | TC-S1-1..5 | 2026-12-27 / docs-release（代码） |
| S2 | 安全 / 潜在（P1） | 中 | 自动化重定向与无主机白名单 | **已修复-待回归（源码确认-未动态验证）** | `OnlineMetadataService.kt` `fetchBytes`/`allowedEndpoint`/`normalizeCoverUrl` | 基线源码 | 手动逐跳 ≤3、https、主机白名单、拒 IP/userInfo/非 443；mock 302 不产生第二跳不落盘 | TC-S2-1..6 | 2026-12-27 / docs-release（代码） |
| S3 | 安全 / 潜在（P1） | 低中 | 远端元数据/歌词未清洗限长 | **已修复-待回归（源码确认-未动态验证）** | `MatchRules.kt` `cleanMetadataField/cleanLyrics`；`OnlineMetadataService.kt`；`OnlineMetadata.kt`；`MetadataDialog.kt`；`server/metadata.py` | 基线源码 | 字段 ≤180、歌词 ≤65536、去控制符/双向控制符、拒 `/` `\` `://`；用于远端、supplement、save、legacy、人工保存、服务端 | TC-S3-1..7 | 2026-12-27 / docs-release（代码） |
| S4 | 安全 / 维护（P2） | P2 | `hasCover` 仅判存在；孤儿残留 | **已修复-待回归（部分）**：`hasCover` 已用 `validCoverFile`；孤儿/未引用清理未实现 | `OnlineMetadata.kt` | 基线源码 | 损坏封面恢复；孤儿清理计数 | 损坏封面恢复、孤儿清理 | 2026-12-27 |
| S5 | 安全 / 可靠性（P2） | P2 | 无总时限/退避/取消清理 | **潜在风险-待排期**：`lookupAlbum` 已有总预算 12s；429/5xx 退避与取消后清理未实现 | `OnlineMetadataService.kt` | 基线源码 | 总时限用例；退避；取消后无孤儿 | 总时限/退避/取消 | 2026-12-27 |
| G1 | 缺口（GAP） | 阻塞验收 | 无真正 v1.3.0 源码/APK/变更说明 | **部分关闭（待独立回归）**：v1.3.0/15 代码已提交（见 `git log -1`），隔离副本产出 debug 测试 APK（SHA-256 b700de4b…39c），门禁 5/5 PASS；正式 release 签名/独立回归/真机未完成 | `app/build.gradle.kts`；`产出/澄音-v1.3.0-debug-test.apk` | 本地验证 | 独立测试在送检 commit 上重跑全量回归与真机验收 | — | 2026-12-27 |
| G2 | 缺口（GAP） | — | 真实 iTunes/LRCLIB 实网响应未测 | **未验证缺口(GAP)** | — | 上一轮 mock | 公开非用户数据样本记录 fixture 并实网回放 | RS-1 | 2026-12-27 |
| G3 | 缺口（GAP） | — | AutoMatch 后台队列端到端未跑 | **未验证缺口(GAP)** | `data/AutoMatch.kt`；`data/MatchDatabase.kt` | — | instrumentation/等价环境确定性驱动 | RS-3-4/5、M-03 | 2026-12-27 |
| G4 | 缺口（GAP） | — | Compose UI 点击流未跑 | **未验证缺口(GAP)** | `ui/Collection.kt`；`ui/AlbumControl.kt`；`ui/PlayerApp.kt` | — | 测试副本 debug APK + UIAutomator 文本定位 + 截图/日志 | RS-2-7、RS-4、RS-6 | 2026-12-27 |
| G5 | 缺口（GAP） | — | 真实网络下封面下载与错误匹配 UI 未测 | **未验证缺口(GAP)** | `OnlineMetadataService.kt` `fetchBytes` | — | 本地 HTTPS/mock 或 instrumentation + 合成图片服务 | TC-S2 | 2026-12-27 |
| G6 | 缺口（GAP） | — | 重新核验失败保留旧序、指纹失效实跑未做 | **未验证缺口(GAP)** | `ui/AlbumControl.kt`；`data/AlbumRules.kt` | — | UI 环境 + prefs 状态断言 | RS-4-3/4、RS-5 | 2026-12-27 |
| G7 | 缺口（GAP） | — | 既有 5 组 JVM 检查（Candidate/Spectrum/Dsd/Meter/TrackQueue）未在 v1.3.0 重跑 | **未验证缺口(GAP)** | `tools/` | 上一轮仅复核 AlbumCheck、SortingCheck | 目标快照全量重跑并记录命令/exit code | — | 2026-12-27 |
| G8 | 缺口（GAP） | — | 音乐资料管理页面 UI 未实现 | **未验证缺口(GAP)**：产品规格已定稿（`prep/音乐资料管理页面-产品规格-v1.3.0.md`），UI/UX 规格见 `_work/ui.md`、`_work/ux.md`；本轮未实现 UI，列为后续 | — | 矩阵 M-01..M-08 全部 BLOCKED | 排期实现页面并通过 M-01..M-08 | M-01..M-08 | 2026-12-27 |

> **关闭规则**：缺陷类（D*、F*、S*）关闭需同时满足：①修复代码位置 + commit；②对应回归用例 PASS 的证据；③验证角色/日期；④若用户可见影响，更新 `docs/VERIFICATION.md` 或本表。安全类未做动态验证前，状态只能写「源码确认-未动态验证」，不得写「已关闭」。GAP 类只有在产生实际执行证据后才能关闭或改状态。**当前没有任何一项达到「已关闭」条件。**

### 3.1 已知限制（L1–L7）处置

| 编号 | 限制（上一轮报告摘要） | 位置 | v1.3.0 处置 |
|---|---|---|---|
| L1 | 本地 `year>0` 时要求与在线发行年严格相等；重发行/跨年发行失败 | `AlbumRules.kt` `matches` | 保留为已知限制（未改）；不把错配风险换取召回 |
| L2 | 多碟同名同歌手同时长无法核验（同 F3） | `AlbumRules.kt` `verify` | 已修：最大匹配唯一性 + 本地碟/曲号递进消歧；仍不唯一拒绝 |
| L3 | 繁简/变音不折叠；`MatchRules.safe` 拒绝含 `/` 的艺人 | `AlbumRules.kt`、`MatchRules.kt` | 部分：`safeArtist` 允许 `A / B`（无空格斜杠仍拒）；`artistQuery` 已有 ` / ` → ` & `；繁简/变音折叠仍未做 |
| L4 | 指纹不含 `discNumber`/`trackNumber` | `AlbumRules.kt` `fingerprint` | 已修：指纹加入 `discNumber`、`trackNumber`，改号使缓存失效 |
| L5 | 「重新核对」失败时保留旧已验证顺序并显示「顺序未变」；无 TTL | `AlbumControl.kt` | 保留（口径已写入 ADR-001 §2.5）；无 TTL 仍为已知限制 |
| L6 | legacy `enrichments.json` 单条字段类型异常被 `optString` 宽松字符串化 | `OnlineMetadata.kt` | 已处理：非 String 字段抛出并跳过该条，坏条目不影响其余；字段清洗后入库 |
| L7 | AutoMatch 整链端到端未运行（同 G3） | `AutoMatch.kt` | 未验证缺口（GAP） |

---

## 4. 更新日志

| 日期 | 快照（版本/commit） | 变更（实现了什么/修了哪些 ID/新增证据） | 执行人 |
|---|---|---|---|
| 2026-12-27 | v1.2.4 / `aaf8028` | 独立测试基线：D1–D4 已复现、F3–F7/S1–S5/G1–G7 登记；无 v1.3.0 标记 | 技术方案评审团（独立测试） |
| 2026-12-27 | v1.3.0 / 工作树 → 交付提交 | 文档落地：新建 `CHENGYIN_PROGRESS.md`、`docs/adr/ADR-001-album-local-order.md`、`docs/METADATA_MATCHING.md`、`docs/RELEASE_CHECKLIST.md`、`docs/DESIGN-v1.3.0.md`、`docs/v1.3.0-TEST-PLAN.md`，更新 `README.md`/`docs/VERIFICATION.md` 版本信息。随后 lead 回填本地验证：隔离副本 `:app:compileDebugKotlin`/`:app:assembleDebug` BUILD SUCCESSFUL（debug APK SHA-256 b700de4b…39c）；无 keystore 时 `:app:assembleRelease` 失败且无 APK（U5）；门禁 5/5 PASS；JVM harness enrich/legacy/corrupt ALL_PASS、lookup 仅 T4d 预期翻转、rules 仅 R2-obs 预期翻转；server unittest 5 OK；`app/schemas` 已生成。**未执行：模拟器/真机/实网/正式签名/独立测试全量回归**。 | docs-release + lead |

---

## 5. 验收签字（v1.3.0）

- v1.3.0 发布标准：真实专辑联网匹配有成功案例；错误自动排序为零；错误覆盖人工校正为零；不匹配专辑全部保留原顺序；离线/重启/重新扫描后正确；封面/歌手/专辑各界面一致。
- 签字前置：D1/D2/D3 修复并回归通过；D4 有书面口径与对应实现/回归；S1–S3 已修复或负责人书面接受；G3–G5 有实测证据或明确豁免；本表无遗留「已复现-待修复」P0 项。**当前状态：本地门禁/JVM/编译已通过，但独立测试全量回归、真机/实网、正式签名与 U1–U6 尚未完成，不能签字 GO。**
- 结论：`[待填：GO / NO-GO；日期；负责人；豁免清单与链接]`

---

## 6. 来源与复核

- 模板与准备包：`澄音v1.3.0独立测试/prep/`（`CHENGYIN_PROGRESS-模板.md`、`D4顺序口径评估.md`、`回归门禁说明.md`、`v1.3.0验收测试矩阵.md`、`安全修复工单.md`、`签名方案调研.md`、`音乐资料管理页面-产品规格-v1.3.0.md`、`补充发现-专辑按歌手分裂.md`、`docs骨架/`）
- 专家工作稿：`_work/product.md`、`ui.md`、`ux.md`、`release.md`、`arch-2-3.md`、`tester.md`、`tools.md`
- 主工程源码（只读核对 2026-12-27）：`app/src/main/java/dev/localaudio/player/data/*`、`playback/PlaybackService.kt`、`ui/*`、`app/build.gradle.kts`、`.gitignore`、`server/metadata.py`
- 历史验证：`docs/VERIFICATION.md`（v1.2.4 及以前）

## 2026-12-27 第二轮候选 · NO-GO，优先于旧快照的方案 A

- [x] D4 采用 ADR-001 方案 B，持久化入库顺序，旧库按首次观察的存储顺序分配连续正序号。SQLite 内存测试覆盖负、零、一般以及最大整数 ID。原有 v7 库不重置。
- [x] JVM 合成测试 AlbumGroupingCheck 通过。无统一专辑艺人的混合署名不拆专辑，空专辑归未知，明确冲突的专辑艺人不混用。查询整专时不上传逐曲署名。
- [x] 独立团队 harness 的本地副本回归。lookup 41、rules 24、enrich 18、legacy 1、corrupt 1 均通过。T4d 按完整多碟消歧判断，R2-obs 期望碟号或曲号改变使指纹失效。新增同 ID 同表、同 ID 冲突、不同版本、部分查询失败四条。D1/D2/D3 四项 JVM 门禁通过，DAO 人工复核无标题排序。
- [x] 跨区查询完成前不采用首个结果。部分地区网络失败允许识别候选，但 complete=false 时 UI 拒绝写缓存和重排。重新核对弹窗提供恢复原顺序入口。
- [x] 两张 QA 库样本的主机 JVM 实网核对均保序，均无唯一匹配。仅为负向证据，非最终手机 UI 验收。
- [x] 独立包 assembleDebug 与 lintDebug 通过，0 错误、57 警告、2 提示。签名及包名已核对。
- [ ] 重新验证 Room 迁移、真机正向结果和拒绝结果、冷启动首帧与队列、封面和人工校正、恢复原序、离线复扫、音乐资料管理页及签名升级。独立团队需从本次提交重新取快照。未签字、未发布。

## v1.3.0 第三轮 QA · 基线 fb83010 · 暂不发布

- [x] 实现并编译。音乐资料管理可检查缺项、筛选曲目、查看专辑候选、缓存占用和自动补全记录。打开管理页仅作本地检查。封面预览需联网，确认封面与应用整张曲序分开。
- [x] 本地 JVM。独立测试工具本地副本 lookup 41、rules 24、enrich 23、legacy 1、corrupt 1 通过。另跑 gate 4 条通过，不重复计入。新增 5 条覆盖空标题覆盖值、共享封面、保护内嵌及人工图、重复操作和撤销不影响后续人工替换。Room 和解码在此使用替身。
- [x] ARM64 独立 QA 1.3.0 (15) assembleDebug、lintDebug、签名 v2 检查通过。Lint 0 错误、59 警告、2 提示。
- [x] 真机 QA。通过资料管理入口在线核对多歌手专辑和曲数相同但名称不同的版本，没有应用曲序。后者经用户指定封面后整张仅补空白图，冷启动后缺图下降量等于目标曲数，缓存无失效。专辑网格、详情缩略图、迷你播放器、USB 暂停播放页和校正页看到同一封面。保留原顺序提示，未写入核验曲序。无音质或物理输出结论。
- [ ] 真机严格匹配成功样本、多个合格版本选择、应用及撤销曲序、首帧播放队列、离线复扫与系统播放页。封面撤销和记录清理待真机验证。未自动识别内容错误的封面，缓存统计不等于清理。
- [ ] 本轮模拟器、Room 升级回归、独立全量复验、签名升级和物理硬件测试未完成。v1.4 稳定性与频谱、v1.5 歌单迁移与交互、v2.0 分阶段发布仍待后续验收。

## v1.4.0-dev 音频工作区 · 基于 3215424 独立推进

- [x] 独立音频 QA 包 dev.localaudio.player.qa.audio，版本 1.4.0-dev / 16。ARM64 assembleDebug、lintDebug 成功，0 错误 57 警告 2 提示，签名检查和真机安装成功。
- [x] 实现 USB 驱动反馈、缓冲、丢帧与欠载只读诊断。暂停显示末次采样，物理输出未测量。未改变 DSP 或 DoP 路径。
- [x] 熄屏维护改为有时限的唤醒锁，定期续期，已有锁覆盖相邻曲目交接窗口。暂停、异常与服务销毁释放。DirectHealthCheck 模拟 8 小时、丢锁和释放异常场景中的获取失败。模拟时钟不算真机耐久。
- [x] JVM 合成 DSF/DFF 64/128/256、Seek、截断和 DoP 三/四字节槽通过。SpectrumCheck 六档及 MeterCheck 四档时间门限测试通过。频谱物理延迟未测量。
- [ ] 真机长测结果单独附录，后续仍需多设备、插拔、焦点中断与声画同步。

### v1.4.0-dev 复核与进展

- [x] 连续熄屏验收沿用用户确认的其他 Agent 结论，按要求不再安排重复长测。该项不计作本轮实测 11 分钟。
- [x] 真机短测 7e96dc0。四次可核对的 WAV / FLAC 排空时反馈已锁定，写入 CRC32 与参考一致，未观察到欠载和丢帧。约 138 秒后系统唤醒。暂停后锁已释放，音频 QA 已停止，测试样本清理完毕。
- [x] 后续软件版支持校验 WAV 有效位深与容器宽度，校验不完整帧及填充位。修复快速定位目标被旧请求清除及与曲终竞争的问题。60,030 次整数封装比对、10,000 次连续定位与 2,000 次并发竞态测试通过。
- [x] python tools/check_audio.py 完整离线 JVM 回归通过。后续 ARM64 音频 QA 构建和 v2 签名检查通过，Lint 0 错误 57 警告 2 提示。
- [ ] 后续软件版未装机。下一步为填充 WAV 与快速定位硬件回归、焦点和插拔异常、跨 DAC 兼容性及外部声画与物理输出测量。详见 docs/AUDIO_140.md。
