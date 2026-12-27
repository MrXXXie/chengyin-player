# ADR-001：未核验专辑的「原顺序」口径（D4，修订为方案 B）

- **状态**：已采用（**方案 B：持久化首次观察顺序**，取代此前方案 A「按本地碟/曲号/文件名排序」）。
- **修订日期**：2026-12-27（用户最新要求：不得自行采用歌名、拼音、文件名、本地曲号或其他推测方式排列专辑；保留首次观察到的稳定顺序，不捏造原序）。
- **基线**：`v1.2.4`（versionCode 14，commit `aaf8028`）；v1.3.0 首轮提交 `35a6ca5` 采用方案 A，本修订在后续提交中改为方案 B。
- **关联**：[METADATA_MATCHING.md](../METADATA_MATCHING.md) · [DESIGN-v1.3.0.md](../DESIGN-v1.3.0.md) · [CHENGYIN_PROGRESS.md](../../CHENGYIN_PROGRESS.md) · [RELEASE_CHECKLIST.md](../RELEASE_CHECKLIST.md)

## 1. 背景

- 硬规则（用户）：**没有匹配上正确的在线专辑，绝对不能自行排序；匹配不上就保持原顺序；不得自行采用歌名、拼音、文件名、本地曲号或其他推测方式排列专辑。**
- v1.2.4 现状：`TrackDao.observeAll()` 为 `SELECT * FROM tracks ORDER BY title COLLATE NOCASE ASC`；未核验专辑显示的是数据库标题序，不是任何可追溯的原顺序。
- 第一轮 v1.3.0（`35a6ca5`）曾采用方案 A（未核验专辑按本地 `discNumber → trackNumber → 文件名自然序 → id` 排序）。该做法仍是「用本地曲号/文件名推测排列」，与用户最新要求冲突，故修订为方案 B。

## 2. 决策（方案 B）

1. **持久化首次观察顺序**：`TrackEntity` 增加 `addedOrder: Long`（Room `tracks` 表列 `addedOrder`，只增不改）。
   - 新入库曲目：扫描完成时按发现顺序分配 `addedOrder = max(existing)+1, +2, …`；重新扫描时已有曲目保留原 `addedOrder`。
   - 旧库迁移（`MIGRATION_6_7`）：`ALTER TABLE tracks ADD COLUMN addedOrder INTEGER NOT NULL DEFAULT 0`；`迁移临时表按 id 生成连续正序号，避免大 ID 加一溢出`（按当前存储顺序 `rowid=id` 冻结为首次观察序列，**不声称恢复真实历史扫描顺序**）。
2. **未核验专辑展示**：`LibraryRepository.tracks` 显式按 `addedOrder, id` 排序（DAO 查询不带业务 ORDER BY）；专辑页 `albumOrder == null` 时**保持该顺序**，不再按标题/碟号/曲号/文件名重排。
3. **DAO**：`TrackDao.observeAll()` 保持 `SELECT * FROM tracks`（门禁 `GATE-D4-DAO` PASS）；`snapshot()` 加 `ORDER BY id`，`corrections()` 加 `ORDER BY trackId`，`MatchJournal.read()` 加 `ORDER BY id`。
4. **已核验专辑**：仅当整张专辑唯一完整一一对应（`AlbumRules.verify`）时应用 `AlbumOrder.ids` 的相对顺序（搜索子集也按相对顺序）；未核验时行号不显示本地碟/曲号（`trackNumber=0, discNumber=0`），已核验显示在线 1..N。
5. **过渡态 D4-R1（保留）**：`AlbumControl.ready=false` 时专辑页显示「正在恢复已核对顺序…」，隐藏播放栏/曲目行/建队入口；恢复完成后才允许播放/建队。
6. **取消/陈旧响应（保留）**：`request` 代次 token，取消/成员变化后旧响应不写 prefs/order；失败保留旧顺序，文案 `<中文原因>，顺序未变`。
7. **文案**：未核对状态改为 **「未核对 · 保留原顺序」**；已核对 `iTunes · <editionId> · 已核对 N 首`；恢复中「正在恢复已核对顺序…」；核对中「正在核对整张专辑…」。

## 3. 为什么不是方案 A / C / E

| 方案 | 做法 | 结论 |
|---|---|---|
| A（已放弃） | 未核验专辑按本地 `discNumber/trackNumber/文件名` 显式排序 | 仍属“自行采用本地曲号/文件名推测排列”，违反用户最新红线 |
| **B（采用）** | 持久化首次观察/入库顺序；未核验专辑保持该顺序 | 不推测、不捏造；重启/复扫/失败前后稳定；需 schema v7 迁移 |
| C | 产品书面裁定「原顺序=曲库歌名顺序」+ 显式歌名排序 + 豁免 | 与「不得自行采用歌名排列」冲突 |
| E | 保持 DAO 标题序 | 不满足硬规则 |

## 4. 影响与验收

- **数据**：Room `AppDatabase` 6→7（`addedOrder` 列），导出 `app/schemas/.../7.json`；旧库升级后按 `id` 冻结首次观察顺序。指纹缓存（含 `discNumber/trackNumber`）旧键自然 miss，安全回落为新增顺序。
- **用户可见**：未核验专辑不再按标题/碟号重排；首次扫描后的顺序在重启、复扫、核对失败/取消/离线后保持一致。
- **验收（更新）**：
  - 未核验专辑顺序 = 持久化 `addedOrder` 顺序；专辑页与「播放全部」队列逐项一致。
  - 新增曲目追加在末尾；删除后重新扫描未变曲目顺序不变；旧库升级后顺序冻结且重启不变。
  - 失败/取消/离线前后同一成员集合相对顺序不变，不写 `verified_albums`。
  - `GATE-D4-DAO` PASS（DAO 无业务 ORDER BY）；其它列表仍按 `LibraryOrdering` 显式用户排序。
  - D4-R1：已有缓存专辑冷/热启动恢复完成前不可建队，显示「正在恢复已核对顺序…」。
- **早期 QA 已执行，连续序号版待复测（2026-12-27，PFEM10 / Android 16 / QA 包 `dev.localaudio.player.qa`）**：Room 6→7 迁移成功（263 首，`user_version=7`，`addedOrder=id` 回填）；未核验专辑页显示「未核对 · 保留原顺序」，历史扫描顺序不可追溯；专辑网格合并修复生效（`匿名原声专辑` 由 4 张卡片合并为 1 张 45 首，副标题「多位歌手」）。
- **遗留**：旧 `verified_albums` 指纹键清理；同 id 文件替换的完整失效规则；独立测试原 T10/门禁对方案 A 顺序的期望需同步更新为方案 B 顺序（顺序由 `addedOrder` 决定）。

## 5. 证据

- 代码：`data/TrackEntity.kt`（`addedOrder`）、`data/AppDatabase.kt`（v7 / `MIGRATION_6_7`）、`data/LibraryRepository.kt`（首次入库顺序分配与显式排序）、`data/TrackDao.kt`（去除隐式 ORDER BY）、`ui/Collection.kt` / `ui/AlbumControl.kt`（顺序与文案）。
- 迁移/真机：`产出/澄音v1.3.0-验证证据/`；真机截图与日志见本地 `_work/shots/`（脱敏后引用）。
