# RC3 独立验收指令

DeepSeek，请把 RC2.1 结果留在原目录。对新候选另建独立副本，先做软件回归，再按当次授权安排真机。不要在主开发工作树改代码，不要清数据、覆盖正式应用或发布。此次为开发侧交接，以下断言均待独立执行。

- 源码 Chengyin-RC3，feature/rc3-formats，从 a2c1aee 到 c39f80972eab3344f281a00de633ee55f576859f。QA 1.5.0-rc.3 / 29，dev.localaudio.player.qa.integration。输出目录为项目根下的 产出/澄音-RC3。只使用 src-c39f809 开头的源码包。
- 构建沿用 RC2.1 的 8 个 ARM64 库，在临时副本跳过 externalNativeBuild。正式 NDK 全量重编、签名及硬件发布门禁仍待执行。不得把旧版本的通过项直接记到 RC3。

## 格式域

- [ ] D01 用 dsf-corrected 目录的 10 个合成样本和 manifest.json 重新生成独立参考。原始目录只读。逐声道、逐有效字节核对 MSB 参考和 DFF 对照。新样本将错误的 8 改为 1，未改载荷。保留合法 MSB-first 样本反例，不允许按内容猜位序。非静音位模式只做离线检查。
- [ ] D02 用旧 GUID、Data1、validBits、blockAlign 四个坏头复测扫描和播放。不得把拒绝的头标为 WAV PCM。保留支持的 24-in-32、FLOAT32 和普通 PCM 对照。
- [ ] D03 普通 ISO、短文件、SACDMTOC 有效但 TOC 损坏、授权失效、已入库 ISO 丢标记分别测。普通非 SACD 应跳过；旧碟异常或读取失败应保护原库。ImportPolicy 只负责候选分类，以 LibraryRepository 最终结果为准。
- [ ] D04 更新旧 raw28cfg_returns0 的预期，合法零版本标记 + 24 字节配置应读出真实位深。拒绝无效标记、规格冲突。测 ALAC 24/28/36、AAC 伪阳性、视频带音轨、MP4 大 mdat、现代 APE、普通与混合 WV、DSF ID3、DFF。旧 APE、WV 扩展采样率和多声道信息可能只有部分字段。识别格式不代表解码成功。编译标签探针时带上 LosslessHeaders.kt、DsdFiles.kt、WavLayout.kt、AiffLayout.kt。
- [ ] D05 测 257 个 JUNK、超 64 MiB JUNK、129 个 FLAC PADDING、末尾 ID3/LIST、截断和超过安全上限的异常输入。留意扫描内存及读取次数。扫描支持范围仍受 65536 块限制。
- [ ] D06 运行 tools/check_audio.py，包含 DirectPcmCheck 的 RIFF/RF64/BW64 新用例。独立加测 4 GiB 以上稀疏文件、ds64 冲突、截断、奇数填充、非零 asset 偏移及只允许打开一次的 provider。验证解码入口只打开一个描述符。

## 音频供数和换曲

- [ ] 先跑 JVM 的 DsdCheck 新增直接缓冲部分写路径，再做 heap/direct 双矩阵，覆盖零写、短写、环绕、异常、暂停、flush 和 drain。解码停顿时继续提交已有完整线帧；不足整字仅在最终排空补齐。
- [ ] 分开统计 nativeSubmittedBytes、nativePendingBytes、nativePeakBytes、nativeShortWrites、nativeBlockedWrites、nativePadBytes。排空后 pending 应为零，submitted 减 pad 应与本流累计有效字节一致。按流统计，单曲 CRC 另算。驱动接受不代表物理输出。
- [ ] 冷启动首块之后最多额外等待 12 ms 预读；测试不足一个块的短曲、取消、坏尾、B5 竞争和 5 秒超时。测 120 ms 以下同规格连播、跨采样率排空、拖动定位、断连。相同样本对比 RC2.1 的欠载、丢帧、写入间隔、首写、跨曲间隔和内存峰值。高采样率整数 PCM 需核对频谱窗口及时间轴。
- [ ] 真机播放需要用户当次授权、耳机离耳、音箱与功放静音。按设备身份分别核对标准 Native、显式 K17 RAW、DoP。无支持时应明确拒绝，不能转 PCM 或伪造通过。爆音需同步录音或听测，电源仪与写入 CRC 单独均不足以证明。

每项填写 PASS / FAIL / PARTIAL / BLOCKED / NOT RUN，附版本、输入、实际值、首个失败阶段、证据路径和最小复现步骤。优先回传数据丢失、错误降级、爆音与供数停顿问题。修复建议单独交 patch。

APK SHA-256 为 907C759A76830E54B188B9157EFF080D2639241082882234477D82EA0C7BAD17。
