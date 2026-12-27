# ADR-001：未核验专辑的本地顺序口径（D4）

- **状态**：已采用（方案 A）。代码已改入 v1.3.0 工作树（尚未提交）；门禁 `GATE-D4-DAO`、JVM 回归、真机顺序回归均**待运行/待验证**。
- **日期**：2026-12-27
- **决策人**：主理人 / 产品（方案 A，见 `prep/D4顺序口径评估.md` 与 `prep/音乐资料管理页面-产品规格-v1.3.0.md`）
- **基线**：`v1.2.4`（versionCode 14，commit `aaf8028`）
- **目标快照**：`v1.3.0`（versionCode 15，工作树改动未提交）
- **关联**：[METADATA_MATCHING.md](../METADATA_MATCHING.md) · [DESIGN-v1.3.0.md](../DESIGN-v1.3.0.md) · [CHENGYIN_PROGRESS.md](../../CHENGYIN_PROGRESS.md) · [RELEASE_CHECKLIST.md](../RELEASE_CHECKLIST.md)

---

## 1. 背景

- 硬规则（用户）：**「没有匹配上正确的在线专辑，绝对不能自行排序。」**「匹配不上就保持原顺序。」
- v1.2.4 的现状：未核验/核验失败/取消/离线专辑的顺序来自 `TrackDao.observeAll()` 的
  `@Query("SELECT * FROM tracks ORDER BY title COLLATE NOCASE ASC")`。专辑页（`tab == 3`）不参与 `LibraryOrdering` 显式排序，也没有排序入口。
- 该「原顺序」既不是本地碟号/曲序，也不是导入/扫描顺序，更不是用户在曲库页选择的排序；它只是 SQLite 对 `title` 的字典序。上一轮独立测试已复现：本地碟/曲序 `[304, 302, 303, 301, 305]` 被显示为 `[302, 303, 301, 304, 305]`（`evidence/10-sqlite-order.txt`）。
- 同时存在过渡态风险 **D4-R1**：已核验专辑在指纹计算 + SharedPreferences 读取完成前 `order == null`，首帧即可点击「播放全部」/单曲，按兜底顺序建队；随后 UI 切到在线顺序，显示与播放队列不同源。

## 2. 决策（方案 A）

### 2.1 未核验/失败/取消/离线/缓存未命中

专辑曲目在**领域/视图层**显式按以下稳定键升序排列（`AlbumOrdering.local()` / `LocalAlbumOrdering`，`data/LibraryOrdering.kt`）：

1. **碟号**：`discNumber <= 0` 视为 `1`，数值升序；
2. **曲号**：`trackNumber > 0` 按数值升序，缺号（`<= 0`）排在本碟已编号曲目之后；
3. **文件名自然序**：`displayName` trim 后的自然数字序（`NaturalText`：数字段按数值比较、其余按 Collator）；
4. **id 升序**：作为最终稳定 tie-break，保证同名/同号/同文件名行不依赖数据库物理顺序。

这是一条「本地固有曲序」——来源仅为本地标签与文件名，不含任何在线结果，也不按标题猜测；匹配失败/取消/离线前后顺序不变。

### 2.2 已核验专辑

- 仅当整张专辑唯一完整一一对应（`AlbumRules.verify`）时产生 `AlbumOrder(edition, ids)` 并应用在线顺序。
- 应用时按 `AlbumOrder.ids` 的**相对顺序**对当前可见曲目排序（`rank[id]` 最小者在前；不在序列中的 id 排后按 id），搜索过滤后的子集也能正确保持相对顺序。
- 显示行号为在线序号 `1..N`；未核验时不再伪造行号（保留 `TrackRow` 原本的本地碟/曲号前缀）。

### 2.3 数据库排序契约

- **移除 `TrackDao.observeAll()` 的全局 `ORDER BY title`**：改为 `SELECT * FROM tracks`，DAO 不再隐式决定任何页面的业务顺序；`LibraryRepository.tracks` 只做加载与标签清洗。
- 其余查询显式排序：`TrackDao.corrections()` 加 `ORDER BY trackId`，`TrackDao.snapshot()` 加 `ORDER BY id`，`MatchJournal.read()` 加 `ORDER BY id`。
- 其他列表的排序由 `LibraryOrdering`（`tab < 3` 的显式用户排序偏好）负责；歌单/最近播放按显式 ID 顺序；专辑页由 2.1/2.2 负责。
- 门禁断言 `GATE-D4-DAO`：`observeAll` 的 SQL 不含 `ORDER BY`（按方案 A 口径）。**待运行**。

### 2.4 首帧过渡态（D4-R1）

- `AlbumControl` 增加 `ready: Boolean`（`ui/AlbumControl.kt`）：`rememberAlbumOrder` 在 `LaunchedEffect(members)` 内先计算指纹、读 `verified_albums` 并校验，**先写 `order`、再置 `ready = true`**；异常（非取消）也置 `ready = true`（`order = null`），避免卡死。
- `ready == false` 时（专辑页）：
  - 曲目列表不渲染播放栏/曲目行，显示加载态与文案 **「正在恢复已核对顺序…」**；
  - 「播放全部」/「随机播放」/多选/行点击/加入队列等建队入口不可用（`albumPending = albumView && verified?.ready != true`，`current = null`）；
  - 「在线曲序 / 重新核对」按钮 `enabled = ready && fingerprint.isNotEmpty() && members.isNotEmpty()`。
- 核对进行中（`loading`）不阻断播放（顺序未变）；核对成功才重建列表。

### 2.5 缓存与失效

- `verified_albums` 只存 `editionId + ids`（SharedPreferences 应用私有）。
- `AlbumRules.fingerprint` 现包含 `id / durationMs / year / discNumber / trackNumber / album / albumArtist / artist / title / displayName`（原缺少 `discNumber`/`trackNumber`）——**修改碟号、曲号、专辑艺人或成员变化都会使旧指纹缓存不再命中**，旧缓存自然失效。
- 恢复校验 `restoreAlbumOrder(saved, members)`：成员非空、`saved.size == members.size + 1`、`edition > 0`、id 无重复且集合与当前成员一致，否则返回 `null`。
- 重新核对失败：保留旧 `order`，文案 `<中文原因>，顺序未变`，不写新缓存（沿用 L5 口径）。

### 2.6 UI 文案

| 状态 | 文案 | 位置 |
|---|---|---|
| 未核验 | `未核对 · 本地曲序`（原 `未核对 · 保留曲库顺序`） | `ui/AlbumControl.kt` |
| 恢复中 | `正在恢复已核对顺序…` | `ui/AlbumControl.kt`、`ui/Collection.kt` |
| 核对中 | `正在核对整张专辑…` | `ui/AlbumControl.kt` |
| 已核验 | `iTunes · <editionId> · 已核对 N 首` | `ui/AlbumControl.kt` |
| 失败 | `<中文业务原因>，顺序未变` | `ui/AlbumControl.kt`（`albumErrorMessage`） |

## 3. 备选方案与放弃理由

| 方案 | 做法 | 放弃理由 |
|---|---|---|
| **A（已采用）** | 本地 `discNumber → trackNumber → 文件名自然序 → id` 显式稳定排序；DAO 移除全局 `ORDER BY`；D4-R1 拦截 | 严格满足硬规则，最小改动、无 schema 变更；多碟专辑按本地曲序显示，需在 UI 明示「本地曲序」 |
| B | 新增持久化「入库/扫描顺序」字段，未核验专辑按它展示 | 需要 schema 迁移 + 旧库回填，工作量与风险最大；旧库无法恢复真实历史扫描序；v1.2.4 并无该字段 |
| C | 产品书面裁定「原顺序=曲库歌名顺序」+ 显式歌名排序 + 文案 + 豁免 | 与「未匹配也按歌名排序」的字面红线冲突，需书面豁免；多碟专辑仍不按碟序；当前未提供豁免依据 |
| E（不采用） | 保持现状（DAO `ORDER BY title`） | 不满足严格口径，DAO 隐式业务排序仍在，文案误导 |

> 注：基线中产品口径曾表述为「不改用本地碟号或曲号排序」。方案 A 的正式解释是：**禁止根据在线结果或标题猜测排序**；未匹配时使用专辑自身的本地碟/曲序属于本地固有顺序，不是「自行排序」。

## 4. 影响

- **对用户**：未核验的多碟/乱标签专辑首次按本地碟曲序显示（相对 v1.2.4 标题序有可见变化）；本地标签错号会如实呈现；已核验专辑在恢复完成前不再出现可点的错误顺序窗口。需在 Release notes 写明顺序行为变化。
- **对数据**：无 schema 变更（D4 本身）；仅新增 `discNumber/trackNumber` 进入指纹导致一次旧缓存 miss（安全回落到本地曲序，重新核对后恢复在线序）。旧指纹键的清理未实现（见 GAP）。
- **对测试**：`GATE-D4-DAO` 期望 `observeAll` 无 `ORDER BY`；T10 未核验期望 `[304, 302, 303, 301, 305]`；新增缺号/并列/自然序/打乱稳定、D4-R1 冷/热启动首帧建队、多碟同名（F3）与重扫稳定性用例。
- **放弃的方面**：放弃「与 v1.2.4 标题顺序视觉一致」；不恢复真实历史导入序（方案 B 的成本不值得）。

## 5. 验收映射（AC-D4-1..10）

| 编号 | 验收要求 | 当前状态 |
|---|---|---|
| AC-D4-1 | 未核验专辑顺序 = 方案 A 本地顺序；专辑页与「播放全部」队列一致 | 代码已改（`Collection.kt` 专辑分支 `AlbumOrdering.local()`）；JVM/SQLite 待运行，UI 待真机/模拟器 |
| AC-D4-2 | 匹配失败/取消/离线/超时前后顺序不变，不写/不清空在线顺序 | 代码路径保留；待回归 |
| AC-D4-3 | 只有整张唯一完整匹配才应用在线顺序；显示与队列一致 | `AlbumRules.verify` 唯一完美匹配；原有成功例待回归 |
| AC-D4-4 | 已核验专辑重启恢复在线序；恢复前首帧不提供错误顺序建队（D4-R1） | `ready=false` + `albumPending` 已实现；冷/热启动 ≥10 次真机录屏待执行 |
| AC-D4-5 | 已有缓存 + 重新核对失败的语义符合 ADR（保留旧在线序 + 「顺序未变」） | 已实现；UI 待回归 |
| AC-D4-6 | 成员/标签不变时重启、重扫、增删无关曲目后顺序不变 | 指纹已含碟/曲号与标签；待回归 |
| AC-D4-7 | 并列/缺失字段行为确定，不依赖 SQLite 物理顺序 | `LocalAlbumOrdering` 已实现；JVM 待运行 |
| AC-D4-8 | 多碟/缺曲仍拒绝在线顺序；多碟同名同时长按 F3 策略处理 | `AlbumRules` 已处理（详见 METADATA_MATCHING §4.3）；回归待运行 |
| AC-D4-9 | DAO 无隐式业务排序；`MatchJournal.read` 显式 ORDER BY | 已实现（`TrackDao.kt`、`MatchDatabase.kt`）；`GATE-D4-DAO` 待运行 |
| AC-D4-10 | UI 文案与实际顺序一致 | `未核对 · 本地曲序` 已实现；截图断言待执行 |

## 6. 待验证 / 遗留

- `[待填]` 在 v1.3.0 快照上运行独立测试目录的 `bash harness/gate/run-gate.sh`，确认 `GATE-D4-DAO` PASS 且 `OVERALL=PASS`。
- `[待填]` 刷新 `src-copy` 后重跑 T10 SQLite 证据与 album 排序 JVM 检查。
- `[待填]` 模拟器/真机：D4-R1 冷/热启动首帧连点「播放全部」≥10 次、录屏与队列快照；未核验/失败/取消/离线顺序不变。
- 旧指纹键清理（F5 遗留项）本轮未实现；成员/标签变化后 key 不同，旧键留在 prefs 中，待后续清理策略。
- 同 id 文件替换沿用旧验证：指纹未纳入 `location/size`，仍按原有规则失效——如替换后标签/时长变化会 miss，仅文件内容替换而标签时长不变的情况不保证失效（已知限制）。

## 7. 证据索引

- 评估：`prep/D4顺序口径评估.md`（方案对比、现状源码事实链、AC-D4-1..10、D4-R1 分析）
- 规格：`prep/音乐资料管理页面-产品规格-v1.3.0.md`（§0 第 10 条、§13）
- 门禁：`prep/回归门禁说明.md`（`GATE-D4-DAO` 判定逻辑与方案 A 口径）
- 测试矩阵：`prep/v1.3.0验收测试矩阵.md`（RS-4-1..6、RS-5-2）
- 基线实测：`evidence/10-sqlite-order.txt`（v1.2.4 标题序复现）
- 代码（v1.3.0 工作树，未提交）：`app/src/main/java/dev/localaudio/player/data/LibraryOrdering.kt`（`LocalAlbumOrdering`/`AlbumOrdering`）、`data/TrackDao.kt`、`data/AlbumRules.kt`、`ui/AlbumControl.kt`、`ui/Collection.kt`
