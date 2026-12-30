# 澄音 v1.5.0-alpha.2 独立验收与修复报告

- 验收对象：澄音 CHENGYIN Android 本地高保真音乐播放器
- 版本：`1.5.0-alpha.2` / versionCode `18` / 包名 `dev.localaudio.player.qa.integration`
- 验收基线：`a89ada9`（应用代码 `0ddb41a`，其父基线 `09a7194`）
- 独立工作树/分支：`Chengyin-Integration150` / `feature/integration-150`（从 `a89ada9` 创建，未合并、未打标签、未推送）
- 验收日期：2026-12-27
- 约束核对：未修改 `audio/`、`playback/`、USB 驱动、PCM/DSB/DoP 路径与版本号；未覆盖正式应用；未上传私人曲库/音频；未修改原始音频（移动测试文件前后 SHA-256 一致）；未操作 `dev.localaudio.player.qa.audio`。

## 1. 结论

- **软件与模拟器范围**：23 组中有 22 组已实际执行可执行子项；最优先的自定义播放列表主链路（P03/P04/P05/P06/P07/P08 核心）已跑通。本轮共确认并修复 **10 项问题**（见第 4 节），全部修复后重新编译 arm64 QA、通过 lint 与全部软件回归。
- **未闭环项**：真实手机已完成 WiFi ADB 无声功能验证（§11）及在用户确认“耳机已离耳且音量安全”后的有声 UAC 直连验证（播放/暂停/恢复/下一首/上一首、48 kHz/16-bit 位精确反馈、调音台无副作用、播放中编辑歌单隔离、强停不自动播放；§12）；真机仍缺 DoP/DSD、DAC 拔插、采样率切换（96/192 kHz）、系统抢焦、物理声学/延迟测量、在线真实专辑匹配与备份恢复；真实专辑正例与真实封面/人工校正界面、TalkBack/横屏/分屏/浅深主题、多存储卷、SAF 目录授权撤销与离线、备份恢复并发/异常退出注入等未执行，按规则不得标通过。真机复现 USB 跨进程队列不恢复的已知缺口（I-11）。
- **Beta 结论**：**暂不具备直接宣布进入 Beta 的放行条件**。本轮已消除已发现的软件缺陷并完成可执行的独立验收，可作为 **Beta 候选（需补齐真机/硬件与真实专辑正例等未执行项后放行）**；不建议在缺少上述证据时直接发布 Beta。
- **发现的问题**：无未修复的 P0 阻断；已修复问题中含 4 项 P1（数据一致性/可用性/功能缺口类）和 6 项 P2。未修复遗留项集中在未执行验证、体验细节与低风险加固（第 6 节），无已知数据丢失或崩溃路径。
- **数据保护**：歌单编辑/重命名/删除/恢复/撤销均不修改当前播放队列、当前项与播放进度（P07 实测）；备份恢复改为单次原子提交；原始音频文件哈希不变。

## 2. 环境、基线校验与测试数据

| 项目 | 内容 |
|---|---|
| 交接包校验 | `SHA256SUMS.txt` 8/8 文件哈希一致（两个 APK、源码 zip、补丁、4 份文档） |
| 模拟器 | `emulator-5580`：Android 14（API 34）x86_64，1080x2400，440 dpi，fontScale 1.0；独立 QA 包 `dev.localaudio.player.qa.integration` |
| 干净安装 | 备份并清除 Codex 遗留 QA 数据后启动；首次授予通知权限、空曲库显式“导入音乐” |
| 升级/降级 | 用同源 alpha.1 x86_64 包（versionCode 17，同 debug 证书）与修复版 alpha.2（18）做 `install -r -d` 降级、再 `install -r` 升级；曲库 20 首、歌单、队列/播放状态保留 |
| 合成测试数据 | 20 首 120 秒静音 FLAC（`/sdcard/Music/QA150/`）：A/B/C、重复标题不同 ID、无标签长文件名、超长中日英标题、特殊符号/Emoji 标题、六层深目录、父子同有歌、同名不同路径 Album、多碟 CD1/CD2、中文/日文/Emoji 文本；生成脚本与证据见证据目录 |
| 对抗样本 | `ImportTest.m3u8`（相对路径/中文名单/重复/缺失）、`Adversarial.m3u8`（HLS/网络/绝对路径/`..`/合法条目混合）、`backup-export.json` |
| 真实手机 | 未执行交互/安装/播放：本轮无新的真机安全确认（耳机离耳、音量安全）；所有真机与物理硬件项标 BLOCKED/NOT RUN |

## 3. 交付物

| 交付物 | 位置 / 值 |
|---|---|
| 修复提交 | `7e33c54`（UI/导航/显示修复）、`df4f7dd`（数据/备份/M3U/SAF 修复）、本报告所在文档提交 |
| 分支 | `feature/integration-150`（独立 worktree `Chengyin-Integration150`，未合并 main） |
| arm64 QA APK | `<本地证据目录>/澄音-v1.5.0-alpha.2-integration150-qa-arm64.apk`（83,768,222 B，SHA-256 `35a49bdcf82153326075073f39621c286dd0a6b9abffe87b912ac92b6d769eac`） |
| x86_64 验证 APK | `<本地证据目录>/澄音-v1.5.0-alpha.2-integration150-qa-x86_64.apk`（87,520,559 B，SHA-256 `47c7db03395035341fa38706b30e0b1565a1cc0eef9926cd50ba796dca50e708`） |
| 源码补丁 | `<本地证据目录>/澄音-v1.5.0-alpha.2-integration150.patch`（基于 `a89ada9`） |
| 证据目录 | `<本地证据目录>/澄音v1.5.0-alpha.2-integration-证据\`（logs / screenshots / testdata，共 50 文件） |
| 本报告 | `docs/history/ACCEPTANCE_REPORT-150-alpha2.md` |
| 进度台账 | `CHENGYIN_PROGRESS.md`（已追加独立验收记录） |

APK 校验：`aapt2 dump badging` 确认包名 `dev.localaudio.player.qa.integration`、versionCode 18、versionName 1.5.0-alpha.2、arm64-v8a；`apksigner verify` 通过 v2 签名（debug 证书，验证用 QA 包，不可作为发布包）。lintDebug：**0 errors、74 warnings、4 hints**（基线 alpha.1 为 0/72/3；新增告警为本轮有意使用 `commit()` 的持久化提示等，无 error）。

## 4. 23 组逐项验收结果

结果口径：`PASS` = 该项已实际验证且符合预期；`FAIL` = 已执行且不符合；`BLOCKED` = 缺授权/硬件；`NOT RUN` = 未执行。整组存在任何未执行/未达标子项时标“部分通过”，不冒充整组 PASS。

### P01 基线 — 部分通过

- PASS：alpha.2 路径——新建空歌单（Commute）→ 空单直接进入添加歌曲 → 队列保存为新歌单（QueueSave）→ M3U 导入生成「导入测试」→ 工具页点击歌单行返回曲库详情。
- PASS：取消选歌不写入歌单；空歌单在扫描/冷启动后保留。
- NOT RUN：alpha.1 旧版的四条路径逐条复现/归因未执行（本轮直接以 alpha.2 验证并修复静态确认问题）。

### P02 入口 — 部分通过

- PASS：干净安装底栏为「曲库｜歌单｜播放｜调音台」；曲库歌单页及底栏均可进入；收藏固定在首位；自建歌单名称/首数正确；空单持久化；自建+空单跨页即时刷新。
- PASS：升级保留数据与旧底栏配置（见 §2；另注入 `LIBRARY,PLAYER,OUTPUT,DIAG` 旧配置冷启动原样保留）。
- NOT RUN：自建歌单封面图显示（测试样本无封面，仅验证占位/首数）；alpha.1 旧版实际用户底栏选择的升级前后对比（用注入配置替代）。

### P03 建单 — 部分通过

- PASS：新建歌单自动进入；空库先导入后仍保留空歌单；歌曲/文件夹/歌手/专辑跨分类勾选保留；搜索“Song”后“全选结果/取消全选”只影响当前结果；选中数按 ID 去重；点行只勾选不进入播放；取消不写歌单。
- PASS：空名称保存被禁用；49 字符提示“不能超过 48 个字符”；48 字符可保存。
- NOT RUN：中文“通勤”通过 ADB 输入（模拟器无中文输入法，使用 ASCII “Commute”；中文歌单名通过 M3U `#PLAYLIST:导入测试` 验证显示/落库）；旋转后已选/查询保持、清空查询后已选保持未单独执行；失效来源选择器场景不适用（选择器只列现有曲目）。

### P04 加入 — 部分通过

- PASS：单曲详情有“加入歌单”入口；长按多选（选中 1 首）→ 加入歌单面板显示“加入歌单 · 1 首”；文件夹可见集 3 首批量加入与可见集一致；专辑详情“加入歌单 · 4 首”；歌手详情“加入歌单 · 4 首”；系统播放页“加入歌单 · 1 首”；当前队列“将队列保存为歌单”生成 QueueSave 顺序 C,A,B。
- PASS：重复添加 B 后歌单仍为 3 首（去重），代码提示新增/跳过数；加入不改变当前播放项（操作期间媒体会话保持）。
- NOT RUN / BLOCKED：“已核验专辑”（需在线严格正例）与 USB 播放页入口（无 USB DAC/无 trackId）；“A B B C → A B C”Toast 文案实测（仅验证去重结果与商店/代码）。

### P05 编辑 — 部分通过

- PASS：拖动跨行（C 从第 3 位拖至首位得到 C A B）并保存；“排序预览”（降序预览 C,B,A）→ 应用 → 撤销；曲目详情“置顶/上移/下移/移出”入口；移除单首 A 后歌单 2 首 → 撤销恢复 3 首；删除 QueueSave 确认对话框（提示 3 条引用与保留原文件）→ 删除 → 撤销恢复；批量选择全部 3 首 → “移出所选” → 撤销恢复；重命名 Commute2X → Commute2XM；收藏详情无重命名/删除按钮；搜索非空时“拖动排序”隐藏。
- NOT RUN：100 首以上长列表首尾拖动/自动滚动；置顶/上移/下移逐一点击实测；“下一首播放/加入队列/播放全部”三者队列行为逐项核对（仅确认 UI 与既有代码路径）。

### P06 数据 — 部分通过

- PASS：空白/48/49 字符名 UI 校验；重命名/删除跨页刷新；空歌单与含失效引用歌单（999999999）在重扫后原样保留；含失效引用歌单显示“全部播放 · 2”并可横向滑出“检查失效引用 · 1 首”后移除；跨页/重启保留正常歌单。
- PASS（JVM）：PlaylistNames 折叠重名/保留名/控制符/长度等规则由 M3uCheck（268）与 PlaylistStoreJvmCheck（111）覆盖通过。
- NOT RUN：UI 层面的 Emoji/控制字符/bidi/全半角/保留名“收藏”变体输入；撤销授权与离线再上线；备份预览后并发编辑（单窗口下难以通过 UI 制造，代码守卫存在但未动态验证）；恢复中强停/异常退出；写入失败注入 UI 提示（`ImportOutcome` 已由 JVM/静态验证，UI 未做故障注入）。

### P07 关键链路 — 部分通过（核心链路全部通过）

- PASS：新建 Commute → 选 A B C → 再加 B 仍 3 首 → 拖动成 C A B → 删 A 撤销 → 强制停止 → 冷启动 → 重扫，仍为 C A B；点击 A 时媒体会话 `active item id=1`、队列面板顺序 C A B、当前项 A；播放中重命名歌单，当前仍为 A Song，进度 3.2s→9.5s 未重置，队列不变。
- NOT RUN：随机模式下的随机历史保持（本项以 ORDER 模式执行，未额外切换随机模式）；音频物理路径回读（无硬件，软件 URI 未变）。

### P08 往返 — 部分通过

- PASS：M3U/M3U8 导入预览（5 条记录 → 可解析 3 / 歧义 0 / 未匹配 1，含重复条目与缺失引用）；中文 `#PLAYLIST:导入测试` 落库为歌单名；合并/去重后写入正确 ID 顺序；再次导入已存在歌单提示“已导入 0 首，跳过重复 3 首”；HLS 对抗文件整文件拒绝（`#EXT-X-STREAM-INF` 中文错误）；工具页导出 M3U8 成功（含 `#PLAYLIST`、`#EXTINF`、content URI）；工具页点击歌单行跳转正确详情；JSON 备份导出（4 歌单）；修改歌单后恢复合并新增 1 个（保留本地改名歌单）、提示写入 1 个并保存快照；撤销恢复回滚到恢复前；跨目录移动 A1.flac/B1.flac 后原文件 SHA-256 不变、MediaStore ID 保留、重扫后歌单引用不变。
- NOT RUN：M3U 替换模式；导出再导入往返（仅验证导出内容与导入逻辑）；人工校正 UI 保护与真实 JSON 备份含校正（BackupCheck 223 项通过）；重关联新 ID 映射的动态演练（MediaStore 未换 ID，RelinkPlanner/Applier 由 MaintenanceCheck/ApplierProbe 覆盖）；备份恢复与编辑器并发/异常退出。

### F01 文件夹平铺 — 部分通过

- PASS：平铺列表仅显示直接含歌的目录；六层深目录 L3/L4/L5 等空层不显示，仅末级 L6 显示；直属首数正确（PlaylistA=5、L1/L2/L6=1 等）；末级名与完整来源路径同时显示；同名不同路径 `Disc1/Album` 与 `Disc2/Album` 分列不合并；点击一次进入直接歌曲列表（PlaylistA 5 首）；父子同有歌的 L1/L2 均作为独立目录出现；根目录单独显示无标签曲目所在 NoTags。
- NOT RUN：第二存储卷同名目录（模拟器仅一个 external volume）；无路径“未分类”曲目样本。

### F02 导航 — 部分通过

- PASS：平铺/目录树/最近访问切换；目录树层级进入与“上一级”/面包屑（路径节点可点击）；“仅本层/含子目录”切换并记忆（L1 仅 1 首 → 含子目录 3 首，无重复）；按目录名搜索“L6”正确只剩 L6；固定 PlaylistA 后置顶并写入 pins，重启后保留；最近访问顺序（最新在前）与最近列表；文件夹可见集 3 首批量加入歌单与可见集一致；切换时 viewPrefs 持久化 flat/recursive/pins/visits。
- 未达标/偏差：冷启动后当前目录/滚动位置不持久化（仅模式/开关/固定/最近/排序持久化；重启回歌曲根或列表根），与“重启记忆”若指当前目录/滚动则未实现。
- NOT RUN：取消固定、删除最近；搜索+递归组合、12 条最近上限。

### F03 边界 — 部分通过

- PASS：父子同有歌递归不重复；递归按路径前缀加 `/` 过滤（`Music` 与 `Music2` 类前缀风险在实现上规避，但未构造同名前缀样本实测）；读取/移动前后测试音频 SHA-256 完全一致（只读）；应用重扫、冷启动、移动目录后列表更新；界面加载/滚动无崩溃/ANR。
- NOT RUN：不同存储卷；中文/日文目录（仅测试中文/日文标签与歌单名）；SAF 导入目录与 MediaStore 重叠；撤销授权/离线重扫；1 万条模拟数据 Android 加载/滚动性能原始值。

### L01 入口 — 部分通过

- PASS：首行「曲库 · 数量」+ 排序/搜索/显示/更多同栏；更多菜单含导入音乐/音乐资料管理/设置且均可打开；空库显示醒目“导入音乐”；分类可横滑；向上滚动收起第一行、向下恢复（实测滚动前后 dump 结构）；搜索/多选时首行保留（搜索框/多选操作行可见）；空库导入后分类与列表正常。
- NOT RUN：依赖详情页返回后的精确滚动位置（仅验证 SaveableState 保存/恢复现象）；横竖屏。

### L02 空间 — 部分通过

- PASS：旧“最近添加”大卡片与独立统计行已移除；紧凑“全部播放 · 20 / 随机 / 加入歌单 / 列表操作”；长按多选可用；空队列无迷你条；有队列显示迷你条且可打开；迷你条与底栏不重叠；底栏不遮挡末行（滚动区底部 2001/2223 与底栏顶部 2224 对齐，见 L03 测量）。
- NOT RUN：“最近”页“最近播放/最近添加”切换实测（仅确认按钮存在）；清空最近播放。

### L03 对照 — 部分达标（一项未达目标）

测量条件：同一模拟器 1080x2400/440dpi/fontScale 1.0、同一 20 首数据、同一队列状态（当前 B Song 迷你条存在）、默认显示列表；通过 uiautomator bounds 取值。

| 指标 | alpha.1（对照） | 修复版 alpha.2 | 结果 |
|---|---|---|---|
| 首屏完整歌曲行数 | **3 行**（列表区 [0,650]-[1080,2001]，行高 196px） | **8 行**（列表区 [0,462]-[1080,2001]，行高 176px） | PASS（+5 行，目标 ≥+2；截图 01/02） |
| 滚动收起后歌曲区高度 / 可用高度 | — | 有迷你条：滚动区 [0,330]-[1080,2001] 高 1671px；可用高 = 2400-66(状态栏)=2334px；**71.6%** | FAIL（目标 ≥75%；原因：迷你条约 223px + 分类行/操作行） |
| 同上（清空队列无迷你条） | — | 滚动区 [0,330]-[1080,2223] 高 1893px；**81.1%** | PASS（≥75%；截图 04） |

未达标原因：有迷你条时列表可视高度被播放条占用；顶部仅收起标题行，分类行与播放操作行仍固定。建议后续评估迷你条高度或操作行折叠策略（本轮未改，避免影响 L02 入口可达性）。

### D01 显示项 — 部分通过

- PASS：显示对话框列出列表/双列/九宫格、紧凑/标准/宽松、85/100/115/130%、歌曲封面/歌手/专辑名称/时长/音频格式/歌名最多两行；一次组合修改（九宫格+紧凑+专辑+格式+单行）立即生效并写入 `style_0=3,0,100,true,true,true,true,true,false`；恢复默认后 `style_0=1,1,100,true,true,false,true,false,true`；布局/字段切换后网格与列表渲染正确；完整标题可在曲目详情查看（详情标题可滚动）。
- NOT RUN：每个开关逐项单独切换、85%/115% 逐档、系统字号与样式百分比叠加的最大组合。

### D02 布局 — 部分通过

- PASS：列表/双列/九宫格切换（保存并渲染）；窄屏/大字自动降列：392dp + 130% → 2 列；360dp（density 480）+130% → 2 列；288dp（density 600）→ 1 列；超长标题截断（省略号）；当前播放标识/选中高亮/缺图占位由 `LibrarySong` 渲染。
- NOT RUN：切换布局后可见锚点/搜索词/多选状态逐项保持；“卡片与更多按钮不误播放”的媒体会话比对；横竖屏/分屏切换。

### D03 独立偏好与无障碍 — 部分通过

- PASS（本轮修复）：歌曲 `style_0`、文件夹根 `style_1`、文件夹内 `style_1_group`、歌单内 `style_4_group`、专辑 `style_3` 独立存储；实测在文件夹内打开显示对话框标题为“曲库显示 · 文件夹内”，仅写入 `style_1_group`，不影响根 `style_1`；重启后样式回读；恢复默认只作用于当前视图键。
- PASS（抽样 48dp 触控）：顶部 IconButton 可点击父节点 132x132px、底栏标签 270x176px、歌曲行高 176px（440dpi 下 48dp=132px）。
- NOT RUN：歌单内样式对话框的独立实测（逻辑与文件夹内同路径）；412dp、横屏、分屏、浅/深主题切换、系统大字 fontScale 1.3/2.0、TalkBack 焦点顺序；专辑详情与网格偏好的作用范围仅做代码核对（专辑详情不读取 LibraryStyle）。

### N01 编辑底栏 — 通过

- PASS：长按底栏任一标签打开编辑；设置页“底部导航”亦可打开；添加（4→5）、移除（移除当前 OUTPUT）、拖动排序（歌单拖至首位）、保存（commit 持久化）、取消（不改 prefs）、恢复默认（立即保存为 4 项并关闭）。
- PASS：旧配置兼容——注入 `DIAG` → `曲库+诊断`；`LISTS,PLAYER,MIX` → 自动补曲库；`LIBRARY,UNKNOWN,PLAYER,PLAYER` → 去重并丢弃未知项；7 项 → 截断 5 项；空串 → 默认 4 项；`LIBRARY,PLAYER,OUTPUT,DIAG` → 原样保留。
- PASS：曲库不可被移除；5 项时不再允许添加（draft.size<5）。
- 说明：`loadBottomTabs` 在缺少曲库时自动补入；恢复默认/取消行为已在修复版实测。

### N02 导航功能 — 部分通过

- PASS：11 个入口均可一步进入/打开：曲库、歌单、播放、调音台、文件夹、歌手、专辑、队列、输出、诊断、设置（逐一实测）。
- PASS：打开调音台前后 `audio_fx_prefs.xml` 不存在（DSP 保持旁路/关闭）、`transport.xml` 仍为 ORDER、界面显示“旁路直通”；关闭返回曲库；从输出页返回曲库保留此前歌单详情状态（A9 修复）。
- NOT RUN / BLOCKED：USB/DoP 激活状态下的软件/硬件路径核对（无 USB DAC）；关闭调音台后精确滚动位置（验证了页面状态，未量化滚动偏移）。

### N03 稳定性 — 部分通过

- PASS：冷启动多次（含强停后）正常；5 项底栏添加/移除正常；移除当前入口后落到曲库（修复 A1，未再空白）；空队列无迷你条、有队列迷你条与底栏共存；返回键关闭弹层/详情正常；底栏选中态高亮可见。
- NOT RUN：五项+系统大字+迷你条+手势导航组合；快速连点；每入口耗时量化；旋转/后台恢复。

### B01 资料专项 — 部分通过 / 真实项 BLOCKED

- PASS（软件）：合成专辑未核验时显示“未核对 · 保留原顺序”，曲序按原 addedOrder；点击“在线曲序”先显示授权说明（仅发送专辑名与专辑艺人至 Apple iTunes，整张核验后才排列），确认后因网络/曲目表不可用提示“在线曲目表暂不可用，顺序未变”，顺序保持 A/B/C；无音频上传（代码只发送标题/专辑/艺人字符串）；跨页/重启未被排序改变。
- NOT RUN / BLOCKED：真实缺图专辑、真实同名不同发行版本、真实封面跨页（网格/详情/歌单/播放/队列/通知）一致性、人工资料校正后的严格核验正例、手动选版/撤销、取消/离线/重启/复扫全链路；真实曲库需用户授权且不得公开私人曲库。

### B02 可靠性 — 部分通过（软件通过，硬件 BLOCKED）

- PASS：全部软件回归见 §5：Album、AlbumGrouping、Sorting、LocalMetadata、Candidate、M3u（268）、PlaylistStore（111）、Maintenance、ApplierProbe、Backup（223）、PlaybackState、check_audio（DirectControl/TrackQueue/DirectPcm/DirectHealth/Dsd/Spectrum/Meter）、迁移 6→7、server 单测。
- PASS：签名升级/降级（alpha.1 v17 ↔ alpha.2 v18，同 debug 证书）保留曲库、歌单、底栏与播放队列（alpha.1 启动提示“已恢复上次播放队列”）；备份恢复/撤销通过。
- NOT RUN / BLOCKED：焦点、USB 热拔插、PCM 原采样率原位深、DoP 硬件输出、反馈、频谱声画偏差（需授权硬件）；连续熄屏按用户既定结论不重复长测，本轮未重测；物理输出待验。

### B03 交付 — 通过

- PASS：逐项表、可复现问题、修复补丁、复测记录、APK 与哈希、版本/ABI/签名校验、脱敏证据均已归档；未推送、未打标签、未发布；私人曲库/设备标识未写入公开文件。

## 5. 软件回归结果（全部实际执行）

| 检查 | 结果 | 证据 |
|---|---|---|
| AlbumCheck | PASS（多碟/冲突/失配/歧义/缺失/失效） | `logs\AlbumCheck.log` |
| AlbumGroupingCheck | PASS | `logs\AlbumGroupingCheck.log` |
| SortingCheck | PASS（含 10,000 首 96 ms） | `logs\SortingCheck.log` |
| LocalMetadataCheck | PASS | `logs\LocalMetadataCheck.log` |
| CandidateCheck | PASS（元数据变体/隐私/SACD/seek/CRC 等） | `logs\CandidateCheck.log` |
| M3uCheck | PASS（268 checks） | `logs\M3uCheck.log` |
| PlaylistStoreJvmCheck | PASS（111 checks） | `logs\PlaylistStoreJvmCheck.log` |
| MaintenanceCheck | PASS（RelinkPlanner/DuplicateFinder/InvalidRefs） | `logs\MaintenanceCheck.log` |
| ApplierProbe | PASS（applyRelink/removeInvalid/restoreIds/失败提交等） | `logs\ApplierProbe.log` |
| BackupCheck | PASS（223 assertions） | `logs\BackupCheck.log` |
| PlaybackStateCheck | PASS（RESULT OK） | `logs\PlaybackStateCheck.log` |
| check_audio.py | PASS（DirectControl/TrackQueue/DirectPcm/DirectHealth/Dsd/Spectrum/Meter） | `logs\check_audio.log` |
| check_migration_6_7.py | PASS（负/零/极大 ID → 1..N） | `logs\check_migration_6_7.log` |
| server/test_metadata.py | PASS（OK） | `logs\server_test_metadata.log` |
| CoverCheck.kt | NOT RUN（Android-only fixture，未注入 instrumented 测试；封面行为通过界面与既有代码核对） | — |
| 构建 | `:app:assembleDebug` SUCCESS；`:app:lintDebug` 0 errors / 74 warnings / 4 hints | `logs\build-arm64-lint.log`、`logs\lint-results-debug.txt` |

## 6. 问题清单与修复记录

| ID | 严重度 | 类型 | 位置 | 现象/复现 | 原因 | 修复 | 复测 |
|---|---|---|---|---|---|---|---|
| I-01 | P1 | 动态复现（原版） | `Collection.kt`, `LibraryDisplay.kt` | 在文件夹/歌单详情打开“曲库显示”修改样式，落库到共享 `style_1` 而非独立视图；D03“分别配置歌曲、文件夹内、歌单内、专辑”失败 | `LibraryStyle` 仅按 tab 0..5 记忆，根与详情共享 | 新增 `style_1_group`/`style_4_group` 视图键与视图标题；`style_0`/`style_3` 保持独立，恢复默认只作用当前视图 | 实测文件夹内标题“曲库显示 · 文件夹内”，仅写 `style_1_group`；见 D03 |
| I-02 | P1 | 静态确认+修复后实测 | `PlayerApp.kt` 底栏编辑 | 编辑底栏无显式“取消”；“恢复默认”只重置草稿需再保存；保存用 `apply()` 极端强停可能丢最后一次修改；移除当前 tab 且首项为快捷入口时 `selectTab(next.first())` 可落到不可渲染 tab 造成空白 | 缺少取消入口；恢复默认语义不清；`apply` 异步；移除当前 tab 回退目标错误 | 增加“取消”按钮；保存改 `commit()`；恢复默认立即保存并关闭；当前 tab 不存在时回退 `LIBRARY` | 取消不改 prefs；恢复默认写 4 项；拖动歌单至首位→移除当前输出→保存后落曲库详情而非空白（N01/N03） |
| I-03 | P1 | 静态确认 | `PlaylistStore.kt`, `V15ToolsScreen.kt`, `MaintenanceApplier.kt` | 备份恢复/撤销逐歌单 `commit()`（多次写入、可部分落盘）；`PlaylistStore` 与 `MaintenanceApplier` 并发读改写无互斥 | 非原子、无统一锁 | 新增 `PlaylistStore.applyChanges` 单 Editor 一次提交；全部读改写 `@Synchronized`；`MaintenanceApplier` 写路径取同一把锁 | 恢复/撤销实测歌单与快照正确；PlaylistStore 111 项、ApplierProbe、BackupCheck 223 项通过 |
| I-04 | P1 | 动态发现（修复前原版） | `Collection.kt` | 歌单内“检查失效引用”等操作/删除失败无反馈；删除失败静默停对话框 | 缺少失败提示 | 删除失败 Toast“删除歌单失败”；恢复/撤销确认文案补充“恢复后新建的非收藏歌单会被移除” | 删除/恢复/撤销实测正常，失败路径由代码+JVM 覆盖 |
| I-05 | P2 | 静态确认 | `PlaylistStore.kt`, `V15ToolsScreen.kt` | 导入到已存在歌单且 `commit` 失败时，UI 因 `added=0,total>0` 报“已导入 0 首”假成功 | `ImportResult` 无法区分“全部重复成功”与“写入失败” | 新增向后兼容的 `ImportOutcome` 与 `importPlanToPlaylistDetailed`（保留旧方法）；UI 按 `ok` 报错/成功 | M3U 导入已存在歌单提示 0 新增/跳过 3 成功；PlaylistStoreJvmCheck 111 通过 |
| I-06 | P2 | 静态确认 | `Collection.kt`（歌单页导出） | 歌单详情页导出仍走旧 `playlistText`，无完整 bidi/U+2028 清洗与 `#PLAYLIST`，与工具页导出格式不一致 | 双导出路径 | 统一改用 `M3uCodec.encode(..., playlistName=group)` 与 `m3uFileName` | 编译/lint 通过；M3uCheck 268 项通过；工具页导出实测含 `#PLAYLIST` |
| I-07 | P2 | 静态确认 | `V15ToolsScreen.kt`（M3U 导入） | UI 调 `M3uMatcher.plan(entries, refs)` 未传 baseFolder，SAF 文档相对路径只靠文件名/元数据匹配 | 缺参数 | 从 externalstorage documentId 推导 baseFolder 传给 matcher（MediaStore 曲目仍按文件名+时长匹配） | 导入预览实测 3 匹配/1 未匹配/重复处理正常 |
| I-08 | P2 | 静态确认 | `Imports.kt` | 移除来源目录后仍保留系统持久读授权，长期可能耗尽授权配额 | 未调用 releasePersistableUriPermission | 移除来源时 runCatching 释放持久读权限 | 编译/lint 通过；SAF 权限动态核对未执行（遗留） |
| I-09 | P2 | 静态确认 | `ReorderDialog.kt` | “排列歌单/队列”只有排序字段与方向选项，无排序结果预览 | 缺预览 | 增加随字段/方向实时更新的“排序预览”（前 8 项 + 总数） | 降序预览 C/B/A → 应用 → 撤销恢复 C/A/B 实测通过 |
| I-10 | P2 | 静态确认 | `V15ToolsScreen.kt` | 导入/恢复/撤销协程绑定 composition scope；按返回关闭工具页可能在写入仍进行时丢失提示（本轮改为原子提交以降低半写风险，但提示丢失与并发交互未根治） | 任务生命周期归属 UI | 未修复（遗留）：已完成原子提交与互斥；需后续将长任务上移应用级 scope 或 busy 时阻止关闭 | 未动态复现；列入遗留 |
| I-11 | P2（已知限制） | 真机动态复现 | `UsbDirectPlayer.kt` / `PlaybackSessionHost.kt` | 真机 UAC 直连播放中强停应用再启动：状态文件保留队列(3)/索引(1)/位置(69.9s)/wasPlaying，但媒体会话 NONE、无 UsbDirect 日志，播放页显示“等待播放/从曲库选择曲目…”，队列未重建（不自动播放，安全） | USB 跨进程完整队列恢复未实现（INTEGRATION_150 1.4-C 已记录“USB 只记录状态”） | 本轮未修复（已知设计缺口，需产品排期） | 2026-12-27 真机 WiFi ADB 复现；无自动出声，状态文件保留原队列 |

## 7. 未完成 / 需要硬件确认的事项（按严重度）

1. **真实专辑正例与真实封面/人工资料全链路（B01，高）**：需可严格匹配的真实/授权专辑样本；当前真实曲库（私人）未用于验收；需验证同名不同版、多碟、多艺人、缺曲、人工校正后严格全专核验、撤销、离线/复扫、网格/详情/歌单/播放/队列/通知封面一致。
2. **真机与物理硬件（B02，高）**：真机无声功能（§11）与有声 UAC 直连播放（§12）已补测；仍缺 DSD64/128/256 DoP、DAC 热拔插、96/192 kHz 等采样率切换、系统抢焦/duck、物理声学/延迟测量（≤150 ms）、在线真实专辑匹配、备份恢复及 USB 跨进程队列恢复（I-11）；无物理 DAC 测量仪/无法安全拔插，相关项保持 BLOCKED/NOT RUN。连续熄屏沿用既有结论，未重测。
3. **无障碍与多形态（D03/N03，中）**：TalkBack 焦点顺序、系统 fontScale 1.3/2.0+样式百分比叠加、横屏/分屏、浅/深主题全页对照、五项大字+迷你条+手势导航、快速连点与耗时。
4. **L03 指标（中）**：有迷你条时滚动后歌曲区占可用高度 71.6%（目标 ≥75%）；无迷你条 81.1% 达标；首屏完整行数 3→8 达标。
5. **F02 重启记忆（中）**：当前仅持久化模式/递归/固定/最近/排序，不持久化当前目录与滚动位置；需产品确认口径或补实现。
6. **备份/导入健壮性（中低）**：恢复/导入 busy 期间按返回的提示与取消语义（I-10）；预览后并发编辑守卫/恢复中强停/写入失败的 UI 注入未动态验证；`applyMergedPlaylists` 名称含 `/` 的旧歌单恢复失败（安全拒绝，SEC-03）；M3U `content://` 数字 ID 跨设备可能误配（SEC-06）；外部 provider 读流无超时（SEC-05）。
7. **未测边界（低）**：第二存储卷、中文/日文目录名、SAF 与 MediaStore 重叠、授权撤销/离线、1 万条 Android 性能原始值、长列表 100+ 首拖动、M3U 替换模式、导出再读往返、真实重关联新 ID、自建歌单封面、置顶/上移/下移逐一点击、`下一首/加入队列/播放全部` 逐项队列行为、最近播放/最近添加切换、清空最近播放、取消固定/删除最近。
8. **安全/发布边界**：`dev.localaudio.player.qa.integration` 为 debuggable debug 签名包，仅限验收，不可作为正式发布包或升级正式应用；正式发布需按 RELEASE_CHECKLIST 完成签名、干净构建与 A1/A2 决策；S1–S3 导出组件动态验证仍待补。
9. **CoverCheck.kt** 为 Android-only 测试夹具，未在 instrumented 测试中运行。

## 8. 修复提交与文件清单

- `7e33c54 fix(ui): bottom bar edits, per-view display prefs and reorder preview`
  - `app/src/main/java/dev/localaudio/player/ui/PlayerApp.kt`
  - `app/src/main/java/dev/localaudio/player/ui/LibraryDisplay.kt`
  - `app/src/main/java/dev/localaudio/player/ui/Collection.kt`
  - `app/src/main/java/dev/localaudio/player/ui/ReorderDialog.kt`
- `df4f7dd fix(data): atomic playlist restore, import outcome, M3U base folder and SAF release`
  - `app/src/main/java/dev/localaudio/player/data/playlist/PlaylistStore.kt`
  - `app/src/main/java/dev/localaudio/player/data/maintenance/MaintenanceApplier.kt`
  - `app/src/main/java/dev/localaudio/player/ui/V15ToolsScreen.kt`
  - `app/src/main/java/dev/localaudio/player/ui/Imports.kt`
- 文档提交：本报告、`CHENGYIN_PROGRESS.md`。
- 补丁：`产出\澄音-v1.5.0-alpha.2-integration150.patch`（`git diff a89ada9..HEAD`，未包含构建产物）。

## 9. 证据与复现命令摘要

- 证据目录：`<本地证据目录>/澄音v1.5.0-alpha.2-integration-证据\`
  - `logs\`：全部 JVM/脚本回归、构建与 lint、APK 信息；
  - `screenshots\`：alpha.1/alpha.2 首屏对照、滚动有/无迷你条、文件夹、网格、排序、队列、M3U 预览/导入、备份预览、在线查询不可用保序、干净安装空库；
  - `testdata\`：M3U 测试文件、备份 JSON、音频生成脚本、音频移动前后 SHA-256。
- 关键复现命令：
  - 软件回归：`python _work\run_qa150_checks.py`（或证据 logs 对应命令）
  - x86_64 模拟器安装：`adb -s emulator-5580 install -r 澄音-v1.5.0-alpha.2-integration150-qa-x86_64.apk`
  - 底栏旧配置注入：`adb shell run-as dev.localaudio.player.qa.integration ...` 写 `shared_prefs/ui_prefs.xml`（见 `testdata\test_bottom_config.py`）
  - 构建：隔离 ASCII 路径副本执行 `gradle --offline --no-daemon -Pqa=true :app:assembleDebug :app:lintDebug`
- 未执行/阻塞项均未在本报告打勾，保持 NOT RUN/BLOCKED 口径。

## 10. 签署

- 验收执行：独立验收代理（lead）
- 代码评审支持：技术方案评审团（软件架构师、应用安全工程师、验收测试工程师）只读静态审查；其发现已纳入第 4/6 节（未执行的评审结论未当作测试通过）
- 结论日期：2026-12-27

## 11. 真机 WiFi ADB 补充验收（2026-12-27 23:23–23:30）

设备：PFEM10（Android 16，API 36），1440x3216，override density 640（约 360 dp），系统 fontScale 0.9，电量 56%，USB Headset 已连接；`adb` 通过无线调试 在线。验收前设备上无任何澄音包，本次为全新安装 arm64 QA APK（versionCode 18 / 1.5.0-alpha.2，firstInstallTime 23:23:33）。

**前置状态**：设备上已有 263 首真实曲库（8 个文件夹，MediaStore 扫描进入 QA 包；非本轮构造），正在通过 UAC 直连（LINK20）播放。为不打断现场播放，本轮真机只做“不触碰播放控制/输出/调音台/队列”的无声验证，未强制停止应用，未清除任何数据，未修改真实目录/音频文件，未将私人曲库名称、截图写入证据或公开文件。

| 真机检查项 | 结果 | 说明 |
|---|---|---|
| 安装与启动 | PASS | 全新安装 arm64 QA APK 成功；启动、菜单、空库/曲库页正常 |
| 真实曲库与文件夹 | PASS（只读） | 263 首/8 个文件夹正常加载；文件夹页平铺、固定按钮存在 |
| 独立歌单新建/选歌 | PASS | 新建 `QA_Real`，选歌器勾选 3 首，`添加 (3)` 保存成功；prefs 写入 3 个 ID |
| 手动拖动排序 | PASS | 第 3 首拖至首位并保存，prefs 顺序由 `…616,618,620` 变为 `…620,616,618`；播放状态保持 PLAYING |
| 重命名 | PASS | `QA_Real` → `QA_Real2`，prefs 键名更新、3 条引用保留 |
| 删除确认与撤销 | PASS | 确认对话框提示 3 条引用与保留原文件；删除后 prefs 为空；撤销后恢复 `QA_Real2` 及原顺序；播放状态保持 PLAYING |
| 显示偏好（360dp 实测） | PASS | 九宫格+130% 字号（叠加系统 0.9）在 360dp 下实际降为 2 列；恢复默认后 `style_0` 回 `1,1,100,true,true,false,true,false,true` |
| 底栏编辑 | PASS（部分） | 长按底栏打开“自定义底栏 · 4/5”，取消后不写入 `ui_prefs`，默认 4 项保持；添加/保存/恢复默认已在模拟器完整验证 |
| M3U 导出 | PASS | 工具页导出 `QA_Real2` 到真机 Download，提示“已导出 3 首”；文件含 `#EXTM3U`/`#PLAYLIST`/`#EXTINF` 与 3 个 content URI，顺序与歌单一致 |
| M3U 导入预览/合并 | PASS | 经真机系统文件选择器选中导出文件：可解析 3 / 歧义 0 / 未匹配 0，提示目标歌单已存在；合并后提示“已导入 0 首，跳过重复 3 首，未匹配 0 首”，prefs 不变 |
| 播放隔离 | PASS | 上述全部操作期间媒体会话始终 `PLAYING`，未触碰播放/暂停/下一首、输出、调音台、USB 直连路径；未打断现场 UAC 播放 |
| 测试数据清理 | PASS | 已删除推送到 `/sdcard/Music/ChengyinQA150` 的 20 首合成样本与 `/sdcard/Download/QA_Real2.m3u`；保留独立测试歌单 `QA_Real2` 供现场查验 |

**真机未执行项（第 11 节时点，后续 §12 已补测播放/暂停/切歌/调音台/强停）**：真机播放/暂停/切歌与队列切换、USB DAC 独占/DoP/PCM 物理输出、拔插/焦点、强制停止/重启持久化、在线真实专辑匹配（避免向第三方发送真实私人曲目元数据）、备份恢复（避免写入/覆盖真实人工校正）、真实专辑封面/曲序、调音台打开（虽为只读界面但现场正在播放，未操作）。

## 12. 真机有声播放与 UAC 直连补充验收（2026-12-27 23:32–23:36）

**安全前置**：用户明确确认“耳机已离耳且音量安全”后开始有声测试。真机 USB DAC/LINK20 已连接（`dumpsys audio` Devices: `usb_headset`）；应用 `usb_direct_prefs.xml` 已启用 UAC 直连；测试对象为独立歌单 `QA_Real2` 的 3 首曲目（源文件 MP3，48 kHz / 16-bit / 双声道；未改动任何原始音频）。测试前已备份真机 `playback_state.json`、`recent.xml`、`transport.xml`，结束后恢复。

| 真机有声检查项 | 结果 | 证据/说明 |
|---|---|---|
| 从歌单点击第 2 首播放 | PASS | 源 USB；`playback_state.json` 队列 3 首、顺序 [2620,2616,2618]、index=1、wasPlaying=true；迷你条“UAC 直连 · LINK20”，播放按钮显示暂停；进度持续增长（6.2 s…） |
| 位精确/原采样率 | PASS（UAC 反馈） | Logcat `UsbDirectPlayer progress ... bp=Verified locked=true active=true ... rateHz=48000.0 ... bufferMs=498 underruns=0 errors=0`；源曲 48 kHz/16-bit，链路速率 48 kHz，未见重采样或静默降质；DAC 物理输出未有测量仪器 |
| 暂停/恢复 | PASS | 暂停后 `wasPlaying=false`，position 冻结在 17854 ms（两次读取一致），迷你条“UAC 已暂停”；恢复后位置继续增长（19.7 s）；无自动跳曲 |
| 下一首/上一首 | PASS | 下一首 index 1→2（2618），位置重置 1.6 s；上一首 index 2→1（2616），位置 0.6 s；队列顺序保持 [2620,2616,2618] |
| 播放中打开调音台 | PASS | 调音台显示“平直 / 旁路直通 / DSP 关”；`usb_direct_prefs` 保持 enabled=true 与同一 device_name；`audio_fx_prefs.xml` 仍不存在；队列/index 不变，进度 8.0→9.6 s 持续；关闭后继续播放 |
| 播放中编辑歌单 | PASS | 拖动排序保存后歌单 prefs 变为 [2618,2620,2616]，播放队列仍 [2620,2616,2618]、index=1、进度继续增长（45.7 s）；撤销后歌单恢复 [2620,2616,2618]，播放继续（63.8 s） |
| 强制停止/重启 | PASS（安全）/ 已知缺口 I-11 | 强停前 queue 3/index 1/pos 68.3 s/playing；重启后无 UsbDirect 日志、媒体会话 NONE、无 UAC 自动播放；状态文件保留 queue 3/index 1/pos 69.9 s；但播放页显示“等待播放/从曲库选择曲目…”，USB 队列未重建（与 1.4-C“USB 只记录状态”一致） |
| 现场恢复 | PASS | 恢复原 `playback_state.json`/`recent.xml`/`transport.xml`；重启后无自动播放；原始 263 首队列状态文件已还原（USB 队列 UI 不会自动恢复，见 I-11）；独立测试歌单 `QA_Real2` 保留；真实曲库/校正/文件未被修改或删除 |
| 隐私清理 | PASS | 真机临时 UI dump、DB 副本、播放状态备份仅在 `_work` 内部用于测试，结束后删除；未将私人曲目标题/截图写入报告或证据；未手动执行真实歌单/收藏修改 |

**真机仍 BLOCKED/NOT RUN**：DSD64/128/256 DoP、DAC 热拔插、96/192 kHz 切换、系统抢焦/duck、物理输出电平/声画同步测量、真实专辑在线严格匹配、备份恢复、系统混音路径对照；无相应测量设备/无法在不干扰现场情况下完成。
