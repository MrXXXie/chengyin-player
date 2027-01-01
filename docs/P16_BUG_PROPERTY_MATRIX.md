# P16-PERF · 缺陷与回归保护

范围：从 [#5](https://github.com/MrXXXie/chengyin-player/issues/5)、[#6](https://github.com/MrXXXie/chengyin-player/pull/6)、[#8](https://github.com/MrXXXie/chengyin-player/issues/8)、[#10](https://github.com/MrXXXie/chengyin-player/pull/10) 到 [P14](P14_HANDOFF.md)、[P15](P15_HANDOFF.md)、[P16](P16_HANDOFF.md) 中与本轮有关的高风险行为。旧的 [P9](P9_LIBRARY_COLD.md)、[P10](P10_HOME_REVIEW.md) 结果只定位问题，不作 A/B 的 A。未声称已把整个历史的每个缺陷转为属性测试。证明、假设和最小反例另见[不变量](P16_INVARIANTS.md)。

| 来历 / 典型失效 | 可执行约束和入口 | 证据种类、尚缺 |
|---|---|---|
| #5/#6 · 直接入口首行是假快照、恢复重读或陈旧 | `LibrarySearchProbe` 的 scale-rows：含空字段、标签投影、顺序、改删和重启；`LibraryObservationCheck` 在首次发布前取消，恢复后 3 次空往返不再读位置，隐藏时同 ID 改名不丢失，再删除到空 | 真实 Room 内存库 + 生命周期信号；不是断电或进程杀死证明 |
| #5/#6 · 低内存拒建、过期索引、过大库越界 | `tools/check_track_search.py`；Android foreground demand、exact indexed/fallback：trim、合并构建、陈旧发布、拒绝和恢复至 131073 边界。`LibraryCostProbe` 强制首拒、间隔后重试，核对 7 种查询精确同序 | 宿主模型 + Android；余量仍不足时只能精确扫描，不能假定必建成 |
| #8/#10 · 拼音漏项、同名、JNI 与 ICU 分歧、跨字段误命中 | `SearchProperty.kt` 用整串 Android ICU 独立计算 87 个字段 × 45 个词；519 行 × 89 组查询（含空、35 项）× 双入口 × 扫描/全表/拒建/重试，逐实体及顺序对照；另有 512 行 133 个查询。`FB/Ea`、`①-a`、土耳其 I、日文、代理对、长词和汉字接英文均在集合内 | 种子 160048，有限样本；不是全 Unicode 等价证明，重试状态与是否实际建表分开判断 |
| #8/#10 · A→B→A、删除/清空后旧结果覆盖、只出歌曲没出分类 | `LibrarySearchProbe` 的 latest-clear-albums 和 scale-browser、`HomeCompletionProbe` 75 次歌曲/分类分时、`SearchMemoryProbe` 100 次后退出；每次等相应行或分类，不以占位行结束 | UI 行为回归，不是任意输入调度穷举；不同 IME 需外测 |
| #5/#8 · 搜索第 50 次增长、滚动、封面、恢复 | `tools/p16_pairs.py --extra`，内存窗口 25/50/75/100 次、关闭 1 秒，滚动 3…24、切页 5…30、旋转、背景、恢复；`JointLibraryProbe` 播放并发时查封面和往返 | 统计哨兵，不以 GC 下降宣称无泄漏；无真实大图、多小时或保留路径证明 |
| P14-04 · 同名专辑串组、占位作者、未知字段、排序跟输入乱变 | `P16CatalogPropertyTest`：256 个专辑组用集合真值对照，未知及歧义回退，核对键与成员顺序；排序乱序重放及两两严格顺序；另跑 Sorting、Album、AlbumGrouping、LibraryTabs 720 个排列 | 种子 160048；元数据纠错/核验顺序仍需真实曲库抽验 |
| P14-01/02 · 歌单条件撤销覆盖新编辑、删错同名项、收藏被替换 | `P16PlaylistStateTest`：列表模型每种子 250 步，移动、删除、撤销及其他列表隔离，保护收藏和过期快照；另 64 次双写者争用同一旧值，断言只有一个成功 | 种子 12、871、160048；内存替身，不覆盖文件系统、值相同的 ABA 和 UI 拖动手势 |
| DATA-01 · 恢复往返或被后续写入破坏 | `P16CatalogPropertyTest` 128 个合法规范文档往返；BackupCheck 232 条，`tools/restore_guard/build_and_run.py` 26 个恢复保护场景，迁移 SQL 回退 | 种子 160048；超限清洗非双射，同签升级、重启、写满/掉电未覆盖 |
| P12/P16 · 重复 ID、随机历史、移除当前后借用旧进度、显示 URI 改变 | `P16QueueStateTest` 顺序模型每种子 400 步、随机历史每种子 200 步；同名 2⁵³ 与 2⁵³+1、重复 ID、当前位置移除；Android queue-lookup 校正、DSD 排除、缺失、恢复、URI 边界 | 种子 12、871、160048；媒体库权限与外部提供器变更仍需真机 |
| AUD-01…05 · 快速切歌迟到事件夺权、拔错设备 | `P16QueueStateTest` 旧请求、重复消费、取消、路径及设备身份 81 组合；DirectControl / DirectPcm、工作线程 30/60/100/200 ms 切歌、暂停 seek、失焦/设备丢失；`qa/p9-system-mix` 原线性断言与 P16 曲线分别留证 | 有限枚举、假时钟和模拟端点；同采样率真实切换、双路增益及影子播放器需外测 |
| AUD-06…09 · 慢读阻塞、关闭两次、短曲排空、残留线程 | DecodeAheadCheck 119 项含不规则短读、停顿、四个阻塞提供器和关闭/回收，工作线程及 `DirectStressAudit` 的逐轨真值、会话/流、FD/线程回落 | 软件故障注入，不是高延迟 SD 卡/网络提供器的实测上界 |
| DEC-01/02/04 · 损坏流当 EOF、授权变更后沿用错误数据 | DirectWorkerProbe 的坏 FLAC、WV/WVC 错配及截断；SafProbe 授权/替换/移动/撤销/重启、大偏移；WavPack 对照 | 未重新执行全部 P15/P16 中帧定位、完整后台 CRC 和取消时延矩阵，交维护者独立验收 |
| DEC-03/05 · Native/DoP 末尾错位、跨速变形、24 位截断 | DsdCheck、DstBoundary、工作线程奇数长度 DSF/DFF、64–512 与 64→128→64；24 位 FLAC、ALAC 在 32 位槽逐字节匹配，禁止自动退 DoP | 软件参考和错误注入；不代表全部 SACD、外置时钟、位流或物理声学验收 |

## 怎样复现和定位

- 测试源码位于 `app/src/test/java/dev/localaudio/player` 及 `app/src/androidTest/java/dev/localaudio/player`。种子固定，复现时保留原集合及顺序，先定位失败模式、查询下标或步骤，再缩小输入。不要更换随机种子或只跑新预期抹掉历史失败。
- `:app:testDebugUnitTest` 跑 JVM 属性；`tools/run_reliability.py` 的 deep 级别带入 Android 搜索、授权及直连；`bash qa/p9-system-mix/run.sh` 与 `--p16-smoothstep` 分开执行。脚本、构建参数、完整分母和限制见[同机对照](P16_PERFORMANCE_RESULTS.md)。
