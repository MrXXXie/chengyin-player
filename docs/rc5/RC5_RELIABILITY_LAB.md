# RC5 独立可靠性回归与万首曲库基线

[PR #3](https://github.com/MrXXXie/chengyin-player/pull/3) 仍以 `1d5c47f` 交接，应用源码 `9ec403f`。本轮从其分出 `qa/rc5-reliability-baselines`，受测提交 `a0cbba6bb88428897dccca92317f224f428953cf`。只改 androidTest、桌面工具和文档；播放器源码、音频参数、应用数据库版本及发布流程不变。复核 #3 不必换分支。要复核本轮，用 `git diff 1d5c47f..a0cbba6`。

## 本机测到什么

ARM64 AOSP Android 16（API 36 / BE2A.250530.026.D1），Pixel 7 配置、1080×2400 / 420 dpi、4 核、3072 MiB、SwiftShader、无声。下列 PASS 仅表示指定检查通过，不代表 USB 硬件或性能达标。[脱敏数字与逐轮采样](RC5_RELIABILITY_RESULTS.json)。

| 层级 | 结果 | 证据与边界 |
|---|---|---|
| 离线主机 | PASS | 30/30：编译 1、JVM 22、Python 7 组。增加曲库、排序、备份、歌单、元数据、诊断等。用当前 6→7 SQL 在主机 SQLite 检查 3 个数据集与 5 个回滚点，不是正式包升级。 |
| Android 构建 | PASS | 完整无损 ARM64 QA 及测试 APK，均通过 APK 签名校验；主包清单核对源码 SHA。Lint 0 错误、86 警告、3 提示；按严重性、规则、消息、文件对比无新增。 |
| 实际播放线程 + 模拟 USB | PASS | 原有 32 项 + 新的按速率接收 Native DSD64→128→64。对 PCM、Native、DoP 做格式及字节核对。保留原加速断言，见下文预读风险。 |
| 资源压力 | PASS | 20 轮共 20,480 次短曲连播、61,440 次随机控制、40 次丢失、980 次过期焦点授权。含预热和格式序列共 20,868 项逐字节核对。8,597 个会话、9,593 条流全部关闭，非法关闭 0。 |
| SAF / WavPack | PASS | 系统选择器、独立进程读回和撤权，16 项检查 + 3 个阶段回执。下文区分 Android 文件授权与 JNI 范围检查。 |
| AudioTrace | PASS（工具） | 8 项单测；本轮测试 APK 真实导出 437 行、4 次模拟断开。分析结果为 **REVIEW**，与注入故障一致。无位置及驱动健康样本，保留未知。不同源 SHA 的报告拒绝合并。 |
| 万首界面 | 已采样，**未达标** | 三轮搜索、滚动、30 次页面往返、旋转与后台恢复均完成。热搜索 P95 中位数 427.9 ms，目标 ≤150 ms。 |
| 真机 / 实物 | NOT RUN | [A05 拔出、通知、换流、DAC 与回录清单](RC5_AUDIO_DEVICE.md)。另需实际存储提供器与同机性能对照；未重新签发正式包、未验证保数据升级。 |

### 压力与预读

- [压力探针](../../app/src/androidTest/java/dev/localaudio/player/DirectWorkerProbe.kt)在真实 `UsbDirectPlayer` 上替换 USB 输出端，不播放声音。每轮交替两份短 PCM 样本形成 1,024 个不同队列项，并非一千首真实录音或数小时等时播放。每轮另跑 48 组暂停、过期授权与定位，每组 64 个带种子的快速控制，外加两次模拟丢失、跨格式 PCM 和 DSD64/128/256/512。逐字节部分覆盖预热、连播与多格式序列，不把被中断的随机控制算成完整播放。
- [计数器](../../app/src/androidTest/java/dev/localaudio/player/DirectStressAudit.kt)不缓存整个播放历史。每阶段核对会话、流、排空与丢弃的互斥关系；结束静置 16 秒，样本文件描述符必须归零，总 FD、线程不得各超过预热值 8。预热→静置：FD 84→85，线程 27→20，样本 FD 最终 0；PSS 95.0→96.8 MiB（采样峰值 102.3 MiB）。 这是进程抽样，不是泄漏不存在的证明。
- 开发首轮长跑在第 821 项附近出现误报。日志显示主线程结束回调已在开下一首，而探针读到了两次赋值之间的空隙。改为在同一主线程回调内核对 worker 和 active，未放宽末曲、输出字节或释放断言。
- **未消除的风险**：开发加速用例一次 Native 64→128→64 开了两个会话，日志有 `DSD prefetch unavailable, normal drain`。内存端可在约 14 ms 接收约 186 ms 的短段；[claimNext](../../app/src/main/java/dev/localaudio/player/audio/UsbDirectPlayer.kt) 仅在播放时钟前进且余量超过 120 ms 时短等预读，未就绪会走常规排空。原单会话用例和新增限速对照本轮均通过，不能据此断言所有设备无缝。未改音频等待、超时或降级策略。复测保留失败的 CSV，核对 `PREFETCH_MISS`、`DRAIN` 与后续 `OPEN`，实机另看锁定和回录。

### 校正文件边界

[SAF 探针](../../app/src/androidTest/java/dev/localaudio/player/SafProbe.kt)通过 AOSP DocumentsUI 选择临时目录下的单文件，再授权同一目录。最终轮从空白模拟器安装，未授予广泛的音频读取权限（`READ_MEDIA_AUDIO=false`）。仅单文件时不能靠有损核心继续；持久目录权限在下一进程有效，含中文、空格及大写扩展名的正确配对逐样本还原 44,100 帧。移走、邻目录同名、换错校正文件、首块损坏均不能输出错误数据；次块损坏或截断只交付 4,096 个有效帧并报错。释放目录授权后再次启动，旧 URI 不可读。

- API 36 的 Audio 表不接受该测试的 WavPack MIME。另以应用自建临时 `MediaStore.Files` 待发布行测试同一 WV 有/无目录授权的差异，用后移除。**未**验证媒体库自动索引、真实 SD 卡、云盘或厂商文件管理器。
- 仅在文件描述符层验证稀疏文件 4 GiB + 17 字节偏移与未知长度拒绝。不是完整解码 4 GiB 音频，也不是未知长度 SAF 提供器通过。

## 万首基线（U2 / M1）

[基准入口](../../app/src/androidTest/java/dev/localaudio/player/LibraryBenchmark.kt)经真实 Room DAO 写入可复验的合成记录，再经应用仓库和分组逻辑读回：10,000 首、100 位歌手、500 张专辑 × 20 首、500 个 512×512 纯色 PNG（每专辑首曲关联）。库中只有合成引用，不读用户文件；测已建库的界面，不测导入、扫描、网络或复杂封面解码。

| 指标 | 第 1 轮 | 第 2 轮 | 第 3 轮 | 中位数 | 最大值 |
|---|---:|---:|---:|---:|---:|
| 系统冷启 TotalTime (ms) | 931.00 | 1175.00 | 1066.00 | 1066.00 | 1175.00 |
| 另次界面启动至首条曲目 (ms) | 6744.88 | 7010.46 | 6280.19 | 6744.88 | 7010.46 |
| 首次搜索 (ms) | 715.92 | 396.76 | 369.54 | 396.76 | 715.92 |
| 热搜索 P50 (ms) | 331.62 | 406.86 | 359.19 | 359.19 | 406.86 |
| 热搜索 P95 (ms) | 411.18 | 472.33 | 427.90 | 427.90 | 472.33 |
| 窗口帧时长 P95 (ms) | 167.43 | 165.86 | 152.60 | 165.86 | 167.43 |
| 窗口帧时长 P99 (ms) | 259.65 | 201.16 | 183.99 | 201.16 | 259.65 |
| 回前台至可见曲目 (ms) | 154.63 | 187.15 | 231.84 | 187.15 | 231.84 |
| 滚动采样峰值 PSS (MiB) | 189.14 | 188.99 | 185.33 | 188.99 | 189.14 |
| 往返 5 次后 PSS (MiB) | 192.16 | 193.21 | 194.87 | 193.21 | 194.87 |
| 往返 30 次后 PSS (MiB) | 194.04 | 189.31 | 192.82 | 192.82 | 194.04 |
| Java 已用堆采样峰值 (MiB) | 47.25 | 39.58 | 49.83 | 47.25 | 49.83 |
| Native 已用堆采样峰值 (MiB) | 48.05 | 49.98 | 49.73 | 49.73 | 49.98 |
| 从载入至恢复的阻塞 GC 增量 (ms) | 105.00 | 78.00 | 68.00 | 78.00 | 105.00 |

各轮帧计时样本 / 遗漏回调：1087 / 0、1059 / 0、1069 / 0。图形内存项峰值分别为 0 / 0 / 0 KiB；模拟器上读到 0 不能解释为无图形开销。

- 每轮 `am start -W -S` 必须回报 COLD，取 TotalTime。另一次 instrumentation 启动从调用 Activity 到首次观察到曲目；这两个数**不可相加**。恢复时先确认已退至桌面。
- 每轮一次首搜，另 24 个不同目标，用完整编号、中文、拼音、首字母与唯一编号组合。自输入框执行整串替换计时，到无障碍树可见匹配歌名为止；每轮 P95 取排序第 23 个热样本，再汇总三轮。包含调度、界面绘制和探针轮询，不是纯索引耗时，也不是逐键输入或手机成绩。
- 24 次滚动，每 3 次取一次 PSS；歌曲→专辑→歌曲 30 次，每 5 次取样。PSS 是采样峰值，不是瞬时最高值。帧时长来自搜索、滚动与页面切换期间窗口 FrameMetrics，遗漏回调数单列，不当作丢帧。另记 Java / Native / 图形、ART 累计 GC 与阻塞计时（非逐次暂停分布）。
- 下一步在相同数据上分开量 [BrowseSnapshot.build](../../app/src/main/java/dev/localaudio/player/ui/Collection.kt) 的过滤、排序和 UI 提交时间，再评估优化。不把 150 ms 差距全归因于检索。单独的直接缓冲峰值、万首库同时连续换曲、首声、真实 GC 暂停和硬件回录仍未测；不勾选整个 M1 / M4，也不声称 PSS 已降 15%。

## 如何复跑

在干净候选树里用 Python 3（本轮 3.13）、JDK 21 和已解压的 Gradle 9.6.0。脚本默认只执行本机检查，不触发 GitHub Actions、发布或上传。输出必须为**新目录**；日志可能包含本机路径，只分享复查过的摘要。

```bash
G=/path/to/gradle-9.6.0
python3 -B tools/run_reliability.py "$G" outputs/rc5-reliability/host-01
# 另需 SDK 36、NDK 28.2.13676358、CMake、完整 ARM64 解码依赖和已预热的 Gradle 缓存
python3 -B tools/run_reliability.py "$G" outputs/rc5-reliability/build-01 --level build
```

主机检查直接使用 Gradle 随附 Kotlin 编译器。Room 注解只作编译占位；TrackEnrichment 从当前源码截取，Android 图片解码入口若误触会失败。构建使用 [完整解码准备说明](../CODECS.md) 和离线 Gradle。运行 `deep` 还需桌面 FFmpeg 7.1、WavPack 5.9.0、adb 及**无个人资料、英语系统、专用且解锁的** AOSP 模拟器。首次应从全新 AVD 开始，禁止复用日常模拟器或手机。示例（端口须空闲，另开终端运行测试）：

```bash
avdmanager create avd -n CyReliabilityQA -k 'system-images;android-36;default;arm64-v8a' -d pixel_7
emulator -avd CyReliabilityQA -port 5584 -no-snapshot -no-audio -no-window \
  -gpu swiftshader -cores 4 -memory 3072 -camera-front none -camera-back none
# 等待 adb -s emulator-5584 shell getprop sys.boot_completed 返回 1
python3 -B tools/run_reliability.py "$G" outputs/rc5-reliability/deep-01 \
  --level deep --serial emulator-5584 --ffmpeg /path/to/ffmpeg --wavpack /path/to/wavpack \
  --stress 20 --rounds 3
```

`deep` 包含前两级，校验 AVD 名称、ABI、SDK 与已有 QA 库标记；安装独立 QA 和测试包、授予通知权限、操作系统选择器和模拟器屏幕。会保留专用库和生成的封面供同条件复测，不卸载、不清库。中断后检查模拟器，状态不明就换全新专用 AVD。仅在内存输出上使用任意 DSD 测试字节，**不可给实物播放**。

查看 `summary.json` 的 revision、completed、status、performance 和 hardware。失败先读对应 `.log`、`.stderr.log`，不要把部分输出作通过。`status=PASS` 仅说明回归及数据采集完成；`performance=OVER_TARGET` 是超过目标。原始时序见 `library.json` 和 `stress.log`。

## 读真机诊断

按[真机清单](RC5_AUDIO_DEVICE.md)开始、停止并导出单份原始 CSV，再退出进程。下例针对 #3 的应用包，**不是**上面的测试构建：

```bash
python3 -B tools/analyze_audio_trace.py trace.csv --expect-sha 9ec403fbfce8707d64f8bf856b3d6550f5865063
# 自动化可加 --json；使用其他包时换成其实际 40 位源码 SHA
```

[分析器](../../tools/analyze_audio_trace.py)按单调时间读 v1 CSV，核对列、序号、版本和覆盖计数。相同累计计数取观测最大值而不累加。保留系统错误码、断开前最近位置及采样年龄、后续首个活动时间；切曲和 Seek 不沿用旧采样。`REVIEW` 提示需核对事件，`INSUFFICIENT` 表示证据不全，`NO_ALERT_IN_SAMPLES` 只指已采样区间。无法推断恢复点、是否自动播放、是否转扬声器或物理音质，需现场记录。不要提交原始日志或个人文件。
