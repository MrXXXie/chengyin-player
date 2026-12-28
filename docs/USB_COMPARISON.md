# A01 · USB 技术对照与取舍

对照 [PlayDepth 固定提交](https://github.com/daoquan1002/playdepth-music/tree/6dbb618ebeeabeae475f63c9ea4421b146d249c0)，[GPL v3 许可文本](https://github.com/daoquan1002/playdepth-music/blob/6dbb618ebeeabeae475f63c9ea4421b146d249c0/LICENSE)。仅研究设计和测试口径，未复制其代码、资源或增加依赖。澄音取样自 0b1b669、项目随附 third_party/usbdac-0.2.6-source.tar.gz 的 crates/usbdac-core/src 和 Android DacVolume.kt。下述为静态源码证据，未运行对方应用。

| 问题 | PlayDepth 观察 | 澄音现状及决定 |
|---|---|---|
| UAC 与端点 | [描述符解析](https://github.com/daoquan1002/playdepth-music/blob/6dbb618ebeeabeae475f63c9ea4421b146d249c0/app/src/main/cpp/uac_descriptor.cpp) 处理版本、UAC3/BADD 与显式反馈端点选择 | 依赖已有 descriptors/uac3.rs、transport/adc3.rs 与 tests/endpoint_tests.rs。保留驱动协商，验证同一 alternate 的同步地址、歧义拒绝和隐式反馈，暂不承诺 UAC3 设备覆盖 |
| 反馈与锁定 | [时钟处理](https://github.com/daoquan1002/playdepth-music/blob/6dbb618ebeeabeae475f63c9ea4421b146d249c0/app/src/main/cpp/clock_sync.cpp) 五点中值剔除尖峰，按时间平滑，预热和锁定后使用不同限制 | iso_packet_scheduler.rs 有直接跟踪与 EWMA，transport/iso.rs 处理时基。保留单层调度。96k 复测同时采集包间隔、空报、拒绝数、年龄、锁定时间和丢帧，缺报告时不可伪造锁定 |
| 缓冲和切换 | [驱动](https://github.com/daoquan1002/playdepth-music/blob/6dbb618ebeeabeae475f63c9ea4421b146d249c0/app/src/main/cpp/usb_audio_driver.cpp) 切换时清空旧请求并重置启动状态，跟踪传输异常 | transport/output.rs 管理反馈覆盖，应用重开 segment，等待排空并对零进展超时。对照测试用 Seek、连续变采样率和拔插，检查队列、旧回调、CRC 和欠载 |
| DSD 与格式 | [音频出口](https://github.com/daoquan1002/playdepth-music/blob/6dbb618ebeeabeae475f63c9ea4421b146d249c0/app/src/main/java/com/quandot/musicplayer/core/audio/UsbDacAudioSink.kt) 有 Native、DoP、转换和系统路径，驱动处理 DSD 空闲填充和 DoP 标记 | 澄音仅启用 DSF/DFF 的 DoP 直出，PCM 不以重采样或系统回退绕过协商失败。分别验证 3/4 字节槽、05/FA 交替、截断与定位。Native、DST 和完整 SACD 尚未验收 |
| 音量 | 驱动侧控制硬件音量，具体能力取决于设备 | 本地 setDb 入队异步执行。原代码提交后立即开流，存在限幅尚未生效的窗口。硬件音量可用时先读回，低值不提高，高于既有 -8 dB 上限时只写一次并等待确认，读回无效或持续超限则拒绝开流。不新增 PCM 增益。无硬件音量设备仍需外部控音，读回不证明实际声压 |

- [x] A01 源码对照完成。无替换驱动依据。
- [x] A03 控制层模拟输入通过。低值、延迟三次后生效、非有限值、步进只到 -7.5 dB、取消均有断言。最多 25 次轮询，每次间隔 20 ms，设备读取本身另计。
- [ ] A03 真机音量读回、PCM 格式与时钟验证。A04 物理 DoP 和 A06 外部延迟未测。
