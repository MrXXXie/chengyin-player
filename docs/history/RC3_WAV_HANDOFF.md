# 澄音 RC3 复核及独立验收指令

请 DeepSeek 从 fix/rc3-wav-release 的源码提交 0323cb2c812b10f545cdf60d84c36ef1e3084069 建立独立副本。父基线 0b1fed0 包含 RC3 验收交接，原候选 c39f809。沿用版本号 29 仅用于本地源码复查，严禁用同版本号覆盖原 QA 或复用原 APK 哈希。冻结新候选前另行递增版本并记录实际提交。证据存入独立目录，禁止修改旧证据、发布、推送、上传私人曲库或向测试 AI 提供签名密钥。

## 结论与证据范围

- [x] 已复核 RC3 报告与部分原始日志。格式 D01–D06 在原矩阵内通过，D06 Android 描述符计数仍缺插桩。新改动未执行构建或测试。
- [x] 原版 K17 v1.05 显式 RAW 的 DSD64–512 已实际开流。512 的 11289600 有效字节对应双声道约 2 秒，pending/pad 均为 0，CRC 846C3A10。标准 Native 拒绝，AUTO 使用 DoP。保持设备限定和显式选择。RAW 位不能独立证明 Native 支持。
- [ ] 结论 NO-GO。下列未勾选项一律待验，每项记录提交、APK SHA、设备、输入、期望、实测、证据路径和 PASS / FAIL / BLOCKED / NOT RUN。分开记录原版与新候选。

## WAV 专项（86d12c5）

- [ ] 运行 python3 tools/check_audio.py，确认实际包含新版 DirectPcmCheck。普通 RIFF 外层多报 1–8 字节且首段完整才兼容。多报 9、越过子文件、数据截断、未知 data 长度叠加多报、不完整帧、错误 GUID 和 ds64 冲突均须拒绝。复测 RF64/BW64、4 GiB、非零偏移。
- [ ] 从 Android 实际入库入口复测 INFO 在 data 前后、分散多个 LIST、INFO 子字段长度 0x7fffffff、尾余 1–7 字节、残缺 LIST、重复 data。逐字段核对标题、艺人、编码、采样率、有效位深、时长和有效 PCM CRC。重复 data 仅识别首段，不声明整文件多段播放。首段之前的结构损坏不得被容错掩盖。检查真实 I/O 失败不会被作为正常尾部吞掉。

## 原生重编与签名（0323cb2）

- [ ] 使用干净 Linux 或 WSL Linux 文件系统、Linux SDK 36、NDK 28.2.13676358、CMake 3.31.1 及仓库 Gradle Wrapper。固定 JDK、依赖和源码哈希。不得复制旧 APK 的 .so、.lossless、.cxx 或修改 CMake 绕过构建。设置 ANDROID_NDK_ROOT 指向该 NDK。在干净副本运行以下命令，保存完整日志。

~~~bash
set -eu
test -z "$(git status --porcelain)"
sha=$(git rev-parse HEAD)
bash tools/prepare_lossless.sh arm64-v8a
bash gradlew --no-build-cache --rerun-tasks :app:assembleDebug :app:lintDebug -Pqa=true -PqaAbi=arm64-v8a -PlosslessCodecs=true -PsourceSha="$sha"
~~~

- [ ] 对照编译与链接日志核实 liboboeengine、libflacdirect、libcylossless、libcywv。其余 libusbdac、liboboe、libc++_shared、libandroidx.graphics.path 按真实上游或预置来源登记版本、ABI、许可证及 SHA-256。逐库比较依赖、导出符号及 ELF LOAD 对齐。记录实际差异，不要求不同编译路径下字节必然一致。
- [ ] 单独验证负例。缺签名配置，或配备隔离测试签名后分别使用 QA 参数、漏传 losslessCodecs、漏传 sourceSha、全零 SHA，release 打包均应失败。确认 debug 与 lintRelease 仍能正常使用。Gradle 仅查参数，另行比对 DEX 的 SOURCE_SHA、清洁提交和产物。
- [ ] 仅维护者在受控环境核验已发布正式 APK 证书及旧密钥可用性。旧证书若为 debug，禁止继续作为正式签名。评估受控 v3 lineage，未验证兼容前暂停发布。旧密钥不可用则先提交迁移方案供用户决定。禁止卸载清数据绕过。
- [ ] 维护者使用独立正式副本和受控 keystore.properties，运行 bash gradlew --no-build-cache --rerun-tasks :app:assembleRelease :app:lintRelease -PlosslessCodecs=true -PsourceSha="$sha"。lineage 模式另行受控签名，不能分发 unsigned。核验 dev.localaudio.player、非 debuggable、版本递增、无 QA 探针、apksigner verify --verbose --print-certs 的预期证书与 v2/v3、zipalign -c -P 16 -v 4 及 ELF LOAD 16 KiB。API 34/36 从真实旧正式包保数据升级，核对歌单、校正、授权和播放状态。QA 升级不能替代正式升级。
- 参考 [Android 签名工具](https://developer.android.com/tools/apksigner) 和 [页大小检查](https://developer.android.com/guide/practices/page-sizes)。

## 物理链路（仅在当次授权后）

- [ ] 先确认设备身份、独占测试窗口、耳机离耳、音箱和功放静音。禁止改音量。用量程匹配、留有余量的独立线路录音设备，先确认采集端无削波。没有合适回录设备则标 BLOCKED。只用低电平合成夹具，禁止把功放输出接到麦克风口。
- [ ] 每组录制 5 秒基线，首尾已知标记估算时差和漂移，同时留存原始波形、AudioTrace 单调时钟、session、队列深度、短写、阻塞、欠载、断开和 C2 供电曲线。记录对齐误差。C2 仅辅助判断供电，不能测音频。25–45 ms 写间隔与零欠载均不能证明有无爆音。
- [ ] 同一链路比较完整连续信号和相位连续切分的 PCM，另测已校验 DSD 静音与非整块尾帧、Native 同规格切歌、跨速率、PCM 与 DSD 切换、暂停恢复、Seek、扫描并发。建议每场景 10 次并记录实际次数。定位瞬态、缺段、重复、静音长度和重锁时间，对照参考排除源信号、录音削波与计划静音。出现异常立即停止并保留前后证据。听测另行确认，不自动恢复播放。
- [ ] K17 RAW 四档逐一拍下播放前、稳定播放和切换后的屏显，关联 IF1 Alt3、线速率、计数及反馈。705.6 kHz 是传输帧率。屏显只佐证 DAC 识别，不能独立区分封装或证明物理逐位一致。补长于原 2 秒的稳定段并记录时长。
- [ ] 由用户配合在播放中物理拔插。K17 测 PCM、DoP、显式 RAW，LINK20 仅测已支持路径。拔出应暂停、保留队列与位置、释放 USB 和唤醒锁，无扬声器回退。重接后重新校验身份权限，不自行续播，用户显式恢复后检查进度、首帧、旧回调及重复会话。结束确认停播。
