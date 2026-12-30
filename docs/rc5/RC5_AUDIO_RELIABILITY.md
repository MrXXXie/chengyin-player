# RC5 音频可靠性 · A05 / V07–11 / C1–C4

分支 `fix/rc5-audio-reliability`，源码候选 `9ec403fbfce8707d64f8bf856b3d6550f5865063`。基线 `4f332f1` 合入 main 的交接计划 `632f976` 和[导航修复](RC5_NAVIGATION.md)。按本轮优先级先处理音频中断和误播，再继续 1.6。版本仍为 **1.5.0-rc.5 / 31，独立 QA**，不替换公开制品。

## 复现与修复

先在基线播放逻辑上接入内存输出器，记录失败，再以相同条件复测。初测为开发构建，不是公开 RC5 的真机记录。

| 输入和触发条件 | 修复前 FAIL | 候选 PASS |
|---|---|---|
| 同一首歌，已存 8524/10000 ms，重扫后曲库时长暂为 0 | 恢复规划保留进度，交给播放器后变成 0/0 | 恢复为 8524/10000，保持暂停。换成其他歌不继承时长或位置 |
| 10 秒 WAV，模拟计数 8500 ms；排空返回成功的同时驱动转为 LOST，主线程尚未处理通知 | 显示播放完成，进度清零 | 中断优先，保存第一首、两首队列和 8500 ms；不切到 96 kHz 下一首，无设备重试仍保留进度 |
| 写入直接抛 DEVICE_LOST，未收到广播 | 显示错误但保留旧设备 | 取消焦点、清除选择、要求手动重选，保留错误码。另测暂停丢失和关闭时才发现断开 |
| 暂停后 Seek 到 2 秒，重新协商后再 Seek 到 8 秒 | 没有已开流就释放了设备，共申请两次 | 只申请一次设备，旧流 flush/close，恢复后逐字节等于源文件第 352800 帧起的内容 |

实现入口：[播放线程](../../app/src/main/java/dev/localaudio/player/audio/UsbDirectPlayer.kt)、[设备与会话](../../app/src/main/java/dev/localaudio/player/audio/DirectSession.kt)、[恢复规划](../../app/src/main/java/dev/localaudio/player/data/playbackstate/PlaybackRestorePlanner.kt)。同路径、不同 VID/PID 的迟到拔出事件不再清掉新设备。暂停跳转也刷新 MediaSession 的进度锚点；未知 DSD 传输不再显示为 DoP 或驱动已验证。硬件音量保护、写入和排空超时、人工切歌合并窗口不变。

## 独立证据

| 层级 | 结果 | 范围 |
|---|---|---|
| ARM64 完整 QA 构建 | PASS | macOS、JDK 21、Gradle 9.6.0、SDK 36、NDK 28.2.13676358。包名 `dev.localaudio.player.qa.integration`，v2 签名与本机导航 QA 一致，清单 source_sha 与候选一致。Lint 0 错误、86 警告、3 提示，与基线同项 |
| JVM / Python | PASS | 12 组 JVM（含播放状态 204 项、预读 119 项、PatchedRegression 23 项），另有 C2 模拟对时和 K17 合成日志变异。导航与排序回归通过 |
| Android 16 ARM64，实际播放线程 + 内存输出 | PASS | 同一候选独立运行 3 轮，每轮 32 项。替换设备发现、授权结果、焦点授予和 USB 输出；使用实际队列、预读、文件解析、JNI 解码、Native 适配及 SDK DoP 封装。无真实 USB、系统音频输出或物理计时结论 |
| Android 应用冷启动 | PASS | 在隔离模拟器载入 30 首静音曲目队列，起始记忆 wasPlaying=true。连续两次杀进程启动，播放页均显示 0:10 / 0:12 和“播放”，读回 10524/12000 ms、队列顺序不变、wasPlaying=false，未启动 DirectService。恢复模拟器原播放记忆并校验 |
| 真机 / DAC / 物理输出 | NOT RUN | 见[分项清单](RC5_AUDIO_DEVICE.md)。未证明无爆音、物理位精确、实际锁定或重插行为；本轮未重建 x86_64 或正式签名包 |

### 软件通过的边界

- 同规格 WAV → FLAC → ALAC → WV，一次开流，逐字节核对；跨速 44.1 → 96 → 48 → 192 → 44.1 kHz，16/24/32 位含 24 位扩槽，逐流检查排空、关闭、重新协商和输出。错速拒播，已知/未知总帧数 FLAC 坏尾块拒绝正常结束。
- Native（SDK 编码前的 4 B 字）和 DoP（3 B 载波槽）各跑 DSD64/128/256/512，奇数尾 DSF 位序 1 → DFF → DSF 位序 8；核对跨曲余字、05/FA 标记和只在最终排空时补齐。另跑 DSD64 → 128 → 64。AUTO 时钟拒绝不转 DoP。
- 极端加速的内存输出初测曾在第二首后预读未就绪，触发常规排空；开发复测观察到一次重开。保留单独的加速用例，按实际开流边界逐字节检查，不把重开算作无缝。三轮候选加速用例各一次开流，不能推出所有存储条件下都无缝。
- 上/下首和点选间隔 30/60/100/200 ms，三轮会话数均为 2/2/4/4（含首尾）；末次选中项的输出一致。覆盖失效焦点令牌、连续 Seek、预读后删除、无权限、关闭失败。模拟器不代替真实通知栏/焦点/后台测试。
- WavPack 5.9.0 混合校正：原始参考 44100 帧，正常配对和非零偏移均逐样本一致。缺失、错配、首块坏不接受有损输出；第二块坏或截断只交付前 4096 个有效帧。配对测试直接传入文件描述符，**不覆盖**真实 SAF 同名匹配、跨目录和授权撤销。
- 仍缺带参考的真实 DST、多轨 SACD、APE、ALAC 编辑列表与更多 Android 文件提供器，不能据此勾选整个 C1–C4 或正式发布门禁。

## 复跑

使用干净候选树。按[完整解码构建](../CODECS.md)准备 ARM64 依赖。只用专用模拟器，先确认无个人资料、签名兼容；不要卸载或清数据。

```bash
git rev-parse HEAD  # 本次候选 9ec403f，文档提交不改变 app 和 tools
python3 tools/check_audio.py /path/to/gradle-9.6.0
./gradlew -Pqa=true -PqaAbi=arm64-v8a -PlosslessCodecs=true -PsourceSha="$(git rev-parse HEAD)" \
  :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
# SERIAL 必须为专用模拟器序列号；先确认 ro.kernel.qemu=1。
adb -s "$SERIAL" install -r app/build/outputs/apk/debug/app-debug.apk
adb -s "$SERIAL" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
python3 tools/probe_direct_android.py "$SERIAL" --ffmpeg /path/to/ffmpeg --wavpack /path/to/wavpack
```

[离线探针](../../tools/probe_direct_android.py)使用桌面 FFmpeg 7.1 编码合成 PCM；不传 WavPack CLI 时额外混合校正项为 NOT RUN。参考数据来自编码前输入。探针的任意 DSD 字节**只能送内存输出，不可用于实物**。真机另用[静音样本生成器](../../tools/make_audio_fixtures.py)。撤销本轮代码可在独立分支反向应用 `9ec403f`，保留导航修复；不涉及数据库迁移。
