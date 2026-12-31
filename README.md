<div align="center">
  <img src="docs/icon-preview.png" alt="澄音 CHENGYIN" width="112" />
  <h1>澄音 · CHENGYIN</h1>
  <p><b>专注本地音乐的 Android 高保真播放器</b></p>
  <p>简洁的日常曲库，透明的专业音频链路。</p>
  <p><a href="https://github.com/MrXXXie/chengyin-player/releases/latest">下载稳定版</a> · <a href="https://github.com/MrXXXie/chengyin-player/releases/tag/v1.6.0-preview.13">Preview 13 独立验收版</a> · <a href="https://github.com/MrXXXie/chengyin-player/issues">问题反馈</a> · <a href="https://github.com/MrXXXie">MrXXXie</a></p>
</div>

> **开发者与 AI 接手必读**　请先阅读 [长期开发计划与接手指南](DEVELOPMENT_PLAN.md)，核对当前交接点和任务编号，完成后更新进度与下一步。

澄音是一款以本地曲库为核心的开源播放器，面向希望轻松管理音乐并使用 USB DAC 的用户。日常操作力求简洁，专业参数按需展开。项目的目标是：**尽可能保留原始采样率、有效位深与 DSD 数据，明确展示实际输出路径；无法满足设备能力时，如实提示而不是静默降质。** 澄音不是流媒体播放器，在线服务仅用于可选的音乐资料查询。

## 当前开发版

**Preview 16 / 48 · 源码候选，待独立验收。** 本轮集中优化 FLAC 定位、播放连续性、备份撤销和搜索内存。构建、性能、真机和音质结论待补。已发布的预览安装包仍为 Preview 13。

[Preview 16 验收矩阵](docs/P16_HANDOFF.md) · [性能协作任务](docs/P16_PERFORMANCE.md) · [开发进度](CHENGYIN_PROGRESS.md)

[项目文档](docs/README.md) · [预览版变更](docs/preview/README.md) · [Preview 9 历史验收](qa/preview9/README.md) · [协作流程](CONTRIBUTING.md)

## 下载与版本

| 版本 | 用途 | 获取方式 |
|---|---|---|
| **v1.2.4 稳定版** | 日常使用，Android 14+ / ARM64 | [下载 APK](https://github.com/MrXXXie/chengyin-player/releases/download/v1.2.4/chengyin-v1.2.4-release.apk) · [SHA-256](https://github.com/MrXXXie/chengyin-player/releases/download/v1.2.4/SHA256SUMS.txt) |
| **1.6.0 Preview 13** | 最新整合验收包，Android 14+ / ARM64 | [下载及校验](https://github.com/MrXXXie/chengyin-player/releases/tag/v1.6.0-preview.13) |
| **1.6.0 Preview 10** | 独立验收包，Android 14+ / ARM64 | [下载及校验](https://github.com/MrXXXie/chengyin-player/releases/tag/v1.6.0-preview.10) |
| **v1.5.0-rc.5** | 仅供验收，独立 Debug 包，Android 14+ / ARM64 | [下载 QA APK](https://github.com/MrXXXie/chengyin-player/releases/download/v1.5.0-rc.5/chengyin-1.5.0-rc.5-qa-arm64.apk) · [说明与校验](https://github.com/MrXXXie/chengyin-player/releases/tag/v1.5.0-rc.5) |
| 历史版本 | 早期正式版与源码版本 | [全部 Releases](https://github.com/MrXXXie/chengyin-player/releases) |

> RC5 可与稳定版并存，数据独立，仅支持同签名的旧 QA 包升级。请勿卸载稳定版或清数据解决签名冲突。预览版不覆盖稳定版。下载前请对照相应版本的发布说明。

## 核心功能

### 本地曲库与音乐资料

- 授权目录或系统媒体库扫描，支持递归子目录、文件大小筛选与导入诊断；按歌曲、文件夹、歌手、专辑分类查看。
- 支持自定义歌单、批量选歌、拖动排序、撤销、M3U/M3U8 导入导出；中文拼音与自然数字排序，记忆浏览方式。
- 内嵌、目录封面和人工校正优先，支持可选的在线资料补全与歌词。只有整张专辑唯一、完整地匹配发行版本时才应用官方曲序，失败保留原顺序，不改写音频文件。

### 播放体验

- 使用 Jetpack Compose 构建界面，支持深色/浅色主题、封面取色、自定义本地壁纸、简洁/唱片/沉浸式播放外观、歌词、睡眠定时。
- 可配置底栏与曲库布局，调音台独立入口。支持参数 EQ、前级增益和 耳机均衡预设；开启 DSP 时明确区分原样输出与处理后的信号。
- 支持后台播放、媒体控制、播放记忆与频谱显示相关功能，最新版本仍需完成长时和物理声画同步验收。

### 专业音频输出

| 路径 | 设计目标 |
|---|---|
| 系统输出 | Media3 / ExoPlayer，混音规格由 Android 决定，不承诺独占位精确。 |
| USB PCM 直连 | 基于 usbdac 独立 UAC 路径，优先保留原采样率与有效位深。24 位整数样本可在设备支持的 32 位槽低八位补零；不将扩宽误作提升源精度。 |
| Native DSD | 根据设备描述符与规则协商，包含 K17 RAW 兼容路径。指定 Native 不可用时明确拒播；不会伪装为 Native。 |
| DoP | 以 PCM 载波承载原始 DSD 数据；按实际设备能力协商载波规格，DSD 路径绕过 PCM DSP。 |

**USB 直连可能绕过系统音量。** 更换输出方式、连接 DAC 或测试新格式前，请确认外接音量安全并摘下耳机。

## 格式支持（RC5）

| 类别 | 已纳入解码或读取路径 | 仍需注意 |
|---|---|---|
| 无损 PCM | WAV、RF64、BW64、FLAC、ALAC、AIFF/AIFC、APE、WavPack（含 WV + WVC） | 格式、有效位深、文件边界、Seek 与设备组合的完整验收尚未完成。混合 WV 必须有正确 WVC，不能静默使用有损核心。 |
| DSD | DSF、DFF、双声道 SACD ISO（含 DST 相关解码路径） | Native/DoP 规格取决于 DAC；真实 DST、多声道镜像、其他品牌及高倍率连续播放仍需验证。 |
| 有损音频 | AAC、MP3、OGG/Vorbis、Opus | 解码后的 PCM 可进入输出路径，但不应描述源文件为无损。 |

支持代码与真实设备支持是两件事。详见 [编解码器与构建说明](docs/CODECS.md) 和 [验收矩阵](docs/history/ACCEPTANCE_155.md)。

## RC5 历史验收范围

专辑和歌手详情保留迷你播放条，支持拼音首字母搜索、字母导航和固定文件夹。修正 USB 断开时靠近曲尾的进度保存逻辑。歌手列表返回偏移、横屏索引遮挡和末尾分组高亮仍待修复。现有记录不能证明物理输出位精确或无爆音。

[验收摘要与已知问题](docs/rc5/RC5.md) · [正式发布条件](docs/RELEASE_CHECKLIST.md)

## 澄音系列项目

| 项目 | 平台 | 定位 |
|---|---|---|
| **CHENGYIN Player** | Android | 高保真本地播放器、曲库与播放管理、独占音频输出。 |
| **CHENGYIN Audio Monitor** | Windows | 独立配套音频诊断工具，辅助 C2 Pro 电气采集、日志导入、时间对齐及异常分析。 |

两款软件独立运行、分别维护。Player 用 AudioTrace 输出诊断记录；Audio Monitor 用于联测和问题定位，不是 Android 播放器的必需组件。Windows 工具不包含在本仓库的安装包或源码预览中。[接口与联测规范](docs/companion/README.md) · [C2 Pro 诊断说明](docs/C2_PRO_TRACE.md)。

## 从源码构建

技术栈：Kotlin、Jetpack Compose、AndroidX Media3、Room、NDK/CMake、usbdac、dr_flac、FFmpeg 和 WavPack。

```bash
git clone --branch v1.5.0-rc.5 --single-branch https://github.com/MrXXXie/chengyin-player.git
cd chengyin-player
# 准备 JDK 17、Android SDK 36、NDK 28.2.13676358、CMake 3.31.1
# Linux / WSL / macOS 使用对应宿主 NDK，并按 CODECS.md 配置 ANDROID_NDK_ROOT
bash tools/prepare_lossless.sh arm64-v8a
./gradlew -Pqa=true -PqaAbi=arm64-v8a -PlosslessCodecs=true :app:assembleDebug :app:lintDebug
```

完整解码构建需要准备 FFmpeg 和 WavPack 依赖，x86_64 与 Windows 构建另有前置条件，请严格参阅 [构建与再链接](docs/CODECS.md)。开发测试使用独立 QA 包 `dev.localaudio.player.qa.integration`；正式包 `dev.localaudio.player` 的签名和升级门禁尚未关闭，不应使用 debug 签名发布正式升级版。

## 开发路线

1. **交互与检索**　修复详情页返回和字母栏，优化封面转场、手势、实时检索与大曲库定位。
2. **Android 内存**　控制封面缓存、曲库索引和音频预读开销，跟踪万首曲库峰值与长时间播放。
3. **格式解码**　扩充无损格式、DSD 与连续播放矩阵，按设备公开实际能力及限制。

[路线图](ROADMAP.md) · [开发记录](CHENGYIN_PROGRESS.md) · [独立验收矩阵](docs/history/ACCEPTANCE_155.md)

## 隐私、反馈与许可

本地音乐播放无需联网；在线资料查询可选，启用后仅向相应服务发送查询所需文字信息，不上传音乐文件。校正与缓存留在本机。请不要在 Issue 中附私人曲库、真实曲名列表、完整设备地址、签名密钥或原始音频。

欢迎提交 [Issue](https://github.com/MrXXXie/chengyin-player/issues)，建议附上版本/源码 SHA、Android 与 DAC 型号、输入格式、实际输出路径、脱敏错误日志及复现步骤。如有建议或愿意参与测试，也欢迎 Star 或提交 PR。

项目由 **[MrXXXie](https://github.com/MrXXXie)** 开发，采用 **GPL-3.0-only** 许可，无担保。详见 [LICENSE](LICENSE)、[NOTICE](NOTICE)、[第三方许可](THIRD_PARTY_NOTICES.md)。感谢 usbdac、dr_libs（dr_flac）、Oboe、AndroidX、FFmpeg、WavPack 及开源播放器社区。各组件的原始许可、版权信息与对应源码在仓库相关许可文档中保留。
