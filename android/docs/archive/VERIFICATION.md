# 验证记录与边界（v1.1.0）

> **v1.1.0 最终状态（2026-12-25 21:45）**：release APK（versionCode 9 / 1.1.0，62,195,833 B，SHA-256 `62263829590620E61AA9BDD0E444969360A804A01F884F231125A732876B10BA`）已发布到 GitHub Release `v1.1.0`，并已通过 `adb install -r` 安装到真机（`dumpsys package` 确认 versionName=1.1.0 / versionCode=9）后启动验收：曲库 258 首（数据库 `tracks`=258，`LocalAudioProbe%`=0 行，DSD=0 行）、新顶栏单行 CHENGYIN、调音台图形 EQ/耳机库页面正常渲染、Sennheiser HD 600 预设可应用并显示曲线。DSP 真机验证（HD600 CRC32 AF070FF8 与独立参考一致，`clipped=0`，`bp=Verified`）在 v1.1.0 debug 构建（与 release 同源码）上完成；全屏逐字歌词页面已实现并通过编译，**真机目视/交互验收尚未完成**（已列入待办）。手机上的合成测试文件已全部删除并重扫清理。

> v1.0.0 基于 v0.7.0 的全部音频链路验证结果（DSD DoP、无损 PCM、UAC Seek 等代码未改动），并完成图标与界面视觉重设计（「曜石黄铜 · 静谧声学」与「澄镜 · 声阑」图标）。release 构建已编译成功、通过 apksigner 校验（Android Debug 自签名证书，非 debuggable，versionCode 8 / versionName 1.0.0，arm64-v8a，61,948,749 B，SHA-256 `A6AF942E8DD0B3265D8AFB470846C8100ACF11FF769530BDA468F2FAF741F6AB`）。**受测试手机当前离线（Wi-Fi ADB 不可达）限制，v1.0.0 新 UI 的真机截图与安装后首启冒烟尚未执行**；安装后需复核：图标/启动、曲库 258 首、新底栏与播放页、输出页活跃输出卡、UAC 直连播放与 DSD DoP。

> 测试环境：OPPO Android 16（ColorOS 16）手机 + LINK20 USB DAC（UAC2 HIGH，PCM 16/24/32-bit，44.1–768 kHz，hardwareVolume=true，DoP=true，nativeDSD=false）。测试音频均为合成的正弦测试音，不含任何真实歌曲或用户数据。

## 1. 无损 PCM（WAV / FLAC）

| 项目 | 真机日志 / 结果 |
|---|---|
| FLAC 96 kHz / 24-bit（`LocalAudioProbe96k24.flac`） | `dr_flac opened: 96000Hz/2ch/24bit frames=1152000 targetBits=24` → `negotiated: wire=96000Hz/2ch/24bit subslot=3 enc=PCM if=1/alt=2 rateDiffers=false` → `bp=Verified` → `EOF written=6912000` → `done drained=true bp=Verified`；UI 证据CRC32=`0830A3C5` |
| WAV 96 kHz / 24-bit | 直读；`wire=96000Hz/2ch/24bit subslot=3`、`bp=Verified` |
| 真机解码自检（同一 `dr_flac`/WAV/转换/CRC 代码路径） | FLAC 与 WAV 均 `frames=1152000 bytes=6912000 crc=0830A3C5` |
| 离线参考（ffmpeg） | `s24le` CRC32=`0830A3C5`；`s32le`（4B 槽）CRC32=`7DB0D56D`；逐样本 `s32 == s24 << 8`、低 8 位为 0 |
| 44.1 kHz MP3 | `wire=44100Hz/2ch/16bit subslot=2 if=1/alt=1 rateDiffers=false`、`decoder output encoding=2`、`bp=Verified`（有损源如实标注） |

防降级规则：DAC 采样率不一致即拒绝；位深不足即拒绝；FLAC 解码失败不回退 16-bit；FLAC/WAV 提前 EOF 抛错；声道/帧宽/整帧写入校验；WAV float32 标注为转换。

## 2. DSD → DoP（不转 PCM）

测试文件：合成 DSD64 DSF（2.8224 MHz / 2ch / 4.005 s，1,413,120 DSD 字节帧/声道 = 2,826,240 交织字节）。

| 项目 | 真机日志 / 结果 |
|---|---|
| DoP 协商 | `DoP negotiated: src=DSD 2822400Hz/2ch (176400Hz carrier) -> wire=176400Hz/2ch/24bit subslot=3B enc=DOP if=1/alt=2 rateDiffers=false` |
| 流状态 | 初始反馈未锁定时 `NotVerified(FEEDBACK_UNLOCKED)`，约 1.4 s 后 `bp=Verified` |
| 写入完整性 | `DoP EOF ... written=2826240 dsdBytes`（= 1,413,120 字节帧 ×2ch，精确一致）；`DoP done ... drained=true bp=Verified` |
| CRC | 应用计算 DSD 字节流 CRC32=`011E73F3`；独立参考计算（DSF 平面块→位反转→按字节时间交错 MSB-first）同为 `011E73F3` |
| UI | 曲库/播放页格式 `DSD`；UAC 胶囊 `DSD DoP · Verified`；证据 `位=DSD 原始比特 · DoP 封装无损直通`、`wire=176400Hz/2ch/24bit subslot=3B enc=DOP` |
| DSD Seek | 播放中拖动 → `DAC opened ... startFrame=849542`（DSD 字节帧）→ 重新 DoP 协商 176.4k/24bit → `DoP EOF written=1127156`（= (1,413,120−849,542)×2，精确）→ `bp=Verified` |

说明：DSF 存储为 LSB-first，代码逐字节位反转后送入 usbdac；DFF（MSB-first、raw DSD）解析器已实现但未用真实 DFF 文件做真机测试。DFF DST 压缩不支持。DAC 不支持 DoP 或超出 `dopMaxDsdBitRate` 时拒绝播放。

## 3. UAC Seek（PCM / 声音连续性验证到字节层）

| 场景 | 日志 / 结果 |
|---|---|
| FLAC 24/96 播放中拖动 | `startFrame=897696`；重开 15 ms；`wire=96000Hz/2ch/24bit subslot=3`；EOF `written=1525824` = (1,152,000−897,696)×2×3 精确；`done drained=true bp=Verified` |
| WAV 24/96 播放中拖动 | `startFrame=779232`；`wire=24bit subslot=3`；`bp=Verified` |
| MP3 44.1k/16 播放中拖动 | `startFrame=238757`；`wire=44100Hz/2ch/16bit`；`decoder output encoding=2`；`EOF written=448128`；`done drained=true bp=Verified`（最近同步帧，近似） |
| 暂停中拖动（FLAC） | 界面保持 `已暂停 · DAC 保持锁定`、`0:06/0:12`；`startFrame=610272`；重开流无进度推进；恢复后正常继续；停止释放 |
| 系统混音页 Seek | 44.1k MP3 拖动到 `0:06/0:07`，乐观显示并续播 |

机制：UAC worker 收到 `seekTo(ms)` 后中断当前段 → 关闭源与 DAC 会话 → 重新打开并按目标帧定位（WAV FileChannel、FLAC dr_flac seek、MP3 extractor seek+flush、DSD 字节帧）→ 重开 DoP/PCM 流；位置 = 目标帧 + 新流 `playedFrames`。每次重开实测 DAC 打开 14–34 ms，松手到恢复约百毫秒级；未做人耳连续性确认。

## 4. 与开源手机播放器对标（Antigravity 咨询结论，2026-12-25）

- **Auxio、Gramophone、Fossify Music、ViMusic**：Media3/ExoPlayer → 系统混音；**Metro**：系统 MediaPlayer；**Symphony / BlackHole**：Flutter 系统音频栈；**VLC（LibVLC）/mpv-android**：无内置独占 UAC 驱动。Android 14+ 的 `AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT` 受机型/HAL 限制。
- **商业/开源 USB 直通标杆**：usbdac（GPL-3.0-only）具备独占、硬件音量、feedback、DoP/native DSD 与严格 `bp=Verified` 审计；UAPP/HiBy/FiiO/Neutron 强在兼容库、音量曲线/防爆音、缓冲调优、gapless 与细粒度控制。
- **结论**：本应用架构正常且优于多数开源播放器；Host→USB 传输层为可验证 bit-perfect（CRC 与线格式一致），但不能称“端到端绝对无损”。尚缺：外部环回/零差验证、DAC 内部 ASRC 确认、更完善的焦点/热插拔抗干扰、硬件音量 UI/防爆音、gapless 与更广机型兼容库。
- 参考：usbdac SDK docs、DoP Open Standard v1.1、dr_libs。

## 5. UI 设计演进（v0.6 → v0.7 → v1.0.0）

### v1.0.0 重设计（Antigravity「曜石黄铜 · 静谧声学」）
- 色板：纯曜石 `#090A0C`、Surface1 `#111317`、Surface2 `#171A20`、Surface3 `#20242D`；主色由琥珀改为拉丝黄铜 `#D4A359`；矿青降饱和为 `#6FA89F` 仅用于 Verified/状态；紫色改为中性钛灰 `#8B8F99`；三级文字提亮至 `#7F8591`。
- 图标：Antigravity 设计的「澄镜 · 声阑」——270° 开口铂白 C 环（`M71,37 A24,24 0 1,0 71,71`）、钛灰 180° 内静水弧、中心黄铜音核与 3 个锁相点；背景 `#0B0C0F`；新增 monochrome 单色层；顶栏品牌标替换旧琥珀律动方块（预览图 `docs/icon-preview.png`）。
- 底栏：自绘 64dp 极简栏，`#0F1114@95%` + 0.5dp 发丝线，去掉 M3 椭圆指示胶囊，选中项顶部 16×2dp 黄铜短杠；播放页隐藏底栏。
- 曲库：删除「曲库」大标题区块，改为「曲库 · 258 首 · 时长」单行紧凑头 + 在线补全；搜索框去掉可见边框（Surface1）；筛选 chips 去描边、选中改为黄铜淡底；TrackRow 去边框/阴影/渐变，仅当前曲目淡黄铜底。
- 播放页：移除 276dp 圆形光晕与圆形底板，改为 244dp 方形封面（16dp 圆角）；去掉重复的输出/格式胶囊行，改为单行小字元信息；移除底部队列卡。
- UAC 直连页：移除 224dp 圆形光晕，改为 208dp 方形封面（15dp 圆角）；频谱改为黄铜色；状态胶囊保持单一。
- 输出页：`OutChoiceCard` 仅选中态保留 1dp 黄铜描边、未选中改为平面明度分层；新增「活跃输出」摘要卡（设备 + 采样率/格式/独占三列）；移除设备信息/高级折叠卡描边。
- 新增说明：输出方式的双列并排卡与三合一折叠面板尚未落地；本版保留纵向双卡布局并完成上述降噪改造。

### v0.6 → v0.7 已吸收的 UI 评审项

- 播放页/UAC 页隐藏底部导航，UAC 页控制区不再被底栏裁切；底部仅保留「直连技术详情」折叠卡。
- 曲库移除重复统计胶囊行（总数已在副标题、格式计数在筛选条）；顶部副标题字号提高到 10sp；三级文字颜色提亮。
- UAC 封面 276dp → 224dp（图 212 → 164dp）；状态合并为单一胶囊（如 `DSD DoP · Verified` / `无损 · Verified`）；DSD 不显示无意义的 FFT 面板，改为说明文字。
- 输出页：系统输出设备改为折叠（默认显示当前设备）；UAC 卡片说明加入 `DSD DoP`；其余探针/测试音/诊断仍在默认折叠的「高级与诊断」内。
- 底部导航自定义弹窗：未选项改为空心圆，降低整行高亮与描边强度。
- 新增自适应应用图标（深底琥珀均衡器）。

## 6. 明确未验证 / 边界

- 未做 DAC 外部环回（数字/模拟），未测 DAC 内部 ASRC/滤波/音量；`bp=Verified` 来自 usbdac 驱动反馈裁决，CRC 为应用写入字节流校验。
- 未测试 DSD128/DSD256（需 DAC 支持 352.8/705.6 kHz DoP 与对应测试文件）；DSD512 超出 LINK20 768k 载波上限。
- DFF 解析未用真实文件真机验证；DST 压缩 DFF 不支持；多声道 DSD 拒绝。
- MediaStore 是否索引 DSD 取决于系统；某些设备不索引 `.dsf/.dff`。
- 批量在线补全（约 258 首）未跑完；仅验证单曲与进度/取消。
- 未做外部 DAC 兼容矩阵（仅 LINK20）；未做长时间稳定性/热插拔压力测试；未做人耳音质/A爆音确认。
- Debug 探针接收器已从源码移除；仓库不含 APK/签名密钥；发布 APK 需自行签名构建。
- v1.0.0 新图标与新 UI 仅完成编译与 APK 签名校验，**尚未在真机上目视/交互验收**（测试机 2026-12-25 20:00 左右离线）；v1.0.0 release 也无 debug 探针可自动化驱动。安装后应重点检查布局是否溢出、新底栏安全区、图标显示与深色对比度。


---

## 7. v1.1.0 新增验证（2026-12-25，调音台 / 耳机库 / DSP / 全屏歌词 / 内存）

测试环境同前：OPPO Android 16 + LINK20（USB DAC，UAC2，DoP=true）；测试文件为合成 96 kHz / 24-bit 立体声 6 秒 440 Hz WAV（3,456,000 B）与合成 DSD64 DSF。安装的是 v1.1.0（versionCode 9）debug 构建（与 release 同源码，仅 debug 与运行时探针差异；无调试探针接收器）。

### 7.1 USB DAC 直连下的应用内 PEQ DSP

- **系统音效与独占的关系确认**：Android `AudioEffect`/系统均衡器/Dolby 挂在 AudioFlinger/系统混音链路上；USB DAC 直连使用 usbdac 独占接口、绕过 AudioFlinger，因此系统音效无法挂到该链路。**但应用内自建 DSP 可以在写入 usbdac 之前处理 PCM**，因此 USB 独占下 DSP 可行（PCM 源）；代价是输出不再是源码位精确，界面与日志明确标注“非源码位精确”。DSD/DoP 不做 PCM 转换，DSP 自动旁路以保持无损。
- **真机测试（Sennheiser HD 600 AutoEq 预设）**：在调音台 → 耳机库搜索并点击 `Sennheiser HD 600`（头戴，10 段，前级 -6.3 dB），界面显示 `DSP 开 / DSP 生效` 与响应曲线。播放 96 kHz/24-bit WAV：
  - 日志：`progress ... written=3456000 playedFrames=... bp=Verified dsp=Sennheiser HD 600 clipped=0`；`EOF written=3456000`；`done drained=true bp=Verified`；`negotiated ... wire=96000Hz/2ch/24bit subslot=3B enc=PCM if=1/alt=2 rateDiffers=false`。
  - 界面胶囊：`DSP · Sennheiser HD 600 · Verified`；证据卡 `位=应用内 PEQ · Sennheiser HD 600（非源码位精确）`、`CRC = 写入 DAC 的 DSP PCM CRC32=AF070FF8（非环回）`。
  - **独立参考复算逐字节一致**：按 Kotlin 实际精度（preset JSON 数值先转 Float32，系数与滤波状态用 Double，TDF-II 级联，前级 -6.3f，输出 Float32→24-bit 并 `floor(x+0.5)`）对同一 WAV 离线模拟，得到 `AF070FF8`，与真机写入 DAC 的 3,456,000 字节 CRC32 完全一致；`clipped=0`。说明 PEQ 系数、声道状态、写 DAC 字节序与 CRC 计算均正确。
  - 参考未加 DSP 的原始 WAV PCM CRC32=`5F395F9F`（离线计算）；本版未在真机单独重跑 DSP-off 基线（DSP-off 路径代码未改动，v0.7 已用 FLAC/WAV 真机 CRC 验证位深保持）。
- **DSD DoP + DSP 开启时的旁路**：`playDsdSegment` 不接 DSP，状态强制 `dsp=false / lossless=true`，源信息追加“EQ/DSP 自动旁路（DSD 保持无损）”；DSD64 DoP 直通本身已在 v0.7 真机验证（176400 Hz/24-bit enc=DOP，CRC32=011E73F3）。**本轮未在 DSP 开启状态下重跑 DSD 真机播放**（代码路径独立且不引用 DSP）。

### 7.2 耳机库与调音台 UI

- `app/src/main/assets/headphones.json` 收录 AutoEq（oratory1990 测量）736 款耳机 PEQ：522 头戴 + 212 入耳 + 2 平头/真无线；每款含 Preamp 与 10 段 PK/LSC/HSC 的 Fc/Gain/Q。
- 真机 UI 验证：调音台显示“耳机库 736 款 · AutoEq”；图形 EQ 页 10 段柱状滑杆、前级滑杆、全部归零/自动前级/平直关闭；耳机库页搜索 `HD 600` 返回 `Sennheiser HD 600`，点击后 `DSP 开 / DSP 生效`、显示响应曲线与 10 段参数；搜索框、分类筛选（全部/头戴/入耳/平头/真无线）、恢复默认、频段细调入口、内置风格可用。
- 启动与渲染未崩溃；AutoEq MIT 许可与署名已写入 `NOTICE`、`THIRD_PARTY_NOTICES.md` 与 `licenses/AutoEq-LICENSE.txt`。

### 7.3 全屏逐字歌词（实现，真机目视待补）

- 新增 `LyricsScreen.kt`（独立重写，非 LyricKt）：解析标准/增强 LRC（`[mm:ss.xx]` 行时间、`<mm:ss.xx>` 字时间、`[offset:]`、`v1:/v2:` 对唱）、隐式逐字时间、当前行按 token 裁剪扫光、相邻行按距离降透明度、LazyColumn 自动滚动到当前行附近、点击行跳转（系统 Media3/UAC 均支持）、小图背景+渐变、无歌词/纯文本回退、底部进度条。
- 编译通过；未在真机上完成目视/交互验收（测试期间手机锁屏占用了大部分时间，随后用户在播放私人曲目，为避免打扰未强行操作）——列入待验。

### 7.4 内存与图像优化

- Artwork.kt 重写：封面缓存从“128 张固定计数”改为按字节限额 LRU（`maxMemory/20`，8–24 MB）；列表缩略图 192px、播放/UAC 大封面 512px、背景 128px、取色 64px 分级解码；背景与取色不再持有/复用全尺寸封面；解码后 `prepareToDraw()`；`ImageBitmap` 包装用 `remember` 复用；`MainActivity.onTrimMemory` 调用 `trimArtworkCaches`（UI 隐藏/低内存逐级清理）。`decodeScaledFile` 用 `inSampleSize` + 二次缩放，避免整张原图进内存。
- 没有做前后内存占用数值对比（`dumpsys meminfo` 对比待补）；以代码级证据为主。

### 7.5 真机测试清理与正式包安装

- 本次推入的两个合成测试文件（`LocalAudioProbeDSP.wav`、`LocalAudioProbeDSD64.dsf`）已从手机 `/sdcard/Music` 删除并触发媒体扫描；应用曲库重扫后数据库 `tracks` 表 = **258**，`LocalAudioProbe%` = 0 行，DSD 行 = 0（通过 `run-as` 读取应用数据库核对）。
- 正式 release APK 已覆盖安装到测试机并启动验证（v1.1.0 / versionCode 9 / 258 首 / 调音台与耳机库首屏正常）；正式包签名与 debug 包一致（Android Debug 证书），所以无需卸载旧版、数据保留。
- 本机临时构建目录、参考仓库克隆、测试音频与截图脚本在收尾时清理；_check 只保留无线 ADB 密钥与空临时目录。

<a id="v120"></a>
## v1.2.0 本地候选版（10）

前文为历史数据。下面分阶段记录，早期硬件测试不等同于最终发布包验收。

| 范围 | 实际结果 |
|---|---|
| OPPO + LINK20，隔离调试构建 | 私有合成样本验证暂停切歌、顺序连播、列表/单曲循环、随机、手柄排序、移除、滑动切歌、歌词点行、对唱、长行换行及无歌词回退。播放和暂停各注入 30 次快速切歌操作，最终界面可响应。未逐次证明硬件开流成功或主观无爆音。 |
| 96 kHz / 24-bit FLAC | 6 秒双声道，240 Hz 低幅测试信号。3 字节槽，写 3456000 B。DSP 关 CRC32 152A6E18，HD 600 开 C5207243，clipped=0。前者由 ffmpeg s24le 复算，后者由独立 RBJ 双精度滤波与 Float32 量化复算。均匹配。 |
| DoP + HD 600 | DSD64 DSF 每声道 1413120 个 0x69 字节。位反转交错参考 5CF1D772，界面 CRC 同值。176400 Hz / 2ch / 24 bit，DOP，Verified，DSP 自动旁路。并非 DAC 外部环回。 |
| 内存 | 独立测试包不同阶段 PSS 采样约 149659–205765 KiB，未做等负载前后对照，不据此宣称无泄漏。 |
| Android 14 x86_64 模拟器 | 独立测试构建仅调整 ABI 并省略仅 arm64 的 Oboe 链接。Media3 进度、切歌及队列正常。未用模拟器验证 USB、真实扬声器或听感。 |
| 导入 | 旧版索引 3 首。SAF 与媒体库合并 4 首，重复 3 首。关闭递归 1 首，1–4 MB 范围 1 首。撤销全库权限后目录仍可导入 4 首。排除子目录后连续两次 3 首。单文件 DSF 1 首，混音拒播。测试文件删除并重扫后为 0。 |
| 界面 | 模拟器 1080×2400，440 dpi / 默认字号与 540 dpi / 1.25 倍字号。检查曲库、目录、歌手、专辑、收藏、详情、调音台、迷你条、三版播放器、壁纸和同名 LRC。部分页面仅在一种尺寸检查。手动校正已保存并跨重启读取。Room 2→3→4 在模拟器分阶段升级。 |
| 本地自动化 | tools/TrackQueueCheck.kt 与 TrackQueue.kt、ImportPolicy.kt 同编译运行，含 100 轮随机回溯、四种模式、添加/排序/删除、上下限和格式。server/test_metadata.py 仅 loopback mock，覆盖排序、缓存、限流、非法输入和超时。 |
| 构建 | assembleDebug 与 assembleRelease（包含 lintVitalRelease）通过。arm64-v8a，minSdk 34，targetSdk 36。原 Android Debug 证书 v2 签名验证通过，未公开发布。 |

未验收项包括最终 arm64 包的真机安装和全量回归、外置 SD 卡、真实跨卷移动、设备撤销目录权限后的重授权、DFF、DSD128/256、MP3 快速切歌、长歌词连续自动滚动、多机型大字适配和外部服务实网。未取得旧样本，不将新 CRC 与旧 CRC 直接比较。歌单按本地 ID 记录，移动导致 ID 变化时需手动重新加入。默认只读取授权目录内同名 LRC。外部服务器和指纹功能未连接。

## v1.2.1 · Android 测试机 和 LINK20

基线 v1.1.0 标签指向 ff35f86，e105f5d 为后续文档。v1.2.0 对应 c31b35b。v1.2.1（11，arm64）沿用原证书，手机覆盖安装后权限保留，应用 APK 校验与本地一致。全库与原目录合并后，系统有效 ID 260/260，有时长 258/258，时长为空的 FLAC 2 条，跨来源重叠 185 条，索引 260，未入库 0，失败 0。未核验不同文件是否内容相同。

四模式与 100 轮随机测试、44.1–768 kHz 六档 SpectrumCheck 通过。右声道单独发声在手机上可见。USB 48 kHz WAV、96 kHz FLAC 回读 Verified。96 kHz 右声道合成 WAV 在阶段包的写入 CRC 1585E23B 与参考一致，但多次反馈时钟未锁定，不能据此认定链路位精确。合成样本已核对哈希并删除，系统重新索引后共 260 条，测试条目 0。锁屏后应用内索引需要再重扫。

## v1.2.2（12）本地候选

v1.1.0 标签 ff35f86，后续文档 e105f5d。v1.2.0 标签 c31b35b。v1.2.1 标签 ad871cc 在 OPPO 上测试，和本节的 x86_64 结果分开。v1.2.2 只在独立 Android 14 模拟器运行测试构建。正式版 arm64-v8a 构建与 lintVitalRelease 通过，签名证书未变。真机锁屏，未安装该候选。

- SAF 重复问题。模拟器 21 个原始合成 WAV，授权目录内另有同名不同路径 WAV、DSF、同名 LRC 和两轨合成 ISO。修复前同一 WAV 有 MediaStore 与文档两行，共 26 行。修复后系统 22/22、重叠 1、曲库 25 项，重扫及重启不增长。ISO 轨道能显示且系统混音拒播。模拟器样本已清理并重扫为 0。没有验证 SD 卡、SAF 被撤销后重新授权、已有双 ID 歌单引用迁移或真实跨盘移动。
- 界面。默认 440 dpi 和 540 dpi / 1.25 倍大字，检查曲库、匹配设置、播放页、本地 LRC 开关。未部署的回环端点能产生失败计数，可取消并正常离线播放。实际服务未部署。公开古典作品标题的 MusicBrainz 请求返回 HTTP 503，不能确认实网成功率。服务 mock 测试检查限流、缓存、输入、超时与版本标识。
- JVM。tools/TrackQueueCheck.kt、SpectrumCheck.kt、CandidateCheck.kt 和 DsdCheck.kt 与生产 Kotlin 源码一起编译，使用仓库 usbdac AAR 的 classes.jar 和协程库。四模式、随机 100 轮、大小边界、六档 FFT 通过。DSF 和 DFF 的 64/128/256 倍率合成流测试覆盖字节序、跨块 seek、截断。修复 DFF 应跳过 16 字节 FRM8 头的错误。双声道 CRC 9F905D52，独立 Python 一致。真实 DsdDopOutput 对内存 sink 的 3/4 字节槽、左右顺序、05/FA 交替通过。合成 ISO 双轨 CRC 6D5C640D，截断、DST 和异常扇区拒绝。未做受保护内容、真实 ISO 或新包 USB 硬件测试。
- 单轮基准。独立 x86_64 测试构建，21 首合成曲目，强停启动后双向滚动。v1.2.1 冷启动 1831 ms、卡顿 13/104、PSS 124893 KiB。v1.2.2 冷启动 1851 ms、卡顿 9/108、PSS 125311 KiB。CPU 未取得可比数据。单次样本不足以证明性能提升。
- 保留边界。尚无 32 段扩展、全曲动态范围测量、Room 分页、Baseline Profile、硬件回采或 gapless。自动队列仅进程内工作，低置信度候选暂存在内存中，未实现多家同时融合或断点续跑。封面匹配和校正以当前发行信息为限。

## v1.2.3

本地构建 v1.2.3（13），Debug、Release 和 lintVitalRelease 通过。原 Android Debug 证书，arm64-v8a。手机覆盖安装，机上 base.apk SHA-256 与交付文件一致。此前公开 v1.1.0 标签 ff35f86，文档 e105f5d。此前本地 v1.2.0 c31b35b、v1.2.1 ad871cc、v1.2.2 fa58db2。

- 测试机完成媒体库权限、重复目录消重及扫描验证。原始曲库统计不纳入公开记录。
- 手机阶段构建实测系统混音和随机切歌。最终包实测启动及重扫。当前 USB 主机设备列表为空，历史 LINK20 记录不计作本次连接。未复测 DAC、DSP 或 DoP，未解决 v1.2.1 中部分 WAV 的反馈未锁定问题。
- Android 14 x86_64 调试构建隔离了仅支持 arm64 的 Oboe 链接。默认 440 dpi 与 540 dpi / 1.25 倍字号检查播放页。阶段构建验证两首多选播放、收藏、最近、定位当前及一分钟暂停。复现目录扫描期间系统添加媒体导致首次双 ID 问题，改由实时游标核对。修复后两次扫描均为 5 项、合并 2 项，已验证同名 LRC 专注显示，样本清理后重扫 0 项。
- 本版未做后台进程被终止后的定时、原生桌面组件、翻译与罗马音解析、新的性能对照或实网资料匹配验收。

## v1.2.4（14）发布检查

- [x] 基于 Git 导出目录构建。JDK 25、SDK 36、NDK 28.2.13676358、Gradle 9.6.0。修复导入页权限常量后，assembleDebug、assembleRelease 和 lintRelease 共 93 项任务通过。除 README 和 docs 外，112 个受控文件与构建目录逐一核对一致（忽略文本换行差异）。
- [x] 全量 Release Lint 为 0 错误、56 警告、2 提示。警告包括 USB 服务唤醒锁异常路径与超时、Media3 导出服务、反射兼容性和 KTX 建议，未通过禁用规则消除告警。
- [x] TrackQueueCheck、CandidateCheck、SpectrumCheck、DsdCheck、MeterCheck、SortingCheck、AlbumCheck 七组 JVM 检查通过。server 的两项 Python 测试通过。随后只修正了导入界面的权限常量和文档。
- [x] Release 非 debuggable，包名 dev.localaudio.player，arm64-v8a，minSdk 34，targetSdk 36。APK v2 签名校验通过，证书指纹与公开 v1.1.0 一致，沿用 Android Debug 自签名证书。
- [x] 开发阶段 Android 14 模拟器使用静音样本核对在线专辑。5 首反向本地曲号经核验按在线顺序播放，重开后保持。加入多余曲目后，缓存失效且拒绝应用错误版本。歌单及队列重排、撤销、导出读回通过。
- [x] 开发阶段 LINK20 验收包连续熄屏 613 秒。45 条排空记录均反馈锁定、零丢帧和零欠载。8 份 PCM 测试样本的解码 CRC 与应用写入记录一致。
- [ ] 59 次熄屏采样有 1 次未观测到 USB 唤醒锁。仍需检查异常路径、复测最终 APK 的安装升级及长时播放、真实音乐资料匹配、物理 DAC 输出与声画延迟。

APK SHA-256  6c50aa386b1aaa330ec6bd3338fcf41544eadb5ce837bb8b9b14f1b448348c45

## v1.3.0（15）验证状态：本地编译/门禁/JVM 已通过，待独立测试全量回归 / 真机未验证

> 记录日期：2026-12-27。以下仅为本地可复现验证结果，不构成上线签字（独立测试全量回归、真机/实网、正式签名尚未完成）。

- **快照**：`app/build.gradle.kts` 已改为 `versionCode = 15` / `versionName = "1.3.0"`，本轮已提交（commit 见交付说明 / `git log -1`；未打 tag）。
- **已执行的本地验证**：
  - 隔离副本（JDK 25 / Gradle 9.6.0 / SDK 36 / NDK 28.2.13676358，`--offline`）`:app:compileDebugKotlin` BUILD SUCCESSFUL、`:app:assembleDebug` BUILD SUCCESSFUL；debug 测试包 `产出/澄音-v1.3.0-debug-test.apk`（82,064,171 B，SHA-256 `b700de4bab87f07c2ad536447a423f9cb8f7fe1373f4c731b78e7a758cdde39c`，debug 签名，仅测试用，非正式发布包）。
  - U5 负向测试：无 `keystore.properties` 时 `:app:assembleRelease` 在任务图阶段失败并给出中文提示，`app/build/outputs/apk/release/` 无产物；`assembleDebug` 正常（`产出/澄音v1.3.0-验证证据/release-nosign-U5.log`）。
  - 独立测试目录门禁 `bash harness/gate/run-gate.sh`：`TOTAL=5 PASS=5 FAIL=0 OVERALL=PASS`（D1-T1d/T1e、D2-T8a2、D3-T8f、D4-DAO；`产出/澄音v1.3.0-验证证据/gate-latest.log`）。
  - JVM harness（最新源码副本 + 本地 mock）：enrich/legacy/corrupt ALL_PASS；lookup 37 项中仅 T4d 因 F3 修复由“拒绝”翻为命中（预期更新项）；rules 中仅 R2-obs 因指纹加入 discNumber/trackNumber 由相等变为失效（预期更新项）；`../server/test_metadata.py` 5 tests OK。日志：`产出/澄音v1.3.0-验证证据/harness-main-all.log`。
  - KSP 已生成并按快照提交 `app/schemas/dev.localaudio.player.data.AppDatabase/6.json` 与 `MatchDatabase/2.json`；迁移 SQL 由 sqlite3 内存库探针验证（正式 Room migration 测试仍待独立测试补充）。
- **仍未执行**：独立测试全量回归（lookup/enrich/rules/cover/SQLite/baseline + 门禁扩展到 F3/F4/专辑分组/S1-S3/F6）、模拟器/真机测试、真实 iTunes/LRCLIB 实网、真实封面下载、`lintRelease`、正式 release 签名与 U1–U6 升级实测、USB DAC 物理硬件复测。**独立回归时需同步更新 2 条旧期望：T4d（F3 修复后命中）与 R2-obs（指纹已含碟/曲号）。**
- **历史基线（不是 v1.3.0 结果）**：独立测试在 v1.2.4（`aaf8028`）上复现 D1–D4，门禁 `TOTAL=5|PASS=1|FAIL=4|OVERALL=FAIL`（`evidence/gate-latest.log`）；真实专辑实网、模拟器 UI、真机与签名升级项均为 NOT RUN。
- **v1.3.0 工作树改动范围**（代码级，待回归）：D1/D2 跨地区容错与错误语义；D3 中文错误文案；D4 未核验专辑本地曲序（`AlbumOrdering.local`）+ DAO 移除 `ORDER BY title`；D4-R1 缓存恢复前禁止建队；专辑分组 `AlbumGrouping`（`albumArtist` 为空不再回退歌曲歌手）；F3 多碟同名消歧；F4 `albumArtist`/合辑/可校正（Room 5→6、`MatchDatabase` 1→2）；F5 取消/陈旧写入代次保护；F6 `exportSchema=true`、迁移与 journal `ORDER BY`；S1 导出 `PlaybackService` 白名单与命令收口；S2 手动逐跳重定向 + HTTPS 主机白名单；S3 远端字段/歌词清洗限长；S4 `hasCover` 试用 `validCoverFile`；发布签名门禁（缺 `keystore.properties` 时 `assembleRelease` 失败，不回退 debug 签名）。版本号与 User-Agent 更新为 1.3.0。
- **未验证 / 已知边界（如实列出）**：
  - **真机/实网/UI 未测**：真实 iTunes/LRCLIB 响应、真实专辑匹配成功案例、离线/重启/重扫、D4-R1 首帧、各界面一致性、封面下载异常、签名 U1–U6 均未执行。
  - **音乐资料管理页面（M-01..M-08）**：产品规格已定稿（`prep/音乐资料管理页面-产品规格-v1.3.0.md`），**UI 未实现**，列为后续。
  - **遗留实现**：S4 孤儿数据清理、S5 429/5xx 退避与取消后封面清理、旧 `verified_albums` 指纹键清理、F7 归一化统一、自建 `/v1/candidates` 端点接入统一白名单校验均未完成。
  - **测试工具**：独立测试目录的 `src-copy` 冻结在 v1.2.4，`sqlite_order_evidence.py` 写死旧 SQL/结论；新门禁（F3/F4/专辑分组/S1/S2/S3/F6）尚未加入 harness，需在独立测试目录更新后重跑。
  - **音频链路**：本版未改动解码/USB DAC/DoP/Seek/DSP；上一版 LINK20 硬件结果**未重跑**，仅作历史引用（见 §1–§3、§7），且仍不构成端到端 bit-perfect 证明。
  - **签名**：v1.3.0 尚未决定 A1（v3 lineage 覆盖升级）或 A2（新密钥、旧版需卸载重装且数据丢失）；旧 debug keystore 指纹核对与 U1 实测未完成（见 [RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md) §9）。
- **后续执行清单**：[docs/archive/v1.3.0-TEST-PLAN.md](v1.3.0-TEST-PLAN.md) 列出构建/U5 负向测试/门禁/回归/签名升级/真机用例与命令；结果回填 [ROADMAP.md](../../ROADMAP.md) 与 [RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md) 后再判定 GO/NO-GO。
- **关联文档**：[ADR-001](../adr/ADR-001-album-local-order.md) · [METADATA_MATCHING.md](../METADATA_MATCHING.md) · [DESIGN-v1.3.0.md](DESIGN-v1.3.0.md) · [RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md) · [ROADMAP.md](../../ROADMAP.md)

## 原 Android README 的设备实测摘要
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

以上数据覆盖应用写入与驱动回读，未做 DAC 外部环回验证。
