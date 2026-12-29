# 澄音 × 正点原子 C2 Pro · 爆音与中断诊断

本次为 Beta.1 后续源码，旧 0a3f7a6 APK 不含此功能。尚未编译或实测。手机采集的是软件事件，电脑端合并上位机电气数据。应用没有接管测试仪，不主动改变播放模式、采样率、手机时钟或音量。

## 操作

1. 确认手机和电脑使用自动时间，记录电脑时区。上位机先开启带时间列的电压、电流记录，保存导出的原始文件。插表与不插表做同样的对照，确认 DAC 枚举、USB 速率与端点一致。不启用快充诱骗、自动触发或强制供电。
2. 手机进入「设置 → 诊断 · 信号链 → 专业音频诊断」，点「开始记录」。可在播放页操作行标记爆音、中断，或在诊断页写入 SYNC。标记的时间是点击时刻，有人的反应延迟。SYNC 不会控制 C2 Pro，也不会写入上位机文件。
3. 可在录制前后分别用已授权的 ADB 设备标识校时。在电脑的源码根目录运行下列命令，替换 DEVICE。Python 3.10+，无第三方依赖。只读取手机日期，不要求 root。校时文件无需填写设备地址。

```powershell
py -3 tools/c2_align.py clock DEVICE before.json
# 完成采集后
py -3 tools/c2_align.py clock DEVICE after.json
```

4. 停止记录，导出 phone.csv，复制至电脑。最近 18000 条驻留在内存，进程终止会丢失。旧记录未清除时不允许重新开始。请先确认导出成功。
5. 电脑端把 C2 Pro 的 CSV/TSV 整理成时间、电压、电流三个数值列（可以保留其他列）。原生表格或专有格式需先转 CSV。未取得实际 ATK-C 样例，以下为列映射示例，不能推断上位机固定格式。

### 绝对日期时间示例

C2 数据第一行表头，第一列为 ISO 时间，如 2026-12-28 21:00:00.123+08:00。第二列 V，第三列 A。无时区的日期按电脑本地时间解释。

```powershell
py -3 tools/c2_align.py merge phone.csv c2.csv aligned.csv --unit iso --clock before.json --clock after.json
```

### 相对毫秒示例

第 2、4、5 列分别为相对毫秒、mV、mA，前两行说明，GB18030 编码。--start 是上位机相对时间零点对应的电脑绝对时间。这里的示例时间必须替换。

```powershell
py -3 tools/c2_align.py merge phone.csv c2.csv aligned.csv --unit ms --start "2026-12-28T21:00:00.000+08:00" --encoding gb18030 --skip 2 --time-col 2 --voltage-col 4 --current-col 5 --mv --ma --clock before.json
```

- 支持 iso、unix_s、unix_ms、s、ms、us、hms。hms 指累计时分秒，若列为当天时刻，--start 指定该日零点，23 点到次日 0 点自动跨日并告警，其余倒序拒绝。列号从 1 起。默认 UTF-8、逗号、一行表头。其他分隔符选 --delimiter tab 或 semicolon。
- 不能用 ADB 时可用 --offset-ms 代替 --clock，符号为电脑时钟减手机时钟。未经校准不要假定为 0。仅有相对时间且没有起点，无法可靠对齐。所有输出文件必须用新名称，防止覆盖。
- clock 取 9 次往返中最快 3 次的时差中位数，同时报告最短往返和时差离散程度。两次校时可线性估计漂移，范围外使用最近端点。ADB 不对称延迟、PC 缓冲、测量仪时间戳语义和按钮反应时间均会带来误差，不能宣称硬件同步。
- 默认最近采样容差 ±10 ms、统计半窗 ±250 ms。慢速记录需按实际采样间隔调整 --tolerance-ms 和 --window-ms，并在报告注明。若全部失配则拒绝生成合并结果。局部缺测标 MISSING，不填零、不插值。实际对时偏差看 c2_delta_ms（C2 减事件）。窗口统计包含范围内所有样本，samples 和 edge_window 用于识别数据稀疏或边缘。p_calc_W 是 V×A。
- epoch_ms 为录制起始墙钟加含休眠的单调时间差。elapsed_us 为相对微秒。wall_shift_ms 为当前墙钟与该投影的差。手机或电脑发生校时跳变时应分段处理。seq 是预留次序，导出按单调时间排序。overwritten 是被覆盖条数。segment_ms 是本次开流段开始的系统运行时间标识，不是 Unix 时间。

## 读日志

- POP、INTERRUPTION、SYNC 是手动标记。先回看前 1–2 秒，再对照标记后约 1 秒。自动异常和手动标记分开统计。
- SAMPLE 约随播放状态发布，每 200 ms 左右一次，非连续示波采集。STARVED / REFILLED 表示解码队列暂时无数据及恢复。WRITE_BLOCKED 是单次写调用偏慢，WRITE_GAP 是连续两次接受数据的间隔较大，20 ms 只是记录阈值。缓冲背压、暂停、流切换也可能触发。
- XRUN、FEEDBACK_ERROR、UNLOCK、CLIP 分别指欠载或丢帧、反馈错误/超时、失锁、DSP 削波计数变化。多个变化同时出现时事件列只给首项，需同时查看所有计数增量。segment 变化后重新建立基线。系统播放只含状态事件，缺字段表示未观测。
- value 在 SEEK 为毫秒、OPEN 为线采样率、FIRST_WRITE 为字节、HANDOFF_WRITE / WRITE_GAP / WRITE_BLOCKED / STARVED / REFILLED 为微秒、FOCUS_LOSS / SYSTEM_ERROR 为系统代码。read_window_us 是本窗口读取耗时峰值，decoder_peak_us 是当前解码队列峰值，write_peak_us 与 accept_gap_peak_us 是段峰值。不要把峰值重复当作故障次数。
- DRAIN、SWITCH、OPEN、FIRST_WRITE、HANDOFF_WRITE 串联换流时间线。GAPLESS 只说明代码走到复用分支。FOCUS_LOSS、DETACH、USB_INTERRUPT 和 SYSTEM_BUFFERING 可筛查外部中断。
- 电压下降与故障同时发生只能形成线索。K17 独立供电，C2 Pro 观察 USB 接口侧，不能检测其内部供电、USB 等时包、数字位精确或模拟爆音。无回录或听测须保留未测。CSV 不含歌曲名、路径或音频，但时间仍属私人数据。

## QA 23 兼容字段

构建传入 -PsourceSha=<40 位 Git SHA>。缺省标注 unknown，不能据此认定为冻结包。trace-v1 原有列不变，末尾新增 source_sha、versionCode、schema_version、write_count、write_p50_us、write_p95_us。分位数统计同一 USB segment 内所有 write 调用，包含返回 0，按微秒向下取整，4096 表示 ≥4096，真实最大值仍见 write_peak_us。暂停前后重置接受间隔起点。切歌 CRC、IF/Alt、边界等待初值、剩余帧、是否超时查配套 UsbDirectPlayer 日志，禁止单靠 CSV 作物理判定。

合并命令另存 .csv.json 清单。模拟输入使用 SIMULATED 文件名或 --simulated。手动偏移始终标为未校时。录制、合并和分享前检查隐私，设备地址、绝对路径和私人截图不得对外分享。

## 可复跑的离线测试

* python tools/check_c2_align.py 覆盖跨日、偏移、低覆盖、公式前缀、双点与 companion。
* CY_IDLE_DIR 指向包含三首合成 idle DSF 的 fixtures 目录后运行 tools/check_audio.py。未设置时用等长 0x69 夹具。Native 模拟器只检查适配器和边界时钟，不涉及物理 DAC。
* 使用 qa=true、qaAbi=x86_64、losslessCodecs=true 构建 assembleDebug 和 assembleDebugAndroidTest，仅向独立模拟器安装这两个 APK。运行 python tools/probe_offline_android.py emulator-端口 fixtures目录 SIMULATED-android.csv --adb adb路径。测试使用合成文件，不播放，不连接 USB，不写曲库。仅 QA 包含 runner 配置。
