# 澄音 · 设计文档（v1.3.0 架构 / 领域 / 数据 / 安全）

> 本文只覆盖 **v1.3.0 架构与领域设计**，不替换、不覆盖既有视觉/交互设计文档 [docs/DESIGN.md](../DESIGN.md)（v1.0.0–v1.2.3 色板、图标、逐页改造、调音台等仍以该文档为准）。
> 状态：**文档定稿，对应 v1.3.0 工作树（未提交、未构建、未跑门禁/真机）**；凡未执行的验证以 `[待填]` 标注。
> 关联：[README](../../README.md) · [CHENGYIN_PROGRESS.md](../../CHENGYIN_PROGRESS.md) · [METADATA_MATCHING.md](../METADATA_MATCHING.md) · [RELEASE_CHECKLIST_130.md](RELEASE_CHECKLIST_130.md) · [VERIFICATION.md](../VERIFICATION.md) · [ADR-001](../adr/ADR-001-album-local-order.md) · [v1.3.0-TEST-PLAN.md](v1.3.0-TEST-PLAN.md)

---

## 0. 文档信息

- **适用范围**：v1.3.0「真实专辑核验与音乐资料管理」及后续 v2.0 演进基础。
- **读者**：主开发 / 测试 / 安全 / 后续维护者。
- **最后核对快照**：2026-12-27，`v1.3.0` / versionCode 15 工作树（基线 `v1.2.4` / `aaf8028`；v1.3.0 改动未提交）。
- **准备包依据**：`prep/docs骨架/DESIGN.md`（章节结构）、`prep/D4顺序口径评估.md`、`prep/安全修复工单.md`、`prep/音乐资料管理页面-产品规格-v1.3.0.md`、`prep/补充发现-专辑按歌手分裂.md`、`_work/arch-2-3.md`、`_work/product.md`、`_work/ui.md`、`_work/ux.md`、`_work/release.md`。

## 1. 目标与非目标

- **v1.3.0 目标**（来自任务简报与产品规格的路线图摘要）：
  1. 真实专辑联网核验更稳、更诚实：跨地区容错（D1/D2）、中文错误文案（D3）、失败/取消/离线不误排；
  2. 顺序保护：未核验专辑按本地曲序（D4/ADR-001），缓存恢复前禁止错误建队（D4-R1）；
  3. 专辑分组修复：同一专辑不再按歌曲歌手拆成多张卡片（`AlbumGrouping`）；
  4. 多碟同名消歧（F3）、`albumArtist`/合辑与可校正（F4）、取消/陈旧写入保护（F5）、schema 导出与迁移（F6）；
  5. 安全加固：导出 `PlaybackService` 收口（S1）、重定向与主机白名单（S2）、远端字段/歌词清洗限长（S3）；
  6. 发布签名门禁：不再以 debug 证书发布 release，缺 `keystore.properties` 时 release 失败（签名 A1/A2 待维护者决定）；
  7. 音乐资料管理页面（M-01..M-08）：**产品规格已定稿**（`prep/音乐资料管理页面-产品规格-v1.3.0.md` 与 `_work/ui.md`、`_work/ux.md`），**UI 实现本轮未做，列为后续**。
- **非目标（本版明确不做）**：
  - 不改动播放引擎、USB DAC 直通、DoP、Seek、DSP/EQ、歌词渲染等音频链路；
  - 不做音频标签编辑器，不写回源文件；
  - 不自动排序、不自动应用低置信候选、不自动删除/替换人工封面；
  - 不新增在线来源（沿用 iTunes / LRCLIB / 可选自建 HTTPS 端点），不做封面内容识别或音频指纹；
  - 不做云同步、账号、遥测、备份/恢复（A2 卸载重装的数据备份不在本版范围）；
  - 音乐资料管理页面的 UI 实现（本轮仅规格定稿）。
- **成功指标**：发布标准 RS-1..RS-6（真实专辑匹配成功案例、错误自动排序 0、错误覆盖人工校正 0、不匹配专辑保持本地曲序、离线/重启/重扫正确、封面/歌手/专辑各界面一致）；管理页规格的度量指标（统计一致率 100%、错误封面 100% 列出、人工覆盖 0、首帧错误建队 0、1000 首统计 P95 ≤2s）在 UI 实现后执行。

## 2. 质量属性优先级（权衡）

| 属性 | 优先级 | 本系统的具体含义 | 被牺牲/放弃的方面 |
|---|---|---|---|
| 正确性 / 顺序保护 | **最高** | 未匹配不自行排序；唯一完整匹配才应用在线顺序；人工校正不被覆盖 | 自动补全召回/速度；多版本时宁拒勿选 |
| 隐私与信任边界 | 高 | 仅外发必要文字元数据；远端字段清洗限长；仅 HTTPS 白名单主机 | 部分边缘 CDN/镜像可用性（非白名单直接失败） |
| 可用性/易用性 | 中高 | 失败可读（中文）、可取消、可重试、恢复前加载态；专辑合并后展示一致 | 首帧稍晚可用（等待缓存恢复）；未核验顺序由标题序改为本地曲序（用户可见变化） |
| 可维护性/可测试性 | 中高 | 领域规则纯函数化（`AlbumRules` / `AlbumGrouping` / `AlbumOrdering` / `MatchRules`）；数据库不隐式排序 | 仍存在 `AlbumControl` UI 状态与 prefs 的直接耦合、四套归一化未统一（F7） |
| 性能/可扩展性 | 中 | 大曲库列表分页/内存沿用既有；查询次数与总预算 12s；封面缓存按字节 LRU | 未做全库并发/多源融合；管理页统计/检查性能待实现后测 |

## 3. 系统上下文（C4 L1）

- **本机**：本地存储（MediaStore / SAF / 文件）、Room `localaudio.db`（`tracks`、`corrections`）、Room `match-recovery.db`（`matches` journal）、SharedPreferences（`matching`、`verified_albums`、`output_prefs`、歌单/收藏/最近等）、应用私有 `filesDir/covers`、`enrichments.json`（旧版兼容）、导出 M3U8。
- **外部系统**：Apple iTunes Search/Lookup（`itunes.apple.com`）与 CDN（`mzstatic.com` 封面）；LRCLIB（`lrclib.net`）歌词；可选自建 HTTPS `/v1/candidates`（`server/`，默认不连接）。
- **数据流边界**：离开设备的只有文字元数据（标题、艺人、专辑、时长；专辑核验仅专辑名 + 专辑艺人；封面下载只发图片 URL 请求）。音频文件、文件路径、本地 ID、设备信息、歌词全文、封面内容**不外发**。所有在线结果只写入应用私有 Room / prefs / 缓存。
- **不变量**：在线匹配结果**不修改原始音频文件**；不写外部存储；离线播放与手动校正不依赖网络。

## 4. 组件与依赖方向（C4 L2）

| 组件/模块 | 职责 | 主要文件 | 依赖允许方向 | 对外接口 |
|---|---|---|---|---|
| 本地扫描与标签 | MediaStore/SAF 扫描、标签解析与清洗 | `data/LibraryRepository.kt`、`LocalTagReader.kt`、`ImportPolicy.kt` | UI → Repository → Room | `tracks` Flow（**无业务排序**）、`scan` |
| Room 数据库 | `tracks` / `corrections` 存储与迁移；`matches` journal | `data/AppDatabase.kt`（v6）、`data/TrackDao.kt`、`data/MatchDatabase.kt`（v2）、`data/TrackEntity.kt` | 仅 data 层 / 仓库 | `observeAll()`（无 `ORDER BY`）、`corrections()`、迁移 `5→6`/`1→2` |
| 专辑规则 | 资格、匹配、唯一核验、指纹、专辑级艺人 | `data/AlbumRules.kt` | 纯 Kotlin（依赖 `TrackEntity`/`MatchRules`） | `eligible/matches/verify/fingerprint/albumName/albumArtist` |
| 专辑分组 | 归一化 `AlbumKey`、分组索引、展示标题/艺人 | `data/AlbumGrouping.kt`（新增） | 纯 Kotlin | `AlbumKey.of/decode`、`AlbumGrouping.index/albumTitle/artistLabel` |
| 排序 | 通用列表自然排序、未核验专辑本地曲序 | `data/LibraryOrdering.kt` | 纯 Kotlin | `LibraryOrdering`、`AlbumOrdering.local()`、`LocalAlbumOrdering` |
| 清洗规则 | 远端字段/歌词清洗、归一化辅助 | `data/MatchRules.kt` | 纯 Kotlin | `cleanMetadataField/cleanOptionalField/cleanLyrics/safe/artists/confident` |
| 在线元数据服务 | iTunes/LRCLIB/自建端点查询、封面下载、受限 HTTP | `data/OnlineMetadataService.kt` | data → Android/网络（受限） | `lookupAlbum`、`enrich`、`downloadCover`；`fetchBytes/allowedEndpoint` 私有 |
| 资料存储/补全 | corrections 缓存、CAS 保存、legacy 兼容、AutoMatch 队列/journal | `data/OnlineMetadata.kt`、`data/AutoMatch.kt` | data → Room/prefs/files | `EnrichmentStore.{init,get,save}`、`supplement`、`AutoMatch.{start,cancel,restore,accept}` |
| 封面缓存 | 有效性校验、原子写入/修复 | `data/CoverCache.kt` | 纯本地 | `validCoverFile`、`cacheCover` |
| 专辑顺序控制 | `verified_albums` 恢复、确认弹窗、查询/取消、错误文案、D4-R1 `ready` | `ui/AlbumControl.kt` | UI → AlbumRules/Service/prefs | `rememberAlbumOrder`、`restoreAlbumOrder`、`albumErrorMessage` |
| 曲库 UI | 网格/详情/分组/排序/搜索、多选播放 | `ui/Collection.kt`、`Listening.kt`、`PlayerApp.kt`、`Transport.kt` | UI → data/Repository/控制器 | `BrowseSnapshot.build`、`onPlay(songs, i)` |
| 资料对话框 | 人工校正（含专辑艺人）、候选查询与保存 | `ui/MetadataDialog.kt` | UI → EnrichmentStore/Service | 字段编辑/校验/CAS 保存 |
| 播放服务 | MediaSession、通知/媒体键、输出切换、自用命令 | `playback/PlaybackService.kt`、`ui/OutputScreen.kt`、`DirectService.kt` | playback → Media3/音频层 | `MediaSession.Callback` 白名单/命令/媒体条目校验 |
| v1.3.0 音乐资料管理页面 | 统计/版本核对/补全/错误封面/待确认/记录/缓存/检查 | **未实现** | 规划：UI → data 层纯函数/仓库 | 规格见 `prep/音乐资料管理页面-产品规格-v1.3.0.md` |

- **依赖规则**：领域规则（`AlbumRules` / `AlbumGrouping` / `MatchRules` / `LibraryOrdering`）应可纯 JVM 测试；UI 不直接拼 SQL；网络实现受限于 `OnlineMetadataService` 内部的白名单 HTTP；**禁止 UI/DAO 隐式决定业务顺序**。
- **已知耦合与待偿技术债**：`AlbumControl` 仍把网络 + prefs + Compose 状态耦合在同一个 Composable（F5 已用代次 token 缓解，未抽成数据层控制器）；`AlbumRules`/`MatchRules`/`LibraryOrdering`/`OnlineMetadataService` 归一化规则分散（F7）；`onlineMetadataService` 的自建端点未接入 `fetchBytes` 白名单；管理页所需 data 层接口（统计、历史、封面检查、缓存清单、检查任务）未建立。

## 5. 领域模型与不变量

```text
TrackEntity (本地标签 + 技术字段)
   │  resolved(TrackEnrichment?)  ← corrections（人工/自动校正，含 albumArtist）
   ▼
AlbumGrouping.index(data) ──► AlbumKey(归一化 album, albumArtist) ──► AlbumIndex（成员）
   │
   ├─ 无核验顺序 ──► AlbumOrdering.local()（disc → track → 文件名自然序 → id）
   └─ 已核验 ──► AlbumOrder(editionId, ids)（唯一完整匹配）──► 相对顺序排序 / 在线行号
```

- **不变量清单**：
  1. 只有**整张专辑唯一完整匹配**才产生在线顺序（`AlbumRules.verify` 返回非 null）；歧义/缺曲/错歌手/多版本一律拒绝。
  2. 人工校正字段不被自动覆盖，自动补全只补空白字段；`albumArtist` 只由人工设置；`supplement` 拒绝非法候选（整条不动）。
  3. 未核验/失败/取消/离线专辑顺序 = ADR-001 本地曲序，且不因在线结果变化；`verified_albums` 只决定成功核验的曲序。
  4. 成员/标签/碟号/曲号变化 → 指纹变化 → 旧缓存不命中；恢复时校验 `edition>0`、ids 无重复且与成员集合一致。
  5. D4-R1：顺序恢复完成前（`ready=false`）不得以任何顺序建队；显示与播放队列同源。
  6. 分组键不含歌曲歌手；`album` 空/占位统一归「未知专辑」；冲突 `albumArtist` 保持分组；展示 `多位歌手`。
  7. 远端字段经 `cleanMetadataField`（≤180、无控制符/双向控制符、无 `/` `\` `://`），歌词经 `cleanLyrics`（≤65536），非法即丢弃/拒绝。
  8. 在线请求只发文字元数据，只发往 HTTPS 白名单主机；重定向手动逐跳 ≤3；不修改源文件。

## 6. 核心数据流

### 6.1 扫描/索引 → 曲库显示

1. `LibraryRepository.scan` 扫描 MediaStore/SAF，`TrackDao.replaceAll` 事务 upsert/delete（`snapshot()` 显式 `ORDER BY id`）。
2. `TrackDao.observeAll()` 返回 `SELECT * FROM tracks`（无排序）→ `LibraryRepository.tracks` 缓存 location 并 `cleanTags()`。
3. `Collection.kt` 把 `enrichments` 叠加为 `data`（`resolved` 含 `albumArtist`）。
4. `AlbumGrouping.index(data)` 建立全量分组索引（搜索过滤不改变分组键）；旧 `group` 键不在索引中时复位到专辑网格（兼容旧 `"专辑名 · 歌手"` 键）。
5. `BrowseSnapshot.build()`：`tab<3` → `LibraryOrdering`；`tab==3` → `albumOrder != null` 按 `ids` 相对顺序，否则 `AlbumOrdering.local()`；歌单/最近按显式 ID。
6. 失败路径：Room 查询异常沿用既有；损坏 `enrichments.json` 备份为 `enrichments.corrupt.json` 并跳过坏条目（`EnrichmentStore`）；`validCoverFile` 失效封面显示占位。

### 6.2 专辑核验 → 顺序应用 → 建队播放

1. 进入专辑详情：`rememberAlbumOrder(members)` 置 `ready=false`、`order=null`；`LaunchedEffect(members)` 在 `Dispatchers.Default` 计算 `AlbumRules.fingerprint(members)`，读 `verified_albums`，`restoreAlbumOrder` 校验后先写 `order` 再置 `ready=true`；异常（非取消）同样置 `ready=true`（`order=null`）。
2. `Collection.kt`：`albumPending = albumView && verified?.ready != true`；未就绪时不渲染曲目/播放栏，显示「正在恢复已核对顺序…」，`current=null`；按钮/行点击禁用。
3. 点「在线曲序 / 重新核对」→ 确认弹窗（仅发送专辑名 + 专辑艺人）→ `request++`、`loading=true` → `OnlineMetadataService.lookupAlbum(members)`（§4 流程）→ `ensureActive()` + `token == request` 才写 `verified_albums[fingerprint] = "editionId,ids..."` 并置 `order`。
4. 成功：`Collection` 按 `AlbumOrder.ids` 相对顺序重排可见 `songs`，行号注入在线 `1..N`；「播放全部/随机/单曲/加入队列」全部取同一 `songs`。
5. 失败：保留旧 `order`（若有），`albumErrorMessage` 显示中文 `<原因>，顺序未变`，不写缓存。
6. 取消：`request++`、`loading=false`；陈旧协程因 token 不匹配不写任何状态。
7. 重新打开/重启：重复步骤 1；D4-R1 保证首帧不出现错误建队窗口。

### 6.3 单曲补全 → 候选 → 人工确认 → 保存

1. `AutoMatch.start`（默认关闭 / 重新开启时）筛选缺失音频项（跳过 DSD 镜像；按 24h 备忘与损坏封面重试规则）；`EnrichmentStore.awaitReady()`。
2. `OnlineMetadataService.enrich`：`require` 中文校验（标题/本地字段）→ 搜索（iTunes 或自建端点）→ 候选字段/时长清洗校验 → `MatchRules.confident` 决定 96 或 ≤89 → 封面只在 `allowCover && coverUrl` 且自建端点未启用时下载（`fetchBytes` 封面白名单）→ LRCLIB 歌词（清洗）→ 生成 `TrackEnrichment`（含 `source/confidence/updatedAt`）。
3. 自动保存：`confidence >= 95` 且 `supplement` 通过（`trackId` 一致；候选字段合法；只补空白；人工/内嵌封面保护；`albumArtist` 不自动写）→ `EnrichmentStore.save` CAS 成功后 `AutoMatch.accept` 清理待确认/journal。
4. 待确认：低于门槛或候选与当前不符 → 进入 `progress.review`；人工在 `MetadataDialog` 核对候选，保存经清洗校验 + CAS，`source` 记「人工确认」。
5. 并发：`EnrichmentStore.save(expected, item)` 在 `Mutex` 内比较旧值；`AutoMatch` `revision` 使旧 worker 结果被丢弃；取消/重试不写陈旧数据（整链待 G3 验证）。
6. 恢复日志：`MatchJournal.put/read/remove`（`ORDER BY id`）；`AutoMatch.restore` 校验行与当前 track/correction 一致后才恢复 unfinished/failures/review，不自动联网。

### 6.4 音乐资料管理页面（v1.3.0 规格已定稿，UI 未实现）

- **规格来源**：产品规格 `prep/音乐资料管理页面-产品规格-v1.3.0.md`（12 条拍板、统计口径与占位判定、EC-01..EC-11 错误封面、匹配记录字段与 500 条/90 天、四阶段「开始检查曲库」、入口与权限、固定中文文案）；UI 规格 `_work/ui.md`（全屏覆盖页、概览卡、`ManageEntryCard`、专辑网格合并表现、D4-R1 加载态）；UX 规格 `_work/ux.md`（根页 + 7 子页、检查任务状态机、确认/取消/失败交互）。
- **规划入口**：曲库「⋮」→「音乐资料管理」（替换「全库在线匹配」）；设置 →「曲库 · 音乐资料管理」（替换「曲库 · 自动匹配资料」）；不新增 Android 权限。
- **规划功能**：M-01 统计（缺歌手/缺专辑/缺封面/缺曲目编号，四项独立计数，`albumArtist` 不抵扣，有效资料单一纯函数）；M-02 专辑版本核对（复用 `verified_albums` 与 `AlbumRules.verify`）；M-03 补全缺失资料（复用 `AutoMatch`/`supplement`）；M-04 检查错误封面（只读自检 EC-01..EC-11，人工封面永不自动删除/替换）；M-05 待人工确认；M-06 查看匹配记录（新增本地历史，与 `corrections`/`matches` 分离）；M-07 管理封面缓存；M-08 开始检查曲库（重扫 → 本地统计 → 错误封面本地检查 → 仅在「允许线上自动匹配」开启时在线补全；单飞、可取消、幂等、不写 `verified_albums`）。
- **本轮状态**：**未实现任何 UI 与新增数据（`coverAlbum`、匹配记录历史表、封面检查/缓存清单接口、检查任务单例状态均未落地）**；`prep/v1.3.0验收测试矩阵.md` M-01..M-08 全部 BLOCKED，列为后续排期。发布说明不得宣称已提供管理页。

## 7. 数据模型、查询契约与迁移

- **表结构与版本**：
  - `localaudio.db`（`AppDatabase`，**version 6**，`exportSchema = true`）：`tracks`、`corrections`（v1.3.0 新增 `albumArtist TEXT NOT NULL DEFAULT ''`）。迁移链 `1→2→3→4→5→6`，`MIGRATION_5_6` 只加列（默认空串）。
  - `match-recovery.db`（`MatchDatabase`，**version 2**，`exportSchema = true`）：`matches`（`candidate_albumArtist TEXT` 新增）；`MIGRATION_1_2` 加列并对存在待确认候选的行回填 `''`；`MatchJournal.read()` 显式 `ORDER BY id`。
- **查询契约**：
  - `TrackDao.observeAll()` = `SELECT * FROM tracks`（**无 `ORDER BY`**）；`TrackDao.corrections()` = `ORDER BY trackId`；`TrackDao.snapshot()` = `ORDER BY id`；
  - 业务排序全部在视图/领域层：`LibraryOrdering`（用户偏好）、`AlbumOrdering.local()`（未核验专辑）、`AlbumOrder.ids`（已核验）、显式 ID 列表（歌单/最近）。
  - DAO 不隐式决定业务顺序；SQLite 物理顺序不作为排序依据（D4/ADR-001）。
- **缓存与本地文件**：
  - `verified_albums`：key = `AlbumRules.fingerprint(members)`（SHA-256，含 `id/durationMs/year/discNumber/trackNumber/album/albumArtist/artist/title/displayName`，按 id 排序）；value = `editionId,id1,id2,...`；恢复校验成员非空、长度 `size+1`、edition>0、ids 无重复且集合一致。旧指纹键清理未实现。
  - `filesDir/covers`：`${trackId}_${sha256}.img` / `${trackId}_${sha256}_repair.img`；孤儿清理未实现（S4）。
  - `enrichments.json`（旧版）：读取兼容并清洗；损坏顶层备份为 `enrichments.corrupt.json`；新写入走 Room `corrections`。
- **迁移与待验证**：`exportSchema=true` 已落地，但 **`app/schemas/` 尚未生成/提交**；Room 5→6 与 MatchDatabase 1→2 迁移测试、旧库升级实测 `[待填]`。

## 8. 顺序与一致性契约

| 场景 | 顺序来源 | 是否改变顺序 | 备注 |
|---|---|---|---|
| 未核验 / 失败 / 取消 / 离线 / 缓存未命中 | `AlbumOrdering.local()`：`discNumber`（`<=0`→1）→ `trackNumber`（缺号排后）→ `displayName` 自然序 → `id` | 否 | UI 文案 `未核对 · 本地曲序`；显示本地碟/曲号，不伪造行号 |
| 核验成功（唯一完整匹配） | `AlbumOrder.ids` 相对顺序 | 是 | 在线行号 `1..N`；显示与队列同源 |
| 已有缓存，恢复中 | 不渲染；`ready=false` | — | 显示「正在恢复已核对顺序…」，禁止建队（D4-R1） |
| 已有缓存，重新核对失败 | 保留旧在线序 | 否 | 文案 `…，顺序未变`；不写新缓存；无 TTL（L5） |
| 成员/标签/碟号/曲号变化 | 指纹变化 → 回落本地曲序 | 是（安全回落） | 旧缓存不命中；重新核对后恢复在线序 |
| 重启/强杀/重扫 | 同上述（缓存恢复 + 指纹） | 否（无变化时不改变） | 待真机验证（G6） |
| 专辑页 vs 详情/播放页/队列 | 同一 `songs` / `data` / `enrichments` | — | `RecordHeader` 与卡片使用 `AlbumGrouping` 展示 |

- 多界面一致性：专辑网格、详情头部（`Listening.kt` `RecordHeader`）、播放页/迷你条/队列（`PlayerApp.kt` `playbackInfo`、`Transport.kt`）均读取 `resolved`（含 `albumArtist`）；专辑名/艺人展示统一经 `AlbumGrouping`。
- 通用列表：歌曲/文件夹/歌手仍按用户偏好 `LibraryOrdering`；歌单/最近按显式 ID；不受专辑顺序改动影响。

## 9. 外部集成与信任边界

- **iTunes**：`https://itunes.apple.com/search|lookup`；外发专辑名 + 专辑艺人（lookup）或标题/艺人/专辑/时长（enrich）；HTTPS；总预算 12s，单次 connect ≤6s/read ≤9s；body ≤4 MiB；重定向手动 ≤3 跳；仅 `itunes.apple.com`（元数据）/`mzstatic.com`（封面）及子域，443 端口，拒绝 userInfo/ref/IP 字面量。
- **LRCLIB**：`https://lrclib.net`；外发曲名/艺人/专辑/时长；主机白名单 `lrclib.net` 及子域；同一 `fetchBytes`。
- **可选自建端点**：用户配置的 HTTPS 根地址 + `/v1/candidates`；校验 `https && userInfo==null && query==null && ref==null`；响应 ≤65536 B；`server/metadata.py` 输出 `clean_field` 清洗（≤180、去控制符/双向控制符、`/` `\` → 空格）与输入 `validate`（拒 `://`、控制字符、超长）。**该路径未接入 `fetchBytes` 白名单/重定向策略，待核对（GAP）**。
- **响应清洗/限长**：`cleanMetadataField`（字段 ≤180，拒控制符/双向控制符、`/` `\` `://`）；`cleanLyrics`（≤65536，去控制符/双向控制符，保留换行/制表，截断不拆代理对）；非法远端字段整条候选丢弃；`supplement`/`save` 前同样校验。
- **取消语义与异常恢复**：`CancellationException` 在所有 `try/catch` 中重抛；`AlbumControl` 代次 token 丢弃陈旧结果；`fetchBytes` 读取循环 `ensureActive()`；`downloadCover` 取消重抛、失败返回空串且不破坏旧封面（取消后可能残留临时/新文件，S5 遗留）。
- **安全状态**：S1/S2/S3 均已改代码，**源码确认-未动态验证**；S4 部分修复；S5 部分处理；详见 `METADATA_MATCHING.md` §8。

## 10. 可扩展性与演进（到 v2.0）

- **新增匹配来源/多源融合**：`OnlineMetadataService` 的 `enrich` 已按 `endpoint` 二选一（iTunes 或自建）；后续可抽 `MetadataSource` 接口与融合排序，`allowedEndpoint` 需支持按来源白名单扩展；专辑核验保持「唯一完整匹配才应用」不变量。
- **管理页如何避免成为第二个 UI 业务逻辑层**：统计、错误封面判定、匹配记录写入、封面检查/缓存清单、检查任务状态机应作为 data 层纯函数/仓库（规格要求「有效资料」与 `AutoMatchDialog` 复用同一纯函数；UI 只读汇总、不直接扫磁盘/开 DB）；`coverAlbum` 与历史表按规格作为 DB v7 或等价迁移，`exportSchema` 与迁移测试同步。
- **归一化统一**：把 `MatchRules`/`AlbumRules`/`LibraryOrdering`/`OnlineMetadataService` 的文本规则抽为共享 `MatchText`（F7），为繁简/变音折叠（L3）与多艺人分隔符统一留扩展点；展示自然排序 `NaturalText` 与匹配归一化保持分离。
- **顺序控制**：把 `AlbumControl` 的状态机抽为可 JVM 测试的 `AlbumOrderController`（`ready/order/loading/message` + 代次），并补旧指纹键清理；`AlbumOrdering` 已作为纯函数可直接扩展缺号/并列规则。

## 11. 测试策略与证据六档

- **六档**（与 `CHENGYIN_PROGRESS.md` 一致）：已实现（代码位置，工作树）、已编译（Gradle 产物 + SHA-256）、JVM 测试（`tools/*Check.kt`、harness、`server/test_metadata.py`）、模拟器测试（Android 14+ AVD/探针）、真机测试（OPPO 等实机安装包）、物理硬件验证（LINK20 USB DAC 等）。
- **当前状态（2026-12-27）**：仅「已实现」有代码位置证据；已编译/JVM/模拟器/真机/物理硬件全部 `—`（未运行）。详见 `CHENGYIN_PROGRESS.md` §2。
- **回归门禁（D1/D2/D3/D4）**：独立测试目录 `bash harness/gate/run-gate.sh`（5 项：`GATE-D1-T1d`、`GATE-D1-T1e`、`GATE-D2-T8a2`、`GATE-D3-T8f`、`GATE-D4-DAO`）；当前 v1.3.0 上 `[待填]`；harness 需同步更新（`src-copy` 冻结 v1.2.4、`sqlite_order_evidence.py` 写死旧 SQL、S2 白名单与本地 http mock 兼容、F3/F4/专辑分组/S1/S2/S3 新门禁）。
- **既有 JVM 检查**：`TrackQueueCheck`、`CandidateCheck`、`SpectrumCheck`、`DsdCheck`、`MeterCheck`、`SortingCheck`、`AlbumCheck`、`CoverCheck`；`server/test_metadata.py`；均需在 v1.3.0 快照重跑并记录命令/exit code/日志（G7）。
- **模拟器/真机**：RS-1..RS-6、D4-R1、M-01..M-08（管理页未实现）、TC-S1/S2/S3、U1–U6（签名）。
- **证据归档**：独立测试目录 `evidence/`（门禁日志、SQLite 证据、harness 输出）；仓库内 `docs/VERIFICATION.md`、`CHENGYIN_PROGRESS.md` 只登记已执行结果；测试计划见 `docs/history/v1.3.0-TEST-PLAN.md`。

## 12. ADR 索引

| ADR | 标题 | 状态 | 链接 |
|---|---|---|---|
| ADR-001 | 未核验专辑的本地顺序口径（D4） | 已采用（方案 A），待回归 | [adr/ADR-001-album-local-order.md](../adr/ADR-001-album-local-order.md) |
| （规划） | 跨地区容错与错误模型（D1/D2/D3） | 实现于 `OnlineMetadataService.lookupAlbum`，未单独立 ADR | [METADATA_MATCHING.md](../METADATA_MATCHING.md) §4 |
| （规划） | 外部服务信任边界与字段约束（S2/S3） | 实现于 `MatchRules` / `fetchBytes`，未单独立 ADR | [METADATA_MATCHING.md](../METADATA_MATCHING.md) §8 |
| （规划） | 发布签名 A1/A2 | 待维护者核对指纹后决定 | [RELEASE_CHECKLIST_130.md](RELEASE_CHECKLIST_130.md) §9 |

## 13. 未决问题

| 编号 | 问题 | 影响 | 负责人 / 期限 |
|---|---|---|---|
| Q1 | 发布签名 A1/A2 决定（旧 debug keystore 指纹 `856cabff…7a8e` 与官方 v1.2.4 APK 核对；U1 实测） | 老用户能否覆盖升级、是否需卸载重装并丢数据 | 维护者 / 发布前（`[待填]`） |
| Q2 | 音乐资料管理页面 UI 排期与实现（M-01..M-08 全部 BLOCKED） | v1.3.0 是否宣称提供管理页；发布范围 | 主理人 / 后续版本（`[待填]`） |
| Q3 | 自建 `/v1/candidates` 端点是否纳入 `fetchBytes` 白名单/重定向策略 | 自建服务可用性与 S2 一致性 | 主控 / 待定 |
| Q4 | S4/S5 剩余项（孤儿清理、429/5xx 退避、取消后封面清理）与旧指纹键清理 | 安全/可靠性细节；是否需要书面豁免 | 主理人 / 待定 |
| Q5 | F7 归一化统一与 L3 繁简/变音 | 匹配召回（安全失败但可能漏配） | 后续版本 |
| Q6 | `app/schemas/` 提交、迁移测试、旧库升级实测 | F6 关闭条件 | 构建后执行（`[待填]`） |

## 14. 变更记录

| 日期 | 快照（版本/commit） | 变更摘要 | 作者 |
|---|---|---|---|
| 2026-12-27 | v1.3.0 / 工作树（未提交；基线 `aaf8028`） | 首次成文：v1.3.0 架构/领域/数据/顺序/安全/管理页规格（管理页 UI 未实现，列为后续） | docs-release |
