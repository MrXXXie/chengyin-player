# 开源参考与移植边界（v1.1.0 调研记录，2026-12-25）

本轮按用户要求对照了三个公开项目。结论先写：**Olbyine 是 AGPL-3.0，不能把代码复制进 GPL-3.0-only 的澄音；Twilight Echo 的音频引擎是 C++/Rust 桌面引擎，不直接移植，只吸收机制；FiiO Control Web Local 的耳机库不在其仓库里、且来自飞傲云端，不能视为 MIT 数据，因此改用 AutoEq 开源数据。**

## 1. Olbyine v1.5.0（https://github.com/Huliang2597/olbyine-music）

- **许可证**：AGPL-3.0；其内置 LyricKt、AMLL、folia MV 样式同为 AGPL-3.0（或 AGPL-3.0-only）。GPLv3 §13 只允许与 AGPLv3 合并后让合并作品受 AGPLv3 约束，无法保持本项目的 GPL-3.0-only。**结论：不复制任何源码/素材/样式表，只借鉴交互与产品设计，全部独立重写。**
- **USB 独占实现**：自研 Kotlin `UsbAudioDriver` + C `olbyine_usb.c`（不是 usbdac）。同格式切歌复用现有流（同 rate/channel/bits 时 `nativeFlush`+pause，不切 alt/重设采样率，关闭后保留 3 秒待复用），错误时 `restartLocked` 原地重设接口与原生流（10 秒内最多 4 次），并重算 base 时间保证 Media3 重试不丢数据。
  - 澄音采用 usbdac 0.2.6，**不移植其 C 驱动**；其“流复用 + 租约 + 原地重启”需要 UAC 队列/多曲架构配合，本轮未改（见 README 已知边界），后续可在 usbdac `DacSession` 层验证 `flush/openStream` 语义后单独立项。
- **歌词**：原生 View 引擎 LyricKt（AGPL）：逐字扫光（时间→x 步进表 + 半行高渐变羽化）、临界/欠阻尼弹簧滚动、双 singer 右对齐收窄。澄音按同样思路**独立实现**了增强 LRC 解析、逐字 clip 扫光、列表自动滚动与 `v1:/v2:` 对唱左右对齐（见 `LyricsScreen.kt`），未使用 LyricKt 代码。
- **EQ/DSP**：10 段图形 EQ（31 Hz–16 kHz，Q=1.41），前级按 `−0.6×最大提升` 预留；USB 直连路径绕过其 EQ。澄音在其思路上扩展为：10 段图形 EQ + 任意 PK/LSC/HSC 参数 EQ + AutoEq 耳机库 + 应用内 biquad DSP（见下）。
- **UI 借鉴**：迷你条→全屏无缝展开、全屏封面、全屏歌词、设置分类；澄音只借鉴方向，改写为 Compose 现有结构（全屏歌词、方形大封面、紧凑曲库、极简底栏、调音台）。
- **内存实践**：`baseline-prof.txt` 启动预编译、解码后 `prepareToDraw()` 提前上传 GPU、按 `maxMemory` 调缓存、去嵌套模糊。澄音采纳：`prepareToDraw()`、按字节限额的 LRU 封面缓存、缩略图/小图分级解码、`onTrimMemory` 清理、移除大面积光晕；baseline profile 暂未引入。

## 2. TwilightEcho Nova（https://github.com/Px-asen/Twilight_Echo）

- **许可证**：Apache-2.0（vendored dstdec 为 LGPL-2.1+；动态链接 soxr）。**Rust + GPUI 只是 Windows 桌面壳，音频引擎是 C++20 共享库**，不直接移植。
- **DSD/DoP**：DSF/DFF 解析、SACD ISO 的 ISO9660 + Scarletbook TOC、DST 解码、DoP 打包（marker 0x05/0xFA 跨回调连续、静音字节、锁定状态机）、DoP/原生 DSD 不转 PCM；当 DSP/音量≠1/变速/重采样时回退 PCM 或旁路并明示。澄音已用 usbdac `DsdDopOutput` 实现 DSF/DFF→DoP（v0.7 真机 CRC 对齐），本轮补齐**DSP 旁路门控**与说明；SACD ISO、DST、DoP 静音状态机本轮不实现（无真实 SACD ISO 测试文件，避免未经验证的声明）。
- **DSP**：double 状态 TDF-II biquad、±4 限幅/NaN 复位，Float32 内部渲染，无 DSP 且格式一致走 passthrough；“是否实际改变信号”决定是否标记 bit-perfect。澄音据此实现：`PeqProcessor`（double biquad、±1 限幅与 clipped 统计）、平直/关闭自动旁路、开启 DSP 即放弃源码位精确并如实标注；DSD 强制旁路。
- **内存**：UI 与引擎分进程、可视化租约、分析缓存有界、图片只上传可见项。Android 移植：封面字节限额缓存、列表 192px / 封面 512px / 背景 128px / 取色 64px 分级解码、`onTrimMemory` 清理、`prepareToDraw`；分析池/频谱驻留暂未大改。

## 3. FiiO Control Web Local（用户仓库 https://github.com/MrXXXie/fiio-control-web-local）

- **许可证**：封装代码 MIT；`site/` 是飞傲官方前端镜像，README 明确页面素材版权归飞傲、仅个人学习本地使用、请勿商业分发。
- **耳机库不在仓库**：仓库只有 AutoEq 页面与接口调用，运行时从飞傲云端 `/ucenter-api/measurement/simple-list`（约 4,544 条）与 `/target/simple-list`（约 4,578 条）取数，`/fasthub/auto-eq/equalize` 服务端生成滤波器；没有内置耳机 PEQ、没有本地 DSP、没有耳机识别。云端数据不能当 MIT 数据再分发。
- **处理**：不搬运 `site/` 资源与飞傲云端数据；改为从 **AutoEq 上游**（MIT）整理 736 款 oratory1990 耳机 PEQ 为本地 `assets/headphones.json`，并在 `NOTICE`、`THIRD_PARTY_NOTICES.md`、`licenses/AutoEq-LICENSE.txt` 中署名（AutoEq 2018-2022 Jaakko Pasanen；测量数据属于各原作者）。

## 4. 本轮落地与未落地

| 项目 | 状态 |
|---|---|
| 全屏逐字歌词（增强 LRC 字级、扫光、自动滚动、对唱左右） | 已实现并编译；真机目视验收待补 |
| 10 段图形 EQ + 任意 PK/LSC/HSC PEQ + 内置风格 | 已实现 |
| 736 款 AutoEq 耳机库（搜索/分类/应用/曲线/频段细调/恢复默认） | 已实现并在真机应用 Sennheiser HD 600 成功 |
| USB DAC 直连 PCM 应用内 DSP（写 DAC 前处理；非位精确如实标注） | 已实现；96k/24-bit 测试 WAV + HD600 预设 CRC32 `AF070FF8` 与独立参考逐字节一致，`clipped=0`，`bp=Verified` |
| DSD DoP 下 DSP 旁路保持无损 | 已实现（DSD 路径不接 DSP，说明文案标注）；本轮未重跑 DSP-on 下 DSD 真机测试 |
| 封面/内存优化（分级解码、字节 LRU、onTrimMemory、prepareToDraw） | 已实现；未做内存占用对比测量 |
| Olbyine 同格式切歌不重开流 / 错误原地重启 | 仅调研（AGPL 不复制、需 UAC 队列/会话架构，未实现） |
| Twilight 的 SACD ISO / DST / 插件系统 / VST3 | 仅调研，未实现 |

## v1.2.0 参考补充

以下按仓库公开许可标识记录。仅研究交互与机制，未导入第三方代码、字体、素材、音频或曲库。项目仍为 GPL-3.0-only，保留 usbdac 对应源码、AutoEq MIT 和第三方声明。

- [Auxio](https://github.com/OxygenCobalt/Auxio)、[Gramophone](https://github.com/FoedusProgramme/Gramophone)、[Phonograph Plus](https://github.com/chr56/Phonograph_Plus)、[Strawberry](https://github.com/strawberrymusicplayer/strawberry) 均标示 GPL-3.0，参考目录、专辑艺人、标签、队列和搜索。
- [Metadator](https://github.com/BobbyESP/Metadator) 与 [Olbyine](https://github.com/Huliang2597/olbyine-music) 标示 AGPL-3.0，仅参考候选核对、封面展开和控制布局。[Twilight Echo](https://github.com/Px-asen/Twilight_Echo) 标示 Apache-2.0，参考专业参数分层。
- [Android 共享媒体](https://developer.android.com/training/data-storage/shared/media) 与 [SAF](https://developer.android.com/training/data-storage/shared/documents-files) 用于两种授权范围。未使用全盘访问权限。
- 手机端查询沿用 iTunes 和 [LRCLIB](https://lrclib.net/docs)，主动确认后才保存资料。第三方封面、歌词不随仓库发布。可选服务使用 [MusicBrainz](https://musicbrainz.org/doc/MusicBrainz_API) 文字搜索，未部署。未使用 [CAA](https://musicbrainz.org/doc/Cover_Art_Archive/API) 素材或 [AcoustID](https://acoustid.org/webservice) 指纹。正式外部使用前需再核对服务条款、提供者许可和封面授权。

## v1.2.1

本次仅改动本地扫描统计和自有 PCM 频谱。双声道作为复数 FFT 实部和虚部，取对称频点的总功率，按 Hann 窗增益归一化。没有新增依赖、远程服务、分析上传或外部素材。

## v1.2.2

格式识别参考 [SACD 数据结构说明](https://github.com/sacd-ripper/sacd-ripper/blob/master/libs/libsacd/scarletbook.h) 中的扇区尺寸、区域目录和音频包字段。解析与检查用 Kotlin 独立实现，没有引入外部解密、驱动或 DST 代码。[Olbyine 1.5.0](https://github.com/Huliang2597/olbyine-music/releases/tag/v1.5.0) 只参考歌词及可见性机制，[Twilight Echo](https://github.com/Px-asen/Twilight_Echo) 只参考桌面音频分析、布局思路。usbdac AAR 及对应源码、GPL 与 AutoEq 声明不变。DoP 的 flush 会重置 marker，未据此推断同格式复用安全。未开启复用或故障重启。

## v1.2.3

参考 [Olbyine 1.5.0](https://github.com/Huliang2597/olbyine-music/releases/tag/v1.5.0) 的歌词可读性与低负荷思路，以及 [Twilight Echo](https://github.com/Px-asen/Twilight_Echo) 的封面配色和音频信息分层。采用澄音现有 Compose 组件独立实现。未导入第三方源码、封面、歌词或字体。
