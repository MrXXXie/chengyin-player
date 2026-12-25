# 验证记录与边界（v0.7.0-chengyin）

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

## 5. UI 评审吸收（v0.6 → v0.7）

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
