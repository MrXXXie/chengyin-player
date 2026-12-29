# 澄音 · CHENGYIN

<img src="docs/icon-preview.png" width="96" align="right" alt="澄音图标" />

[MrXXXie](https://github.com/MrXXXie) 开发的 Android 14+ 本地音乐播放器。使用 Kotlin、Jetpack Compose、Media3 和 USB DAC 直连。喜欢这个项目可以到 [GitHub 点 Star](https://github.com/MrXXXie/chengyin-player)。

**CHENGYIN Player · v1.5.0-beta.1-dev25 / 25（源码预览）**。当前公开预览为 dev25，应用候选 `dbddadd`（`3d0f4a4` 仅补充离线诊断与记录）。独立 QA ARM64 已构建并完成有限真机验证；本次不提供 APK、不是正式升级版。日常使用请下载 [v1.2.4 稳定版](https://github.com/MrXXXie/chengyin-player/releases/tag/v1.2.4)。

[dev25 预览说明](docs/RELEASE_NOTES_DEV25.md) · [进度与证据](CHENGYIN_PROGRESS.md) · [1.5 到 2.0](ROADMAP.md) · [验收矩阵](docs/ACCEPTANCE_155.md) · [构建与再链接](docs/CODECS.md) · [发布清单](docs/RELEASE_CHECKLIST.md)

## 两款配套软件

**CHENGYIN Player** 在 Android 上独立播放本地音乐，按需导出诊断日志。**CHENGYIN Audio Monitor** 在 Windows 上独立采集或导入电气数据，与手机事件对时。日常播放无需安装诊断台，也不要求手机连接电脑。

[双端维护计划与数据接口](docs/companion/README.md) · [C2 Pro 操作说明](docs/C2_PRO_TRACE.md)

## 曲库与资料

- 从系统媒体库或授权目录导入。支持文件夹直达、搜索、分类重排、列表/网格、字号和密度设置。底栏默认曲库、歌单、播放、调音台，可改为 2–5 项，可移除曲库。
- 自建歌单可选歌、拖动、撤销、导入导出 M3U。当前备份覆盖歌单和人工校正。换机前另行保留原文件及目录授权信息。
- 在线曲序仅用于发行版和全专曲目唯一对应的专辑。无法核验时保留既有顺序。SACD 的分轨来自镜像本身。人工校正优先，本地内嵌图和目录图优先于自动补图。
- 播放页有曜石黄铜、纯净极简、沉浸氛围三种外观，可设置本地壁纸。调音台含参数均衡器及 AutoEq 预设。

## 播放路径

| 选择 | 行为与限制 |
|---|---|
| 系统输出 | Media3 解码，混音规格由系统决定。AAudio 独占请求单独探测，当前源码在独占播放失败时暂停。 |
| USB PCM | 整数直通优先请求同采样率、同位深。24 位源可在 32 位槽低八位补零。浮点转换和启用 DSP 要区别标注。 |
| USB DSD | Native 和 DoP 分开协商。指定 Native 失败时拒播。DSD 绕过 PCM DSP。不同 DAC 及固件需独立验收。 |

完整构建包含 WAV/RF64/BW64、FLAC、整数 AIFF/AIFC、ALAC、APE、WavPack、DSF/DFF 和双声道 SACD 相关代码。混合 WV 需要对应 WVC。M4A 是容器，AAC 源仍有损。DST、跨速切换及无缝播放仍待独立验收。驱动 Verified 只描述驱动所见数据，物理输出未测。

USB 直连可能绕过系统音量。切换路径前请降低外接设备音量并摘下耳机。

## 隐私与许可

本地播放无需联网。启用资料查询时，可向 iTunes 和 LRCLIB 发送必要的标题、艺人、专辑及时长等文字信息。音乐文件不上传，校正和缓存保存在应用内，不改写原文件。请勿提交私人曲库、日志、壁纸、密钥或 APK。

项目采用 [GPL-3.0-only](LICENSE)，不提供担保。第三方组件见 [NOTICE](NOTICE)、[许可说明](THIRD_PARTY_NOTICES.md) 与 [编解码器清单](licenses/codecs.cdx.json)。旧版功能说明及其测试范围可查对应 Git 版本。
