# 澄音 · Chengyin

<img src="docs/icon-preview.png" width="104" align="right" alt="澄音 · 澄镜声阑图标" />

> 高保真本地音频播放器 · Android · Jetpack Compose · Media3 · usbdac（UAC 直通）
>
> **License: GPL-3.0-only** · 无担保 · 完整许可见 [`LICENSE`](LICENSE) 与 [`NOTICE`](NOTICE)

澄音（Chengyin）是一款面向本地曲库与 USB DAC 直连播放的 Android 高保真播放器。它的核心目标不是“能放”，而是：**在 USB DAC 直连档，把无损文件按源采样率与位深逐位送到外置 DAC；DSD 不转 PCM，直接以 DoP 封装送给 DAC；做不到无损的路径直接拒绝，而不是悄悄重采样/降位深。** 同时保留一个兼容性良好的系统混音档（Media3/ExoPlayer），并在界面上把二者清楚分开。

> 当前开发版本 `v1.3.0`（versionCode 15）：代码改动已在工作树完成，**尚未提交、未做 Gradle 构建、未跑门禁/JVM、未做模拟器与真机验证**（见 [CHENGYIN_PROGRESS.md](CHENGYIN_PROGRESS.md)）；已公开发布的最新版为 `v1.2.4`（versionCode 14）。包名 `dev.localaudio.player`，Android 14+ / arm64-v8a。
> 官方 APK 见 [GitHub Releases](https://github.com/MrXXXie/chengyin-player/releases/latest)；仓库只含源码，不含 APK、签名密钥或任何个人数据。

## 下载安装

- **[下载澄音 v1.2.4 APK](https://github.com/MrXXXie/chengyin-player/releases/download/v1.2.4/chengyin-v1.2.4-release.apk)** · [校验文件](https://github.com/MrXXXie/chengyin-player/releases/download/v1.2.4/SHA256SUMS.txt) · [历史版本](https://github.com/MrXXXie/chengyin-player/releases)
- 构建类型：`release`（非 debuggable，无调试探针）；v1.2.4 的签名证书为 Android Debug 自签名证书（SHA-256 指纹 `856cabff98744b5c72d138f079ca098c39d9fc0588989fef6a5fc752c5817a8e`）。**v1.3.0 起发布 release 必须配置 `keystore.properties`，不再使用 debug 证书**；签名 A1（v3 lineage 覆盖升级）/ A2（新密钥，旧版需卸载重装且数据丢失）待维护者核对旧证书指纹后决定，详见 [docs/RELEASE_CHECKLIST.md](docs/RELEASE_CHECKLIST.md) §9。可自行重新签名后分发；后续若更换私有发布密钥，旧版本需卸载重装。
- 全库扫描需要「音乐和音频」权限，单独授权文件或目录可不授予全库权限；连接 USB DAC 后在「输出」页选择 **USB DAC 直连** 并允许 USB 权限。

---

## v1.5.0 界面与曲库管理基础框架（feature/ui-150，开发中）

> 状态：基础框架代码已落盘并通过 `:app:compileDebugKotlin`、JVM 自检（备份 223 断言、播放记忆 197、M3U 229、曲库维护）与隔离目录 debug 构建；**未提交、未真机/模拟器验收、版本号仍为 1.4.0-dev/16**。详见 [CHENGYIN_PROGRESS.md](CHENGYIN_PROGRESS.md) 的 `v1.5.0 基础框架` 一节。

- 界面：专辑封面网格（`Adaptive(140dp)`、大字单列卡片）、沉浸式专辑详情、歌手详情与关联专辑、全屏简化设置页、当前播放/迷你条更多入口、队列行大字自适应、歌词行清洗与浅色修复、动态取色算法与 320px 封面解码档、深浅色 themeMode（跟随系统/深色/浅色）。
- 音乐管理：系统混音播放队列/进度/模式/随机历史持久化并冷启动恢复到暂停态（不自动出声）；M3U/M3U8 导入预览与歌单导出；重复音乐元数据检查；文件移动后唯一元数据重关联；失效引用修复与撤销；歌单与人工校正版本化 JSON 备份/恢复（人工字段保护、可预览、恢复前快照）。
- 工具入口：设置 → 曲库与备份工具（M3U、曲库检查、备份恢复、播放记忆）；曲库头部 → 专辑/歌手 → 详情页；播放页/迷你条队列入口。
- 数据安全：未改 `audio/`、`playback/`、USB 核心；未升级 Room v7；仅兼容读写现有 `playlists` prefs；不自动播放、不删除/移动原始音频文件、不联网。

---

## v1.3.0 真实专辑核验与音乐资料管理（开发中）

> 状态：`v1.3.0`（versionCode 15）代码改动已在工作树完成，**尚未提交、未做 Gradle 构建、未运行门禁/JVM、未做模拟器与真机验证**；六档证据（已实现/已编译/JVM/模拟器/真机/物理硬件）见 [CHENGYIN_PROGRESS.md](CHENGYIN_PROGRESS.md)。已公开发布的最新版仍是 v1.2.4。

- 专辑在线核验：单地区核验失败或网络失败后继续后续地区，全部地区失败才报中文业务错误；只有整张专辑唯一完整匹配才应用在线曲序；错误提示统一中文，不再出现英文模板异常。
- 顺序保护：未核验/失败/取消/离线专辑按本地曲序显示（碟号 → 曲号 → 文件名自然序 → id），数据库不再用标题序隐式排序；已核验专辑缓存恢复完成前显示「正在恢复已核对顺序…」并禁止播放/建队。决策见 [ADR-001](docs/adr/ADR-001-album-local-order.md)。
- 专辑分组：同一专辑不再因 `albumArtist` 为空而被按歌曲歌手拆成多张卡片；多碟同名曲用本地碟号/曲号消歧；`albumArtist` 可在「校正资料」中人工填写（Room 5→6、match-recovery 1→2）。
- 安全加固：导出播放服务按调用方白名单与命令收口；HTTP 请求改为 HTTPS 主机白名单 + 手动逐跳重定向（最多 3 跳）；远端元数据/歌词清洗限长。设计见 [docs/METADATA_MATCHING.md](docs/METADATA_MATCHING.md)。
- 音乐资料管理页面（统计、专辑版本核对、补全缺失资料、检查错误封面、待人工确认、查看匹配记录、管理封面缓存、开始检查曲库）：**产品规格已定稿，UI 本轮未实现，列为后续**，规格与架构说明见 [docs/DESIGN-v1.3.0.md](docs/DESIGN-v1.3.0.md)。
- 发布签名：缺 `keystore.properties` 时 `assembleDebug` 正常、`assembleRelease` 直接失败（不产出 debug 签名的 release 包）；签名 A1/A2 与升级注意事项见 [docs/RELEASE_CHECKLIST.md](docs/RELEASE_CHECKLIST.md)。
- 测试计划（待独立测试执行）：[docs/v1.3.0-TEST-PLAN.md](docs/v1.3.0-TEST-PLAN.md)。

## v1.2.4 在线曲序与歌单管理

- 在「曲库 → 专辑 → 在线曲序」核对整张专辑。确认后向 Apple iTunes 查询专辑名和艺人。只有唯一版本的曲目能逐一对应时才应用在线顺序。缺曲、版本冲突或查询失败时保留原顺序。
- 改进中文和数字排序、搜索、封面缓存和资料校正。全库在线补全默认关闭，支持取消和继续未完成任务。校正内容留在应用内，不改写原始音频。
- 支持队列存歌单、批量编辑、重排与撤销、M3U8 导出。导出的引用适用于本机。
- 更新播放页、歌词、睡眠定时、USB 前台播放服务与频谱时间处理。

## v1.2.3 曲库和播放交互

- 专辑、歌手、歌单和目录详情采用封面取色与唱片排版。曲库可多选后播放、追加队列或加入歌单，更多菜单保留排序和批量收藏。
- 最近播放在本机保留最近 100 个曲目 ID，可清除。播放页提供收藏和睡眠定时，队列内可定位当前歌曲。睡眠计时依赖当前进程和播放控制器，应用被终止时失效。
- 歌词页支持逐字、逐行和专注大字。专注模式减少背景及滚动动画。设置收纳外观、定时、导入、资料、输出、调音台和诊断。
- 修复目录授权触发媒体索引更新时，同一文件在一次扫描中重复出现的问题。校验和测试范围见 docs/VERIFICATION.md。

## v1.2.2 本地候选版本

- 设置 → 自动匹配资料。默认关闭。启用后在当前进程按队列查询缺失资料，启用时及完成扫描时开始。可取消本轮、关闭、重试或核对待选候选。标题、艺人、专辑、时长严格匹配时才自动保存，已有校正受保护。不会修改音乐文件。查询仅用于元数据，无在线音频。
- 在关闭自动匹配时填入可选 HTTPS 服务根地址，启用后使用该服务。留空时使用 iTunes 与 LRCLIB。服务代码见 server/，没有内置部署地址。
- 扫描按卷、路径、文件名回查无法映射的本地文档。歌词页支持切换逐行与逐字。直连详情提供处理前峰值、RMS、余量及处理后超限样本数。
- 仅通过 SAF 尝试导入未受保护的 SACD ISO。支持范围仅限实验性、2048 字节扇区、双声道、64 倍速原始 DSD、完整帧且按扇区分曲的子集。未验证真实光盘镜像，不支持 DST、加密或多声道。详见 docs/VERIFICATION.md。

## v1.2.1 使用说明

- 扫描结束后，对照 MediaStore 的 ID 集合与本次实际写入的 Room 索引。系统音频包括时长缺失的条目。合并重叠表示同一 ID 从多个来源出现，不代表曲库中有多份文件。大小限制和目录排除可能导致覆盖数低于系统总数。
- USB 直连 PCM 的频谱同时读取左右声道，按真实频带能量自适应显示。只为显示调整刻度，不调整输出音量。DoP 不参与分析。

- 首页“导入音乐”支持全库、多个本地目录、排除子目录和单文件。上下限分别切换 KB、MB、GB，按 1024 进制，留空不限。成功扫描按所选范围同步索引，不删除源文件。
- 选择歌曲、文件夹、歌手、专辑或歌单后点曲目，以当前列表建队。加号追加到队列，歌单按钮加入歌单。歌曲更多菜单可收藏、校正元数据、在歌单中移动或移出。
- 迷你条上滑展开。播放控制行左端选择顺序、列表循环、单曲循环或随机，右端打开队列。拖动左侧手柄排序。模式跨启动保存，队列在当前进程内有效。
- 右上角设置提供外观预览、壁纸、底部导航和输出诊断。调音台在播放页直接可用。
- [版本验证与边界](docs/VERIFICATION.md#v120) · [交互设计](docs/DESIGN.md) · [参考与许可](docs/REFERENCE_NOTES.md)

## 功能

### 1. 曲库与元数据
- 扫描 MediaStore 音频曲库，解析 WAV（`fmt ` / `LIST INFO` / 内嵌 ID3）、FLAC（STREAMINFO / VORBIS_COMMENT）、MP3（ID3v2.2/2.3/2.4 + ID3v1），兼容 UTF-8 / GBK / UTF-16 标签与文件名清洗。
- 技术字段：位深、采样率、声道、码率、编码格式；DSD 文件（DSF/DFF）识别与 DSD 过滤标签。
- **单曲校正**：通过歌曲更多菜单查看、编辑和保存本地资料。查询候选需另行点击，使用 iTunes Search API 与 LRCLIB。v1.2.0 停用非官方网易云接口及整库批量查询。
- 歌词弹窗：支持同步 LRC 高亮与自动滚动、纯文本回退、来源标注、空态提示。

### 2. 两种输出档位
| 档位 | 路径 | 特点 |
|---|---|---|
| **系统混音** | Media3/ExoPlayer → AudioTrack → AudioFlinger（48 kHz 混音器） | 兼容性最好，队列/循环/随机/通知栏媒体控制完整；44.1 kHz 等源会被系统重采样 |
| **USB DAC 直连** | 独立播放线程 → usbdac 0.2.6（Rust UAC 驱动）→ 外置 USB DAC | 绕过 AudioFlinger/AAudio；源采样率与位深精确协商，不重采样；支持进度拖动/暂停/停止；与系统 MediaSession 队列分离 |

### 3. 无损 PCM 与 DSD
- **WAV**：RIFF 直读 PCM 16/24/32-bit；源采样率与位深原样写入 DAC；32-bit float WAV 经 float→int32 转换（界面标注为转换，不冒充位深保持）。
- **FLAC**：使用 **dr_flac** 原生解码（C/JNI），绕过 OEM Android 把 FLAC 降为 16-bit PCM 的 `MediaExtractor` 路径；输出精确 16/24/32-bit 整数至 DAC。
- **DSD（DSF / DFF）**：不做 PCM 解码转换，直接以 **DoP（DSD over PCM）** 封装送给支持 DoP 的 DAC：
  - `DSD64 (2.8224 MHz)` → DoP 24-bit / 176.4 kHz；`DSD128` → 352.8 kHz；`DSD256` → 705.6 kHz；
  - 输入原始 DSD 位流（DSF 按规范做 LSB→MSB 位反转；DFF 直接使用 MSB-first 交织字节），由 usbdac `DsdDopOutput` 打包为 24-bit DoP 帧（`0x05/0xFA` 交替 marker）；
  - 若 DAC 不支持 DoP（`capabilities.supportsDop == false`）或超出 `dopMaxDsdBitRate`，直接拒绝并报错；
  - DSD 仅支持单声道/立体声 raw DSD（DFF 的 DST 压缩不支持）；原生 DSD（非 DoP）未实现（当前测试 DAC 不支持）。
- **无损硬性校验**：协商结果必须 `rateDiffers == false`、`encoding == PCM`（或 DoP）且位深/声道/槽位匹配，否则拒绝；FLAC 按 STREAMINFO 总帧数、WAV 按 data 块校验提前 EOF；整帧写入校验；解码器输出编码校验。
- **目录授权**：系统索引没有收录的 DSF/DFF 可通过“导入音乐”选择本机目录或单文件。扫描成功不代表设备支持解码。

### 4. 进度与跳转（Seek）
- 系统混音页：可拖动进度条，拖动时显示目标时间，松开后 `seekTo`，并保持乐观进度显示直到播放器追上；修复了时长刷新打断手势、切歌残留等问题。
- UAC 直连页：可拖动进度条，松手后 worker 关闭旧 DAC 流/会话，源定位到目标帧并重开 DAC 流继续：
  - WAV：`FileChannel` 帧级精确定位；
  - FLAC：dr_flac `drflac_seek_to_pcm_frame` 帧级精确；
  - MP3/AAC：`MediaExtractor.seekTo(CLOSEST_SYNC)` + `MediaCodec.flush()`（最近同步帧，近似跳转）；
  - DSD：按 DSD 字节帧定位（源字节帧精确）；
  - 暂停中可拖动，保持暂停；恢复后从目标位置继续。
- Seek 后 CRC 从跳转点重新累计；无损/DoP 线与采样率校验仍生效。

### 5. 界面
- 设计语言：**「曜石黄铜 · 静谧声学」**（由 Antigravity 设计）：纯曜石暗底 `#090A0C`、拉丝黄铜主色 `#D4A359`、矿青 `#6FA89F` 仅用于校验/活跃状态；以明度分层替代卡片描边与堆叠胶囊。
- 应用图标：**「澄镜 · 声阑」**——270° 开口铂白 C 环 + 钛灰内静水弧 + 拉丝黄铜音核与 3 个锁相点；同时提供单色层（Android 13+ 主题图标）与顶栏品牌标。
- 默认底部导航：**曲库 / 播放 / 输出**（64dp 极简栏、无 M3 椭圆指示胶囊、选中项顶部 16×2dp 黄铜短杠；播放页沉浸式隐藏底栏）；**「诊断」默认隐藏**，可在顶栏齿轮 →「底部导航」中自定义并持久化。
- 曲库：单层紧凑顶栏（曲库 · 数量/时长 + 在线补全）、低噪搜索框、无描边筛选 chips、无边框曲目行与统一 16dp 对齐；播放中曲目以黄铜淡底与均衡条标识。
- 播放页可选曜石黄铜、纯净极简或沉浸氛围，切换不重建音频会话。点封面看歌词，左右滑切歌，下滑收起。
- 直连页显示协商格式、Verified 回读及 DSP 状态。详细参数和写入 CRC 在下方折叠面板。
- 输出页：双模式卡片（系统混音 / USB DAC 直连）、**活跃输出摘要卡**（设备 + 采样率/格式/独占三列）、USB DAC 选择与授权；系统输出设备折叠；**高级与诊断默认折叠**（AAudio 探测、AudioTrack 直通探测、DAC 能力、测试音、完整诊断报告与诚实性说明全部收纳其中）。
- 在线补全、歌词弹窗、本机与音频能力卡（机型/系统/固件/SoC/内存/屏幕/混音属性/AAudio 属性/输出设备/引擎版本）。

### 6. 调音台：耳机库 · EQ · DSP（v1.1.0 新增）
- **入口**：顶栏调音台图标（曲库/输出页）、播放页/UAC 页顶部调音台图标、输出页「活跃输出」卡「调音台 · 耳机库」。
- **10 段图形 EQ**：31/62/125/250/500/1k/2k/4k/8k/16k Hz，±12 dB 柱状滑杆（可拖动/点按），前级增益 -24…0 dB，一键「自动前级（-0.6×最大提升）」「全部归零」「平直 / 关闭 DSP」。
- **耳机库**：**736 款 AutoEq 耳机 PEQ**（oratory1990 测量；522 头戴 + 212 入耳 + 2 平头/真无线），支持搜索、分类、曲线预览、频段增益细调、恢复默认；数据本地离线，来自 AutoEq（MIT），不含任何飞傲云端/镜像素材。
- **内置风格**：流行 / 低音 / 人声 / 监听平直（PK/LSC/HSC 参数 PEQ）。
- **DSP 实现**：`DspEq.kt` 应用内自建 PEQ——RBJ 双二阶（PK/LSC/HSC）、Double 精度系数与 TDF-II 状态、前级增益、±1 限幅并统计 clipped；作用于 **USB DAC 直连的 PCM 写入前**。界面/证据卡会如实标注 `DSP · 预设名` 与「非源码位精确」。
- **USB 独占与 DSP 的关系（已确认）**：Android 系统音效（AudioEffect/Dolby/系统 EQ）挂在 AudioFlinger 混音链路，**无法挂到绕过 AudioFlinger 的 UAC 直通**；但应用内自建 DSP 可以在 usbdac 写入之前处理 PCM，所以 **USB 独占下 DSP 可行**（PCM 源）。代价是放弃源码位精确；关掉 DSP 或选「监听平直」即恢复原始位精确直通（平直/空 bands 自动旁路）。
- **DSD 与 DSP**：DSD/DSF/DFF 走 DoP 直通、不转 PCM，因此 **DSP 对 DSD 自动旁路**（保持无损）；界面与源信息会标注“EQ/DSP 自动旁路（DSD 保持无损）”。系统混音档当前未接入此 PEQ。
- **全屏逐字歌词**：增强 LRC（`<mm:ss.xx>` 字级时间）逐字扫光、标准 LRC 隐式逐字扫光、`v1:/v2:` 对唱左右对齐、自动滚动到当前行、点击行跳转、封面小图背景（无重模糊）、纯文本/无歌词回退、底部进度条（独立实现，非 LyricKt 代码）。
- **内存优化**：按字节限额的封面 LRU（`maxMemory/20`，8–24 MB）、192/512/128/64px 分级解码、`prepareToDraw()`、`ImageBitmap` 复用、`onTrimMemory` 清理；移除圆形光晕与全屏重模糊。

### 7. 已验证结果（真机实测）
在 OPPO Android 16（ColorOS）手机 + LINK20 USB DAC（UAC2，PCM 16/24/32-bit，DoP=true，nativeDSD=false）上实测：

| 项目 | 结果 |
|---|---|
| 96 kHz / 24-bit FLAC（dr_flac） | `wire=96000Hz/2ch/24bit subslot=3 enc=PCM`、`rateDiffers=false`、`bp=Verified`；写入 6,912,000 B；PCM CRC32=`0830A3C5`，与 ffmpeg s24le 参考完全一致；真机解码自检（FLAC/WAV）同 CRC |
| 96 kHz / 24-bit WAV | 直读 24-bit、`wire=24bit subslot=3`、`bp=Verified`；真机自检 CRC=`0830A3C5` |
| 44.1 kHz MP3 | `wire=44100Hz/2ch/16bit`、`rateDiffers=false`、`bp=Verified`；16-bit 有损解码如实标注“有损源” |
| DSD64（DSF，2.8224 MHz） | `DoP negotiated: src=DSD 2822400Hz/2ch (176400Hz carrier) → wire=176400Hz/2ch/24bit subslot=3B enc=DOP rateDiffers=false`；`bp=Verified`；EOF 写入 2,826,240 DSD 字节（与源 DSD 字节完全一致）；DSD CRC32=`011E73F3`，与独立参考计算一致 |
| **DSP（v1.1.0，USB DAC 直连 PCM）** | 96k/24-bit WAV + 耳机库 AutoEq `Sennheiser HD 600` 预设（10 段 PK/LSC/HSC，前级 -6.3 dB）：`wire=96000Hz/2ch/24bit subslot=3B enc=PCM`、`bp=Verified`、`clipped=0`、写入 3,456,000 B；界面/日志 `DSP · Sennheiser HD 600 · Verified`；DSP PCM CRC32=`AF070FF8`，与按 Kotlin Float32 参数精度独立复算逐字节一致（非源码位精确） |
| UAC Seek（FLAC 24/96） | 拖动到 `startFrame=897696`；重开流后 24bit/Verified；剩余写入 1,525,824 B = (1,152,000−897,696)×2×3，精确；正常 drain 完成 |
| UAC Seek（WAV / MP3 / DSD64） | WAV `startFrame=779232`；MP3 `startFrame=238757`（44.1k/16）；DSD64 `startFrame=849542` 字节帧，剩余写入 1,127,156 B = (1,413,120−849,542)×2，精确；均 `bp=Verified` |
| 暂停中 Seek（FLAC） | 保持暂停（`0:06/0:12`、无进度推进），重开流仍 24bit，恢复后继续，停止正常 |
| 系统播放页 Seek | 44.1k MP3 拖动到 0:06/0:07，进度条正常续播 |
| 历史在线补全 | v1.1.0 的旧接口结果不作为本版验收依据。 |
| 本机信息 | 机型、Android/固件/SoC/ABI/内存/屏幕刷新率、混音 48k/192 帧、AAudio 属性、输出设备采样率、引擎版本均成功读出 |

> 详细构建/测试记录见 [`docs/VERIFICATION.md`](docs/VERIFICATION.md)。上述结果只证明**应用侧解码/转换/写入数据与 usbdac 驱动回读层**；**未做 DAC 外部环回**，不能据此宣称“端到端整机 bit-perfect”。

---

## 构建

### 环境要求
- JDK 17 或更新（开发时使用 JDK 25）
- Android SDK Platform 36（`compileSdk = 36`，`targetSdk = 36`，`minSdk = 34`）
- Android NDK `28.2.13676358`
- CMake `3.31.1`
- Gradle 9.6.0（仓库已包含 `gradlew` / `gradlew.bat` / wrapper jar）
- 网络可访问 Google Maven / Maven Central（首次构建下载依赖）

### 步骤
```bash
# 1. 设置 Android SDK 路径（ANDROID_HOME 或 local.properties 的 sdk.dir）
# 2. 构建 debug APK
./gradlew assembleDebug
# 输出：app/build/outputs/apk/debug/app-debug.apk

# 3. 构建发布包并运行 Release Lint
./gradlew assembleRelease lintRelease
# 输出：app/build/outputs/apk/release/app-release.apk
```
本仓库 `settings.gradle.kts` 通过 `maven { url = uri("local-maven") }` 解析 `dev.usbdac:usbdac:0.2.6`（GPL-3.0-only，见 NOTICE），无需额外私有仓库。

> **v1.3.0 发布签名说明**：`assembleRelease` 需要仓库根目录存在 `keystore.properties`（已被 `.gitignore` 忽略，禁止提交；字段模板见 [docs/RELEASE_CHECKLIST.md](docs/RELEASE_CHECKLIST.md) §9.2）。缺失该文件时 `assembleDebug` 与 `lintRelease` 正常，任何 release 打包/签名任务会在任务图就绪时失败并给出中文提示，**不会产出 debug 签名的 release 包**。`signingMode=standard` 直接产出已签名的 `app-release.apk`（新 release 证书，v2+v3）；`signingMode=lineage`（A1）产出未签名的 `app-release-unsigned.apk`，需再执行受控的 `apksigner sign --lineage` 步骤。不要把 keystore、口令或 `keystore.properties` 提交到仓库。

### 依赖版本（见 `gradle/libs.versions.toml`）
- Kotlin 2.4.x / Compose BOM 2026.06.01 / Activity Compose 1.13.1 / Lifecycle 2.10.0 / Coroutines 1.11.0
- Media3 1.11.2 / Room 2.8.5 / KSP
- usbdac 0.2.6（`local-maven`，GPL-3.0-only）
- dr_flac v0.13.5（`app/src/main/cpp/dr_flac.h`，MIT-0 / Unlicense）
- Oboe 1.11.2 头文件与预编译库（`app/src/main/cpp/oboe/include`、`app/src/main/jniLibs/arm64-v8a/liboboe.so`，Apache-2.0）

### 工程结构
```text
LocalAudioPlayer/
├── app/
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── cpp/                 # flacdirect.c（dr_flac JNI）、oboe_engine.cpp、CMakeLists.txt、dr_flac.h、oboe headers
│       ├── java/dev/localaudio/player/
│       │   ├── audio/           # UsbDirectPlayer（UAC PCM/DoP、seek）、FlacDirectNative、频谱、输出探测
│       │   ├── data/            # Room、LocalTagReader、OnlineMetadataService、EnrichmentStore、LibraryRepository
│       │   ├── playback/        # Media3 PlaybackService
│       │   └── ui/              # PlayerApp、OutputScreen（精简输出页）、OutputEvidenceScreens（诊断页）、Artwork、Theme
│       ├── jniLibs/arm64-v8a/   # libc++_shared.so、liboboe.so
│       └── res/                 # 主题、自适应图标、USB device filter
├── gradle/                      # wrapper + libs.versions.toml
├── local-maven/                 # usbdac 0.2.6 AAR + POM（GPL-3.0-only）
├── third_party/                 # usbdac v0.2.6 对应源码归档（GPL 义务）
├── licenses/                    # Apache-2.0.txt
├── docs/VERIFICATION.md         # 真机验收记录与边界
├── LICENSE                      # GPL-3.0-only 全文
├── NOTICE                       # 第三方组件与在线服务声明
├── THIRD_PARTY_NOTICES.md       # 许可摘要
└── README.md
```

---

## 隐私与在线服务
- **无账号、无遥测、无广告、无统计 SDK**。
- 本地播放、解码、UAC 直通、DSD DoP 全部离线完成。
- 仅当你主动点击「查询在线候选」或开启自动匹配时，应用才通过 HTTPS 向下列服务发送**文字元数据**（标题、艺术家、专辑、时长；**绝不发送音频文件**）：
  - iTunes Search API（Apple）— 元数据与封面；

  - LRCLIB（lrclib.net）— 同步/纯文本歌词，User-Agent 标识为 `Chengyin/1.3.0 (Android; dev.localaudio.player)`（v1.2.4 及以前为 `1.2.4`）。
- 校正结果存入 Room，封面存放在应用私有目录。兼容旧版 enrichments.json，不写回音乐文件。壁纸仅在本机采样和显示。
- 公开仓库不包含调试探针、设备标识、签名密钥或私人数据；诊断信息仅在应用内显示，不上传。

---

## 已知边界与诚实声明（请先读）
1. **不是端到端 bit-perfect 证明**：应用侧能保证的是：源文件解码/转换后的 PCM/DSD 数据、写入 usbdac 的字节流 CRC32、usbdac 与 USB DAC 协商出的线格式，以及 usbdac 驱动的 `bp=Verified` 回读。没有做 DAC 外部环回（数字输入→ADC 回采）或模拟端零差测试；DAC 内部 ASRC/升频/滤波/音量不可从手机观测。
2. **DoP 无损的含义**：DSD 位流被原样装入 24-bit PCM DoP 帧，由 DAC 端解码；这属于无损封装传递，不是把 DSD 解码成 PCM。DAC 是否真正解码 DoP 由硬件能力决定（`supportsDop` 已核对并真机验证）。
3. **格式范围**：WAV（16/24/32-bit PCM；32-bit float 转换）、FLAC（16/24/32-bit）、DSF/DFF raw DSD（单/立体声，DoP；DFF 的 DST 压缩不支持）、MP3/AAC/OGG（系统解码为 16-bit 有损路径，界面标明 PCM 转换）。其他无损格式（ALAC/APE/WV/AIFF）>16-bit 或未知位深会拒绝播放，不做静默降级。
4. **DSD 曲库**：部分机型无法自动建立索引，可手动授权文件或包含它的文件夹。混音队列不纳入 DSD，直接选择时提示启用 USB。
5. **UAC Seek**：通过关闭并重新打开 DAC 流/会话实现（实测打开约 14–33ms，松手到恢复出声约百毫秒级），可能有极短停顿或轻微爆音；尚未做人耳确认。Seek 后 CRC 只覆盖跳转后的写入段。FLAC/WAV/DSD 为帧/字节帧精确，MP3/AAC 落到最近同步帧。
6. **系统混音档**：仍走 Android AudioFlinger 的 48 kHz 混音器，44.1 kHz 等会被系统重采样；只有 USB DAC 直连档才绕过 Android 重采样。
7. **界面/系统兼容**：仅在 OPPO Android 16 + LINK20 DAC 上实测；其他机型/OEM 的 MediaStore、USB 权限、ColorOS/Android 版本差异未全面覆盖。AAudio 独占在 ColorOS 通常被系统白名单回退为 SHARED（应用内已如实说明）。
8. **资料检索**：只用文字和时长，不上传音频或指纹。网络失败可直接手动校正。可选服务见 [server](server/README.md)，默认不连接。
9. **直连队列**：独立于 MediaSession。自动切歌等待排空，手动切歌中断旧任务。逐首关闭并重新协商，存在间隔，无 gapless、通知栏控制及硬件音量 UI。
10. **构建与签名**：官方 APK 发布在 GitHub Releases；仓库不含 APK 与密钥。v1.2.4 及以前的 release 使用 Android Debug 自签名证书；**v1.3.0 起 release 不再回退 debug 签名，必须配置 `keystore.properties`**（缺失时 `assembleRelease` 失败）。签名切换 A1（v3 lineage 覆盖升级）或 A2（新密钥、旧版需卸载重装且应用数据全部丢失）待维护者核对旧指纹后决定，详见 [docs/RELEASE_CHECKLIST.md](docs/RELEASE_CHECKLIST.md)。使用不同签名覆盖安装前需卸载旧版。
11. **DSP/EQ 边界**：PEQ 仅作用于 USB DAC 直连的 PCM 源，开启即非源码位精确；DSD/DoP 自动旁路以保持无损；系统混音档目前不受调音台 EQ 影响。耳机库为 AutoEq MIT 数据（736 款 oratory1990 测量），不是飞傲官方/云端耳机库。
12. **歌词**：已用合成样本检查对唱、逐字、点行与切歌回退。支持内嵌 USLT 和 FLAC 歌词字段，授权目录中同名 LRC 优先于在线缓存。
13. 同格式流复用、原地重启、DST 及私有签名没有引入。项目只播放本地文件。

---

## 许可与对应源码
- 本项目整体以 **GNU GPL v3 only（GPL-3.0-only）** 发布，详见 [`LICENSE`](LICENSE) 与 [`NOTICE`](NOTICE)。
- 因链接 **usbdac 0.2.6（GPL-3.0-only）**，整体组合作品须按 GPLv3 发布；`usbdac` 未修改，其 0.2.6 对应源码归档见 `third_party/usbdac-0.2.6-source.tar.gz`（上游 `https://github.com/johnneerdael/usbdac` 标签 `v0.2.6`，SHA-256 见 NOTICE）。
- dr_flac（MIT-0 / Unlicense）、Oboe / AndroidX / Kotlin / Gradle wrapper（Apache-2.0）、libc++（Apache-2.0 WITH LLVM-exception）的声明见 `NOTICE` 与 `licenses/Apache-2.0.txt`。
- 如果你想使用非 GPL 许可，必须移除 usbdac 并替换为非 GPL 的 USB 音频后端。

## 参与/反馈
- 欢迎通过 GitHub Issue 报告机型兼容性、DAC 能力、DSD DoP 或 Seek 问题；报告时请附：机型/Android 版本、DAC 型号与 UAC 能力、音频格式/位深/采样率、应用内 `直连技术详情` 的 wire 行与 `bp` 状态（请勿附私人曲名或文件）。
- 提交代码即表示同意以 GPL-3.0-only 授权。

## 致谢
- [usbdac](https://github.com/johnneerdael/usbdac)（GPL-3.0-only）— 直接 USB DAC 驱动与 DoP 封装；
- [dr_libs / dr_flac](https://github.com/mackron/dr_libs)（MIT-0 / Unlicense）— 无损 FLAC 解码；
- [Oboe](https://github.com/google/oboe)（Apache-2.0）、[Android Media3](https://github.com/androidx/media) 与 Jetpack Compose / Room（Apache-2.0）；
- [AutoEq](https://github.com/jaakkopasanen/AutoEq)（MIT，Copyright 2018-2022 Jaakko Pasanen）及 oratory1990 测量数据 — 耳机库 736 款参数 EQ 预设；
- 调研参考（未复制代码/素材）：[Olbyine](https://github.com/Huliang2597/olbyine-music)（AGPL-3.0，仅交互/产品思路）、[Twilight Echo](https://github.com/Px-asen/Twilight_Echo)（Apache-2.0，引擎/内存/DSP 机制参考）、用户仓库 FiiO Control Web Local（MIT 封装；其飞傲云端耳机数据与前端素材未使用）；
- 参考并致谢开源 Android 播放器社区（Auxio、Gramophone、Metro、ViMusic、Fossify Music、Symphony、BlackHole、VLC、mpv-android 等）的公开设计与讨论；本项目未复制其代码。
