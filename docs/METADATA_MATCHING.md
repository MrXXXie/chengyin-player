> 历史记录，状态仅对应文内版本。最新验收范围见 [整合矩阵](history/ACCEPTANCE_155.md)。

# 澄音 · 音乐资料匹配与顺序保护设计（v1.3.0）

> 状态：**v1.3.0 文档定稿（对应工作树，未提交、未构建、未跑门禁/真机）**。本文描述设计与当前代码实现；凡标注「待验证 / `[待填]`」的结论尚未执行。
> 关联：[ADR-001](adr/ADR-001-album-local-order.md) · [DESIGN-v1.3.0](history/DESIGN-v1.3.0.md) · [RELEASE_CHECKLIST](history/RELEASE_CHECKLIST_130.md) · [CHENGYIN_PROGRESS](../CHENGYIN_PROGRESS.md) · [v1.3.0-TEST-PLAN](history/v1.3.0-TEST-PLAN.md)

---

## 1. 目的与范围

- **覆盖**：专辑在线核验与顺序（`AlbumRules` / `AlbumControl` / `OnlineMetadataService.lookupAlbum`）、专辑分组（`AlbumGrouping`）、单曲资料补全（`AutoMatch` / `enrich`）、人工校正（`MetadataDialog` / `EnrichmentStore`）、封面缓存与下载（`CoverCache` / `downloadCover`）、远端字段清洗（`MatchRules.cleanMetadataField/cleanLyrics`）、顺序保护（ADR-001 / D4-R1）、安全检查（S1/S2/S3），以及音乐资料管理页面中匹配相关部分的规格引用。
- **不覆盖**：音频解码 / USB DAC 直通 / DSP / 播放队列算法（见 `docs/VERIFICATION.md`）；音乐资料管理页面 UI 实现（**产品规格已定稿，UI 未实现**，见 §6.8）；签名流程（见 `RELEASE_CHECKLIST_130.md` §9）。
- **读者**：主开发、测试、安全、后续维护者。
- **最后核对快照**：2026-12-27，`v1.3.0` / versionCode 15 工作树（基线 `v1.2.4` / `aaf8028`；v1.3.0 改动未提交）。

## 2. 业务规则与优先级（Source of Truth）

- **硬规则（用户原文）**：「**没有匹配上正确的在线专辑，绝对不能自行排序。**」「**匹配不上就保持原顺序。**」
  - v1.3.0 对「原顺序」的正式定义见 [ADR-001](adr/ADR-001-album-local-order.md)：未核验/失败/取消/离线专辑 = 本地 `discNumber`（`<=0` 视为 1）→ `trackNumber`（缺号排后）→ 文件名自然序 → `id` 的显式稳定顺序；不使用标题序，不使用在线推断。
- **数据来源优先级（高 → 低）**：
  1. **人工校正**（`corrections` 中来源含「人工确认」的字段；`origin(field)` 逐字段判断）——任何自动流程都不得覆盖；
  2. **本地标签**（FLAC/ID3/WAV 等解析并 `cleanTags()`）；
  3. **已核验在线顺序**（仅当整张专辑唯一完整匹配，存于 `verified_albums` 的 `editionId + ids`）；
  4. **自动补全**（`supplement`：只填空白字段、候选 `confidence >= 95`、通过清洗与专辑一致性校验）；
  5. **默认展示顺序**（未核验专辑 = ADR-001 本地曲序；其他列表 = `LibraryOrdering` 的显式用户排序偏好）。
  - 冲突时：人工 > 本地/在线顺序（`verified_albums` 只决定曲序，不覆盖人工字段）；自动补全只在字段为空时写入；已核验顺序在成员/标签/指纹变化后失效。
- **人工校正保护规则**：
  - 字段：`title / artist / album / albumArtist / coverFile / coverUrl / lyrics*` 与字段级来源 `source`（`字段|标题=…|歌手=…|专辑=…|封面=…|专辑艺人=…`）。
  - `EnrichmentStore.save(expected, item)` 使用 CAS：`get(trackId) == expected` 才写入；并发/陈旧写入返回 `false` 或抛中文校验异常。
  - `supplement` 只写空字段；人工封面不替换（同 URL 修复除外）；`hasEmbeddedArt` 时不写封面；`albumArtist` **永不**由自动补全写入（iTunes 歌曲歌手不是专辑艺人）。
  - 人工保存前由 `MetadataDialog` 调 `cleanMetadataField/cleanOptionalField` 校验，不合法显示中文提示并不保存。

## 3. 术语与领域模型

| 术语 / 实体 | 代码位置 | 关键字段 | 不变量 |
|---|---|---|---|
| `TrackEntity` | `data/TrackEntity.kt` | `id / title / artist / album / albumArtist / durationMs / trackNumber / discNumber / year / displayName / location / folder / hasEmbeddedArt / …` | 本地标签清洗后使用；原始音频不被修改 |
| `TrackEnrichment`（`corrections`） | `data/OnlineMetadata.kt`（Room 实体） | `trackId(PK)`、`title/artist/album/albumArtist/coverUrl/coverFile/lyricsPlain/lyricsSynced/lyricsSource/source/confidence/updatedAt` | v1.3.0 新增 `albumArtist`；空白字段不覆盖本地值；`hasCover = coverFile.isNotBlank() && validCoverFile(coverFile)` |
| `AlbumEdition / AlbumSong / AlbumOrder` | `data/AlbumRules.kt` | `AlbumEdition(id, album, artist, year, count)`；`AlbumSong(title, artist, ms, disc, number)`；`AlbumOrder(edition, ids)` | `ids` 只含本地曲目 id，长度 = 专辑曲数；只在唯一完整匹配时产生 |
| `AlbumKey / AlbumIndex / AlbumGrouping` | `data/AlbumGrouping.kt`（新增） | `AlbumKey(album, albumArtist)` 归一化；`encode()` 为长度前缀 `${album.length}:$album$albumArtist`；`AlbumIndex.keyOf/members/keys` | 歌曲歌手 `artist` **永不**入分组键；空/占位专辑统一归 `AlbumKey.UNKNOWN("未知专辑","")` |
| `MatchEntry`（match-recovery journal） | `data/MatchDatabase.kt` | `id(PK)/location/size/title/artist/album/revision/queued/failure/@Embedded(prefix="candidate_") TrackEnrichment?` | MatchDatabase v2：新增 `candidate_albumArtist`；`read()` 显式 `ORDER BY id` |
| 音乐资料管理页面（v1.3.0 规格） | **UI 未实现**；规格见 `prep/音乐资料管理页面-产品规格-v1.3.0.md` | 统计、匹配记录、错误封面规则、封面缓存；`coverAlbum`、历史表为**设计新增、未实现** | 本轮不新增实体；规格要求单一事实来源 `EffectiveMetadata` |

- **聚合边界与归属**：专辑顺序属于「专辑视图 + `AlbumControl` + `verified_albums`」；`AlbumRules` 是核验/指纹纯函数；`AlbumOrdering`（`data/LibraryOrdering.kt`）是未核验本地曲序的唯一实现；`AlbumGrouping` 是专辑分组键与展示名的唯一实现（`Collection.kt` / `Listening.kt` 共用）。
- **上下文映射**：本地标签/SAF 扫描 → `LibraryRepository.tracks`（清洗）→ `enrichments` 叠加（`resolved`）→ `AlbumGrouping.index`（分组）→ `BrowseSnapshot.build()`（排序/过滤）→ UI / 播放队列（`onPlay(songs, i)` 使用同一 `songs` 列表，显示与队列同源）。

## 4. 专辑在线匹配流程

### 4.1 资格与输入

- `AlbumRules.eligible(tracks)`（`data/AlbumRules.kt`）：`tracks` 非空，且对每首曲目：
  - `album`、`artist(t)`、`performer(t)`、`title` 均为 `known`（非空、不以「未知」开头、不是 `<unknown>`/`未分类`/`—`）；
  - `MatchRules.safe(t.album)` 为真（≤180 字符、不含 `/` `\` 与控制符）；
  - `safeArtist(artist(t))`：先把艺人按 `MatchRules.artists()` 拆成多位，每位 `MatchRules.safe`（`A / B` 通过，无空格 `AC/DC` 仍拒）；
  - `durationMs > 0`。
- 艺人取值：`artist(t) = 有效 albumArtist 优先，否则有效 artist`；`performer(t) = 有效 artist 优先，否则有效 albumArtist`（仅 ALBUMARTIST 标签的文件可用）。
- 查询词：`albumName = 首个有效 album`；`albumArtist = AlbumRules.albumArtist(local)`（唯一非空 `albumArtist` 优先；否则仅当全体曲目 `performer` 去重后唯一时取该艺人；冲突/多表演者返回空串，fail-closed）；`query = (albumName + " " + MatchRules.artistQuery(albumArtist)).trim()`，其中 `artistQuery` 把 `" / "` 换成 `" & "`。
- 规范化：`AlbumRules.key` = NFKC + trim + lowercase + 空白折叠；`artistKey` = 按 `MatchRules.artists` 拆分后排序并以 `\u0001` 连接（集合比较）；**繁简/变音仍不折叠（L3/F7 已知限制）**；`LibraryOrdering` 的 `NaturalText` 仅用于展示排序，不参与匹配归一化。

### 4.2 Storefront（地区商店）选择

- 地区顺序（`LinkedHashSet`，去重）：查询词含日文假名（`[ぁ-ヿ]`）→ `JP`；含中文（`[一-鿿]`）→ `TW`；`Locale.getDefault().country`（两位字母）→ 设备地区；最后 `US`。
- 每个地区：`GET https://itunes.apple.com/search?term=<query>&entity=album&limit=50&country=<CC>`；核对候选后再 `GET https://itunes.apple.com/lookup?id=<collectionId>&entity=song&limit=200&country=<CC>`。
- **跨地区策略（D1/D2 修复后）**：
  - 每个地区独立 `try/catch`：本地区搜索/核验异常记录 `lastError` 后继续下一地区；`CancellationException` 一律重抛。
  - 本地区无候选（`candidates.isEmpty()`）→ 继续；候选数 > 4 → 记 `tooMany` 并继续；候选核验逐个 `try/catch`，异常记入 `lastError` 并跳过该候选。
  - 本地区 `verified.size > 1` → 记 `ambiguous` 并继续（后续地区即使找到唯一版本也不采用：全局存在歧义则拒绝）；`verified.size == 1` 且无 `ambiguous` → 返回该结果。
  - 循环结束：`ambiguous` → `IllegalStateException("匹配到多个版本")`；最近错误为 `IllegalArgumentException` → 其消息（非空）或 `"书目信息异常"`；为 `IOException` → `IOException("在线曲目表暂不可用")`；`tooMany` → `IllegalStateException("同名版本过多")`；本地请求全失败（`responses == 0 && last != null`）→ `IOException("在线曲目表暂不可用")`；否则 `IllegalStateException("未找到专辑信息一致的版本")`。
- 取消/超时/总时限：`lookupAlbum` 有总预算 `TOTAL_BUDGET_MS = 12_000`；每次 `fetch` 把剩余预算裁进 connect/read 超时（connect ≤ 6000ms、read ≤ 9000ms）；`ensureActive()` 配合取消。**429/5xx 指数退避重试未实现（S5 遗留）**。

### 4.3 候选过滤与曲目表核验

- `edition(o)`：`collectionName`/`artistName` 通过 `cleanMetadataField`，否则丢弃该候选；`id = collectionId`、`year = releaseDate.take(4)`、`count = trackCount`。
- `matches(local, edition)`：`edition.id > 0`；`local.size == edition.count`；`eligible(local)`；每首 `key(album) == key(edition.album)`；`year <= 0 || year == edition.year`（L1 严格年）；`albumArtistMatches`：
  - 线上 `artistKey(artistName)` 等于任一本地 `artist(t)` 的集合 → 匹配；
  - 本地 `performer` 去重数 > 1（合辑/多表演者）且线上艺人等于其中一位 → 匹配；
  - 线上艺人是合辑标记（`various artists/various/va/群星/群星合集/合辑`）且本地 `artist` 为合辑或 `performer` 多表演者 → 匹配；
  - 否则不匹配（错歌手仍拒绝，T3a/T3b 行为保持）。
- `verify(local, edition, online)`：`matches` 且曲数一致；按 `disc` 分组必须为 `1..N` 连续碟；每碟按 `number` 排序后必须为 `1..M` 连续且 `ms > 0`；构造「在线槽位 → 本地曲目」二分图，边条件：`|local.durationMs − song.ms| <= 2000`、标题 `key` 相等、`artistKey(performer(local)) == artistKey(song.artist)`。
  - **F3 消歧**：先求最大匹配并判定**唯一完美匹配**（Kuhn 匹配 + 交替有向图判环：存在环即存在第二个完美匹配）；唯一则直接返回 `AlbumOrder(ids)`。
  - 若无完美匹配 → `null`（缺曲/错歌手/时长不符严格拒绝）。
  - 若基础完美匹配不唯一 → 依次用 `discNumber <= 0 || discNumber == song.disc` 过滤边，再判唯一；仍不唯一 → 加上 `trackNumber <= 0 || trackNumber == song.number` 过滤，再判唯一；**仍不唯一则返回 `null`（二义性拒绝，绝不任选）**。
  - 多版本：同区 `verified.size > 1` 记 `ambiguous` 并拒绝；候选数 > 4 记 `tooMany` 并拒绝。
- 缺曲、碟号异常、本地无碟号/曲号（`<=0` 视为通配）、多碟同名同时长：按上面规则处理；无本地碟号可消歧时二义性拒绝（安全）。

### 4.4 结果应用与持久化

- `AlbumOrder(edition, ids)`：`ids` 为在线顺序对应的本地曲目 id（碟 1 曲 1 → … → 碟 N）；不携带 edition 元数据（展示仅用 editionId 与 ids 数量）。
- 界面状态机（`ui/AlbumControl.kt`）：`ready=false`（恢复中）→ 完成指纹计算/读 prefs/校验 → `ready=true`；`确认弹窗`（仅把本张专辑名和专辑艺人发至 Apple iTunes；整张逐一匹配才排列，保留原文件）→ 确认后 `request++`、`loading=true` → 成功写 `verified_albums[指纹] = "editionId,id1,id2,…"` 并 `order = result`；失败保留旧 `order` 并显示 `<中文原因>，顺序未变`；取消（`取消查询`）`request++`、`loading=false`，旧协程因 token 不一致不写任何状态。
- 持久化：`verified_albums` SharedPreferences，key = `AlbumRules.fingerprint(members)`（SHA-256；含 `id/durationMs/year/discNumber/trackNumber/album/albumArtist/artist/title/displayName`，按 id 排序），value = 逗号分隔的 `editionId + ids`。失效：任一字段/成员变化 → 指纹不同 → 不命中；恢复校验 `restoreAlbumOrder` 要求成员非空、长度 `members.size + 1`、`edition > 0`、ids 无重复且集合相等。**旧指纹键清理未实现（F5 遗留）**。
- 音乐资料管理页面的「专辑版本核对」规格要求复用同一 `verified_albums` 读写与 `AlbumRules.verify` 流程（**UI 未实现**）。

### 4.5 失败路径与文案

| 失败场景 | 代码位置 | 用户可见文案（中文） | 是否改变顺序 | 是否写缓存 | 回归用例 |
|---|---|---|---|---|---|
| 资格不足（缺专辑/艺人/歌名/时长，或含不支持字符） | `OnlineMetadataService.lookupAlbum` `require(eligible)` | `请先补齐专辑、艺人、歌名和时长`（`*，顺序未变`） | 否 | 否 | T1e 类 |
| 本地无有效专辑艺人（冲突/多表演者且无 albumArtist） | `AlbumRules.albumArtist` 返回空 | 查询词仅专辑名；不匹配则中文失败 | 否 | 否 | F4 / 合辑 |
| 首地区无候选 | `lookupAlbum` 循环 | 若全部无结果 → `未找到专辑信息一致的版本，顺序未变` | 否 | 否 | T1a–c |
| 首地区核验失败，后续地区成功 | `lookupAlbum` per-country `try/catch` | 成功 → `iTunes · <id> · 已核对 N 首` | 是（应用在线序） | 是 | T1d |
| 全部地区核验失败 | 同上 | `未找到专辑信息一致的版本，顺序未变` | 否（保留旧 `order`） | 否 | T2b/T3a/T4* |
| 网络失败/超时/拒连（全部地区） | `fetch`/`httpGet` → `IOException` | `在线曲目表暂不可用，顺序未变` | 否 | 否 | T8a/T8a2/T8c |
| 同区/全局多个可核验版本 | `ambiguous` | `匹配到多个版本，顺序未变` | 否 | 否 | T1e/T1f |
| 候选过多（> 4） | `tooMany` | `同名版本过多，顺序未变` | 否 | 否 | T2d |
| 缺曲/碟号异常/错歌手/曲数不符 | `AlbumRules.verify` 返回 `null` | `未找到专辑信息一致的版本，顺序未变` | 否 | 否 | T2b/T3a/T4b* |
| 响应书目数量不一致 | `require(results.length() == resultCount)` | `书目数量与结果不一致，顺序未变`（经 per-country 后可能汇总为其他中文错误） | 否 | 否 | T8f |
| 响应字段含非法字符/超长/控制符 | `cleanMetadataField` 返回 `null` | 候选被丢弃；无候选则 `未找到专辑信息一致的版本，顺序未变` | 否 | 否 | S3 用例 |
| 取消查询 | `request++`/`ensureActive` | 回到未核验/旧已核验状态（不追加「顺序未变」提示） | 否 | 否 | T8d |
| 网络/解析异常的英文模板（如 `Failed requirement.`） | `albumErrorMessage` 过滤 | 中文回退 `核对失败，顺序未变` / `在线曲目表暂不可用，顺序未变` | 否 | 否 | T8f / `GATE-D3-T8f` |

## 5. 顺序契约（显示、队列、重启、重扫）

- **未核验/失败/取消/离线/缓存未命中**：`AlbumOrdering.local()`：`discNumber`（`<=0` → 1）升序 → `trackNumber > 0` 数值升序（缺号排后）→ `displayName` 自然序 → `id` 升序（`data/LibraryOrdering.kt`；ADR-001）。
- **核验成功**：仅唯一完整匹配时应用 `AlbumOrder.ids`；`Collection.kt` 按 `ids` 相对顺序重排当前可见曲目（搜索子集也保持相对顺序）；行号为在线 `1..N`；显示与队列同源（`onPlay(songs, i)` 传入的就是排序后的 `songs`）。
- **重新核对失败**：保留旧已验证在线序，文案 `…，顺序未变`（ADR-001 §2.5；无 TTL，L5 已知限制）。
- **通用列表排序边界**：`tab < 3`（歌曲/文件夹/歌手）用 `LibraryOrdering(sort)` 按用户偏好显式排序；歌单（`tab == 4`）按保存的 ID 顺序；最近播放（`tab == 5`）按显式 ID 顺序；专辑页（`tab == 3`）由 4.4 与 ADR-001 负责，不参与 `LibraryOrdering`。
- **数据库排序契约**：`TrackDao.observeAll()` = `SELECT * FROM tracks`（已移除 `ORDER BY title`）；`TrackDao.corrections()` = `ORDER BY trackId`；`TrackDao.snapshot()` = `ORDER BY id`；`MatchJournal.read()` = `ORDER BY id`。**禁止用 DB 物理顺序/隐式排序决定业务顺序。**
- **重启/重扫/成员变化/标签变化**：指纹包含 `discNumber/trackNumber/albumArtist` 等字段；成员或标签变化 → 缓存 miss → 回落本地曲序直到重新核验。D4-R1：恢复完成前（`ready=false`）不渲染曲目/播放栏，显示「正在恢复已核对顺序…」，禁止建队。
- **与播放队列一致性**：「播放全部」「随机播放」、单曲点击、加入队列均使用同一份 `songs`；`ready=false` 时全部禁用；`BrowseSnapshot` 的排序同时驱动行号与 `onPlay` 列表。

## 6. 单曲资料补全（AutoMatch）与人工校正

- **队列范围与触发**：`AutoMatch`（`data/AutoMatch.kt`）默认关闭（`matching.enabled=false`）；启用后按当前曲库队列查询；重试可指定；`cancel()` 递增 `revision` 并取消 worker，具体取消语义沿用既有实现（**整链端到端未跑，G3**）。恢复 journal 后不会自动联网。
- **置信门槛**：候选 `confidence >= 95` 才进入自动保存（`supplement` 要求 `confidence >= 95`）；`MatchRules.confident`（标题/艺人/专辑/时长严格归一化相等）给 96；否则 ≤89 进入待确认，不自动写入。
- **字段级保护**：`supplement(track, old, candidate)` 只补空白字段；人工封面只允许同 URL 修复；内嵌封面优先；人工字段与来源保留；**`albumArtist` 不由自动补全写入**；空标题可采纳干净候选标题（来源记为候选 source）。人工来源由 `origin(field)` 含「人工」判定；内嵌封面优先（`hasEmbeddedArt`）。
- **并发/陈旧写入保护**：`EnrichmentStore.save(expected, item)` 在 `Mutex` 内比较 `get(trackId) == expected`（CAS），否则返回 `false`；`updatedAt` 随写入更新；`AutoMatch.accept(trackId)` 移除待确认/未完成/失败记录并异步清理 journal。
- **恢复日志（match-recovery）**：`MatchDatabase`（`match-recovery.db`）实体 `MatchEntry`，`matches` 表；`put` 覆盖、`remove` 清理；`MatchJournal.read()` 显式 `ORDER BY id`；v2 迁移新增 `candidate_albumArtist`。**MapJournal 恢复/清理与升级兼容待验证（F6/G3）**；历史行（v2 迁移）回填 `candidate_albumArtist=''`。
- **人工校正对话框**：`ui/MetadataDialog.kt` 字段：标题、歌手、专辑、**专辑艺人**（新增），并显示原值/旧值/候选值；「采用专辑艺人 · X」快捷填充（当歌手为空）；从本机选封面；保存时先过 `cleanMetadataField/cleanOptionalField`（中文错误提示），再 `EnrichmentStore.save` CAS；`origin` 逐字段记录「人工确认」。`TrackEnrichment.albumArtist` 默认 `""`，`origin("专辑艺人")` 读取；`resolved()` 已叠加 `albumArtist`，`Collection.kt`/`PlayerApp.kt`/`Transport.kt` 使用校正后的 `albumArtist`。
- **数据库**：`AppDatabase` Room **5 → 6**：`ALTER TABLE corrections ADD COLUMN albumArtist TEXT NOT NULL DEFAULT ''`；`MatchDatabase` **1 → 2**：`ALTER TABLE matches ADD COLUMN candidate_albumArtist TEXT` + 对存在待确认候选的行回填 `''`；两者 `exportSchema = true`（**schema JSON 尚未生成/提交**）。
- **已知缺口与风险**：F4/F5/F6 已改代码待回归；G3 AutoMatch 整链未跑；L6 legacy 单条坏类型已改为丢弃该条（代码已改，待回归）。

### 6.8 音乐资料管理页面（规格已定稿，UI 未实现）

- 产品规格：`prep/音乐资料管理页面-产品规格-v1.3.0.md`（12 条拍板结论、统计口径、EC-01..EC-11 错误封面、匹配记录字段与 500 条/90 天上限、四阶段检查曲库、入口与权限、固定文案表）。
- UI 规格：`_work/ui.md`（全屏覆盖页、概览卡、`ManageEntryCard`、专辑网格/详情合并表现、D4-R1 加载态）；UX 规格：`_work/ux.md`（根页 + 7 子页、检查任务状态机、统计筛选、待确认、错误封面、匹配记录、封面缓存、顺序加载态）。
- **本轮未实现任何管理页 UI**；管理页所需新增数据（`coverAlbum`、匹配记录历史表、封面检查/缓存清单接口、检查任务单例状态）未落地；列入后续排期。`prep/v1.3.0验收测试矩阵.md` M-01..M-08 全部 BLOCKED。

## 7. 封面缓存策略

- **位置与命名**（`data/CoverCache.kt`）：`filesDir/covers`，`${trackId}_${sha256(bytes)}.img`；同字节修复时轮流用 `${trackId}_${digest}_repair.img`（避免 Compose/位图 LRU 键不失效、也避免反复重试累积版本）；临时文件 `cover_*.tmp` 同目录。
- **写入流程**：`cacheCover(dir, id, bytes, previousPath)`：校验字节数 257..8388608 → 同目录临时文件写入 → `validCoverFile(tmp)` → 计算 SHA-256 → `Os.rename` 原子重命名 → `finally` 删除临时文件；失败抛异常。`downloadCover` 失败返回 `""` 且不破坏旧封面（取消时重抛 `CancellationException`）。
- **校验规则**（`validCoverFile`）：路径非空且是普通文件；大小 257 B..8 MiB；`ImageDecoder` 完整解码成功（`setOnPartialImageListener { false }`，拒绝截断/部分图）；`min(width,height) >= 64` 且 `max(width,height) <= 8192`；否则无效。`TrackEnrichment.hasCover` 已改为基于 `validCoverFile`（S4 部分修复）。
- **来源优先级**：内嵌封面（`hasEmbeddedArt`）优先显示；人工封面（`origin("封面").contains("人工")`）不被自动替换（只允许同 URL 修复）；自动封面来源候选 `source`；无封面时占位图。`supplement` 的 `art` 条件要求：无内嵌、非人工或同 URL 修复、当前无有效封面、候选有效、URL 兼容且专辑名一致（`MatchRules.artwork`）。
- **缓存清理**：**孤儿/未引用清理未实现**（S4 剩余）；管理页「管理封面缓存」为规格功能，**UI 未实现**。
- **重定向/URL 白名单/超时（S2）**：`fetchBytes`：`instanceFollowRedirects = false`；手动逐跳最多 `MAX_REDIRECTS = 3`；仅 https、端口 443 或缺省、拒绝 userInfo/ref、拒绝 IP 字面量与含 `:`/`[` 的 host；封面主机白名单 `mzstatic.com`（含子域）；元数据主机白名单 `itunes.apple.com`、`lrclib.net`（含子域）；大小上限封面 8 MiB、元数据 4 MiB、自建端点响应 64 KiB；超时封面 connect 8000/read 12000ms；测试缝 `-Dcy.itunes.base` 仅指向 localhost 的 http 时放行。`normalizeCoverUrl` 用同一 `allowedEndpoint(cover=true)`，只接受 http(s) 白名单 URL（http 不再自动升级，直接拒绝）。**动态验证待执行（G5/TC-S2）。**

## 8. 外部服务、隐私与安全边界

| 服务/端点 | 用途 | 外发字段 | 协议/超时/大小上限 | 重定向/主机限制 | 字段清洗限长 | 失败降级 |
|---|---|---|---|---|---|---|
| Apple iTunes Search / Lookup（`itunes.apple.com`） | 专辑在线核验与曲序；单曲候选（标题/艺人/专辑/时长）与封面 URL | 专辑名 + 专辑艺人（lookup）；标题/艺人/专辑/时长（enrich）；封面下载只发 URL 请求 | HTTPS；总预算 12s；lookup connect ≤6s/read ≤9s；body ≤4 MiB；封面 ≤8 MiB | 手动逐跳 ≤3；仅 `itunes.apple.com`（元数据）/`mzstatic.com`（封面）及其子域；https + 443；拒 IP/userInfo/ref | `cleanMetadataField` ≤180；`cleanLyrics` ≤65536；拒 `/` `\` `://` 与控制符/双向控制符 | 候选丢弃/异常记入 `lastError`；失败保留原顺序与旧缓存；不写错误顺序 |
| LRCLIB（`lrclib.net`） | 歌词（同步/纯文本） | 曲名、艺人、专辑、时长 | HTTPS；同一 `fetchBytes` 限长；body ≤4 MiB | 主机白名单 `lrclib.net`（含子域）；手动逐跳 ≤3 | 歌词 `cleanLyrics` ≤65536；字段 `cleanMetadataField` ≤180 | 无歌词时留空；不影响播放与顺序 |
| 可选自建 HTTPS `/v1/candidates`（`server/`） | 用户填根地址后替代 iTunes 候选（MusicBrainz 代理） | 标题/艺人/专辑/时长 | 仅 https URL，无 query/ref/userInfo；响应 ≤65536 B；服务端 `MAX_FIELD_CHARS=180`，响应 ≤60000 B | 服务端未实现主机白名单/重定向策略（调用方仅允许 https 根地址）；客户端 `fetchBytes` 对自建端点主机不在白名单 → 需核对（**GAP**：`allowedEndpoint` 未包含自建主机，见下） | `server/metadata.py` `clean_field` 去控制符/双向控制符，`/` `\` → 空格，截断 180；`validate` 校验类型/长度/字符并拒 `://` | 不可用/失败计数并中文提示；离线可手动校正 |

> **已知缺口（自建端点）**：`OnlineMetadataService.enrich` 调用 `aggregate(endpoint, …)` 直接 `openConnection()`（`instanceFollowRedirects` 默认值需核对；代码未改为经 `fetchBytes` 白名单校验），且 `allowedEndpoint` 只含内置主机；自建端点的 URL 校验与重定向策略待 S2 后续核对/测试（原安全工单只要求校验 `https && userInfo==null && query==null && ref==null`）。

- **隐私口径**：仅外发文字元数据；**不发送**音频文件、文件路径、本地 ID、设备信息、歌词、封面内容；封面下载仅向白名单主机请求图片 URL。外发触发：用户点击「在线曲序」确认弹窗、单曲「查询在线候选」、或显式开启「允许线上自动匹配」。
- **S1 导出 PlaybackService 白名单与命令限制**（`playback/PlaybackService.kt`、`ui/OutputScreen.kt`）：
  - `PlaybackService` 保持 `exported=true`（MediaSessionService 需系统媒体键/媒体控件绑定），不整服务加权限，收口在 `MediaSession.Callback`。
  - `onConnect`：只接受 `packageName`（本 App）、`com.android.systemui`、`com.android.bluetooth`，其余 `reject()`；本 App 可用自用 session commands（`SET_MODE/SET_DEVICE/TEST_EXCLUSIVE`）；系统 UI/蓝牙移除 `COMMAND_SET_MEDIA_ITEM`/`COMMAND_CHANGE_MEDIA_ITEMS`。
  - `onCustomCommand`：仅本 App 执行 `SET_MODE/SET_DEVICE/TEST_EXCLUSIVE`，其他返回 `ERROR_PERMISSION_DENIED`；未知命令返回 `RESULT_ERROR_NOT_SUPPORTED`。
  - `onAddMediaItems`/`onSetMediaItems`：仅本 App 且每个条目 `localConfiguration.uri` 必须是 `content`，authority ∈ {`media`、`com.android.externalstorage.documents`、`com.android.providers.media.documents`、`com.android.providers.downloads.documents`}；`http/https/file/android.resource`、第三方 content URI、无 localConfiguration 一律 `SecurityException("不允许外部媒体条目")`。
  - `onStartCommand` 只保留 `super`；外部显式 `startService` 旧 action 不再改变状态/不触发探测/重建。`OutputScreen` 改用 `MediaController.sendCustomCommand`，controller 未连接时不发命令。
  - 状态：**源码确认-未动态验证**；外部测试包拦截、媒体键/通知回归待执行（TC-S1-1..5）。
- **S3 远端字段清洗**（`MatchRules.kt`）：
  - `cleanMetadataField(raw, max=180)`：trim；空或 `length > max` → `null`；含 ISO 控制符或双向控制符（`U+202A..202E`、`U+2066..2069`）→ `null`；含 `/`、`\`、`://` → `null`；返回清洗后字符串。
  - `cleanOptionalField(raw, max=180)`：空白返回 `""`（视为未设置）；非空必须通过 `cleanMetadataField`。
  - `cleanLyrics(raw, max=65536)`：保留 `\n` `\r` `\t`，去掉 ISO 控制符与双向控制符；超过上限截断且不拆代理对；空串返回 `""`。
  - 应用点：`enrich` 的候选字段/歌词、自建 `aggregate` 候选、`searchItunes`、`lookupAlbum` 的 `edition` 与歌曲 `collectionName`、LRCLIB `parseLrclibRecord`、`TrackEnrichment` 保存（`EnrichmentStore.save`）、`supplement`（候选任一字段非法则整条候选拒绝返回旧 `base`）、legacy `enrichments.json` 读取（非 String 类型丢弃该条）、Room 读取校验（坏行丢弃）、`MetadataDialog` 保存校验、`server/metadata.py` 响应清洗与输入校验。
  - 状态：**源码确认-未动态验证**（TC-S3-1..7 待执行）。
- **S5 遗留**：总预算 12s 已加；429/5xx 指数退避 + `Retry-After`、取消后未引用封面清理未实现。

## 9. 已知限制与未决问题

| 编号 | 限制/问题 | 决策（修复/接受/待定） | 依据（ADR/产品签字/测试编号） | 状态 |
|---|---|---|---|---|
| L1 | 年份严格相等（重发行/跨年发行失败） | 接受为已知限制 | 既有规则 | 保留 |
| L2 / F3 | 多碟同名同歌手同时长无法核验 | 已修复：唯一完美匹配 + 碟/曲号递进消歧，仍不唯一拒绝 | F3 回归待运行 | 已修复-待回归 |
| L3 / F7 | 繁简/变音不折叠；多艺人分隔符规则分散 | 部分：`A / B` 可过 `safeArtist`、`artistQuery` 转换；统一 `MatchText` 未做 | 已知限制 | 潜在风险-待排期 |
| L4 | 指纹不含碟号/曲号 | 已修复：指纹加入 `discNumber`/`trackNumber` | ADR-001 §2.5 | 已修复-待回归 |
| L5 | 重新核对失败保留旧在线序、显示「顺序未变」、无 TTL | 口径保留；无 TTL 接受 | ADR-001 §2.5 | 接受 |
| L6 | legacy 单条字段类型异常被宽松字符串化 | 已处理：类型非 String 丢弃该条；字段清洗 | 回归待跑 | 已修复-待回归 |
| S4 | `hasCover` 仅判存在；孤儿封面/校正残留 | `hasCover` 已用 `validCoverFile`；孤儿清理未实现 | 工单 S4 | 部分修复 |
| S5 | 429/5xx 无退避；取消后封面可能残留 | 总预算已加；退避/清理未实现 | 工单 S5 | 待排期 |
| G8 | 音乐资料管理页面 UI 未实现 | 产品规格已定稿，排期 | `prep/音乐资料管理页面-产品规格-v1.3.0.md` | 未实现 |
| — | 自建端点 `/v1/candidates` 重定向/主机校验未纳入 `fetchBytes` | 待核对/测试 | 工单 S2 | 待定 |
| — | 旧 `verified_albums` 指纹键未清理 | 待后续清理策略 | F5 | 待排期 |

## 10. 验收与回归映射

> 状态以 `CHENGYIN_PROGRESS.md` 与 `docs/history/RELEASE_CHECKLIST_130.md` 为准；本表只做映射。**当前所有动态项均未执行（NOT RUN / 待运行）。**

| 验收主题 | 用例编号（独立测试目录 / 仓库） | 证据路径 | 当前状态（v1.3.0 工作树） |
|---|---|---|---|
| 真实专辑联网匹配（RS-1） | RS-1-1 / 1-2 / 1-3（必须真机/许可网络）；RS-1-4（合成回归） | `prep/v1.3.0验收测试矩阵.md`；`evidence/gate-latest.log` | 未执行（无 v1.3.0 构建）；合成门禁待运行 |
| 错误自动排序为零（RS-2） | RS-2-1..8（T1d/T1e、T8a2、T8f 等） | `harness/gate/run-gate.sh` | 未运行；待 `GATE-D1/D2/D3/D4` |
| 错误覆盖人工校正为零（RS-3） | RS-3-1..6（enrich 18 条、CAS、supplement 矩阵） | `harness/build-lookup.sh enrich` | 未运行；待刷新 `src-copy` 重跑 |
| 不匹配专辑保留原顺序（RS-4） | RS-4-1..6；AC-D4-1..10；T10 | `evidence/10-sqlite-order.txt`；`docs/adr/ADR-001-*.md` | 未运行；ADR 已落盘 |
| 离线/重启/重新扫描（RS-5） | RS-5-1..8（含 D4-R1） | 矩阵；真机/模拟器录屏 | 未执行（G6） |
| 各界面一致（RS-6） | RS-6-1..5 | 矩阵；截图对照表 | 未执行（G4） |
| 跨地区匹配（D1） | T1d、T1e、T1f；`GATE-D1-T1d` / `T1e` | `harness/gate/run-gate.sh` | 待运行 |
| 首区失败/超时/取消（D2/D3/S5） | T8a2、T8a3、T8a4、T8c、T8d、T8f；`GATE-D2-T8a2`、`GATE-D3-T8f` | 同上 | 待运行 |
| 多碟及缺曲（F3/L2） | 双碟同名同时长、碟号反转、缺号；`AlbumCheck` | `tools/AlbumCheck.kt`；harness | 待运行 |
| F4 albumArtist/合辑/校正 | 仅 ALBUMARTIST、合辑、`A / B` vs `A & B`、校正后匹配、DB 5→6 | 矩阵 §F4；`MatchDatabase` v2 | 待运行 |
| 封面缓存损坏/错误匹配（S2/S4） | 封面探针 11 条；302 非白名单；白名单内有限跳 | `harness/android-probe/…`；TC-S2 | 待运行（G5） |
| 顺序保持与数据库排序（D4/T10） | T10 扩展；`GATE-D4-DAO`；并列/缺号/重扫 | SQLite 证据脚本；门禁 | 待运行 |
| 人工校正保护 | enrich 18 条；RS-3-4/5/6 | `harness/build-lookup.sh enrich` | 待运行 |
| 音乐资料管理页面（M-01..M-08） | M-01..M-08 | 产品规格 + 矩阵 | **BLOCKED（未实现）** |
| 安全 S1/S2/S3 | TC-S1-1..5、TC-S2-1..6、TC-S3-1..7 | `prep/安全修复工单.md` | 未执行（源码确认-未动态验证） |

**GAP（如实列出）**：
- v1.3.0 **未提交、未编译、未构建 APK**；`GATE-*`、JVM 回归、模拟器、真机、物理硬件全部 `[待填]`。
- **真机/实网未测**：真实 iTunes/LRCLIB 响应、升级覆盖安装、重启/重扫、D4-R1 首帧、各界面一致性、封面下载异常。
- **UI 未实现**：音乐资料管理页面 M-01..M-08（含统计、错误封面检查、匹配记录历史、封面缓存管理、开始检查曲库）。
- **测试工具缺口**：`src-copy` 冻结在 v1.2.4，`sqlite_order_evidence.py` 写死旧 SQL/结论；S2 白名单与门禁本地 http mock 的兼容（`-Dcy.itunes.base` 测试缝已加）需在独立测试目录更新 harness 后验证；F3/F4/S1/S2/S3/专辑分组的新门禁尚未加入。
- **遗留实现**：旧指纹键清理、`coverAlbum` 与新历史表、S5 退避/清理、孤儿数据清理、`MatchText` 统一归一化。

## 11. 架构决策记录（ADR 索引）

| ADR | 标题 | 状态 | 文件/链接 |
|---|---|---|---|
| ADR-001 | 未核验专辑的本地顺序口径（D4） | 已采用（方案 A），待回归 | [ADR-001-album-local-order.md](adr/ADR-001-album-local-order.md) |
| （规划） | 跨地区容错与错误模型（D1/D2/D3） | 实现于 `OnlineMetadataService.lookupAlbum`，未单独立 ADR | 本文 §4 |
| （规划） | 外部服务信任边界与字段约束（S2/S3） | 实现于 `MatchRules` / `OnlineMetadataService.fetchBytes`，未单独立 ADR | 本文 §7–§8 |
| （规划） | 发布签名 A1/A2 | 待维护者核对指纹后决定 | [RELEASE_CHECKLIST_130.md](history/RELEASE_CHECKLIST_130.md) §9 |

## 12. 变更记录

| 日期 | 快照（版本/commit） | 变更摘要 | 作者 |
|---|---|---|---|
| 2026-12-27 | v1.3.0 / 工作树（未提交；基线 `aaf8028`） | 首次成文：按准备包骨架填实匹配流程、分组、顺序契约、资料补全、封面缓存、安全边界、验收映射与 GAP | docs-release |

## 13. 第三轮 QA 更新（与前文冲突处以本节为准）

从曲库的列表操作进入音乐资料管理，展开专辑版本核对，选择具名专辑后点击在线曲序。查询返回的近似版本只供比较。逐曲核验通过且查询完整时才显示应用曲序操作。任何封面操作都不能成为匹配曲序的依据。

点击版本会下载其封面预览。确认使用此封面后，只有没有内嵌图、封面文件和既有封面地址的曲目会关联这张图。保留原始标签与人工字段。批量写入 Room 后统一更新播放器订阅的校正数据。撤销入口在音乐资料管理的同一张专辑下，按发行编号和字段来源撤销，不移除之后单独替换的图片。预览文件也计入缓存占用，撤销关联不删除文件。

检查缺图时按内嵌图标记和缓存解码结果统计，不判断图片内容。自动补全历史只在本机记录曲目 ID、时间和结果，读取或新增时保留近 90 天最多 500 条。清空记录不影响校正资料。

## 14. metadata-130 增量（2026-12-27，`feature/metadata-130`，基线 `3215424`）

- **本地目录封面（任务 1/4）**：`LocalFallbacks.kt` + `LocalArtworkPlan.kt` + `LocalArtwork.kt`。用户点击“从本地目录补封面”并授予 `READ_MEDIA_IMAGES` 后，仅从 MediaStore 图片中挑选封面类文件名（`cover/folder/front/albumArt/albumArtSmall/albumArtLarge/thumb`，扩展名 jpg/jpeg/png/webp/bmp），匹配曲目所在目录；仅当曲目目录末级是 `Disc N/CD N/Disk N` 时回退到上级目录。仅处理 `!hasEmbeddedArt && coverFile.isBlank() && coverUrl.isBlank()` 的曲目；缓存文件共享，来源记录为 **`本地目录封面`**（可单独撤销）。流程纯本地，不上传。
- **本地回退补全（任务 1）**：`EnrichmentStore.fillArtistsFromAlbumArtist` 用有效 `albumArtist`（含校正值）补空 `artist`（来源“人工确认”，保留其他字段）；`fillAlbumsFromFolder` 用目录末级补空 `album`（跳过通用目录名与 Disc/CD 目录）；`clearInvalidCoverRefs` 清除失效缓存引用使曲目回到“缺封面”可重新补齐。
- **封面撤销与缓存（任务 4）**：`removeAlbumArtByOrigin(members, origin)` 精确按来源撤销（`人工确认 iTunes <edition>` 或 `本地目录封面`），只清封面字段并恢复字段级来源，不再因其他字段已校正而跳过；`removeAlbumArt(edition)` 保留兼容。`CachePolicy.kt`：`coverReferencePaths/unusedCoverFiles/cleanupUnusedCovers` 仅清理未被任何 correction 引用的 `*.img` 与超过 60 秒的 `cover_*.tmp`，仍被引用、人工封面、60 秒内新文件（可能正在预览/写入）一律保留。`previewCover` 优先复用该 edition 已缓存的有效文件；`MetadataDialog` 对 `hasEmbeddedArt` 曲目不下载候选封面（`allowCover=false`）。
- **联网匹配与归一化（任务 2）**：`AlbumRules` 对专辑名/曲目名的相等判定在严格 `key` 之外增加 `MatchRules.compact` 补集（仅保留 Unicode 字母/数字，忽略标点与空格；Live/Remaster/Deluxe 等词仍参与比较）。`reviewAlbum` 在部分地区失败但已有近似候选时返回 `Review(complete=false)` 供比较，UI 仍禁止在 `complete=false` 时应用曲序。`enrich` 本地 `artist` 为空时使用 `albumArtist` 作为查询/置信度艺人；`supplement` 仍不写 `albumArtist`、只补空白。
- **扫描顺序保持（任务 3）**：`LibraryRepository.scan` 预读已有 `addedOrder`；SAF 文档归一化为 MediaStore ID 时继承原 `addedOrder`，保存时优先保留已有/继承序号，保证未核验专辑顺序在重扫/ID 归一化后不变。
- **管理页（任务 5）**：`AutoMatchDialog` 在“本地检查”区增加“从本地目录补封面”（含权限请求）、“用专辑艺人补歌手 N”、“按文件夹名补专辑 N”、“清除失效封面引用 N”及结果提示；`LibraryTools` 专辑面板按实际封面来源列出撤销项，“封面缓存”面板显示引用/可清理/总占用并支持二次确认清理。
- **验证口径**：交接包 harness（lookup41/rules24/enrich23/legacy1/corrupt1/gate4）94/94 PASS；`LocalMetadataCheck.kt` 与 `check_migration_6_7.py` PASS；arm64 QA `assembleDebug` + `lintDebug`（0 errors / 61 warnings / 2 hints）；`Android 模拟器`（Android 14 x86_64）实测管理页本地封面/艺术家/专辑补全、撤销、缓存清理、冷启动与重扫持久化。整合版验证范围见 [验收记录](history/INTEGRATION_150.md)。
