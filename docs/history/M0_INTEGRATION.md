# v1.5.0-alpha.2 集成增量记录

版本 18，独立本地分支 integration/m0-150。未推送、未发布。既有验收见 [独立报告](ACCEPTANCE_REPORT-150-alpha2.md)。本轮只记差异，旧结果不自动转为新候选通过。

## M0 验收清单

- [x] c73a729 合并 ced7a49 的 MrXXXie 署名与项目链接，以及 376bafc 的独立修复与报告。
- [x] 7be3540，Android 14 x86_64，1080×2400，440 dpi，20 首合成样本。带迷你条上滑后曲目区域 y=198–2001，可用高度 2334，1803/2334 = 77.25%，此前 71.6%。仅勾选 L03 此断言。
- [x] I-11 软件分支。两项 USB 记忆，第 2 项 27345 ms，模拟上次播放中，强停冷启后仍为原队列第 2 项且位置相同，暂停且未申请设备。已恢复原模拟器记忆。随机历史回退与前进另有 JVM 检查。
- [x] 060ed26，ARM64 / x86_64 QA debug 编译。14 项软件检查 PASS，涵盖专辑、分组、排序、标签、候选、M3U、歌单、维护、重关联、备份、播放记忆、音频、6→7 迁移、元数据服务。歌单过期预览、非法替换目标、去重用模拟存储验证。备份和 Room 分别写入，跨存储中断仍需快照恢复。
- [x] 3814bfb，同模拟器默认和 360dp 正常字号、约 411dp 夜间 130% 可访问歌曲行。横屏夜间 200% 曲目区从 154px 增至 320px，顶部操作区可独立滚动。仅验证 UI 层级与边界，未做读屏听测。
- [ ] Q01 / P01 新候选独立全新安装与 alpha.1 数据原地升级、Lint、签名复核。
- [ ] Q02 / P02–P08 沿用已测主链路，补长列表拖动、置顶和上下移、替换导入及导出往返、并发写入失败和恢复中断。
- [ ] Q03 / F01–F03、L01–L03 目录继续浏览和最近访问删除、授权撤销、第二卷、SAF 重叠尚待补证。
- [ ] Q04 / D01–D03、N02–N03 大字多选、五项底栏、读屏和快速切换。N01 原报告 PASS。
- [ ] Q05 / B01–B02 真实资料、USB 真机恢复、焦点、拔插、物理同步 BLOCKED。B03 原报告 PASS。沿用已认可熄屏结论。

本地证据存放在 %TEMP%/oppo_app/m0-evidence 下，含 scrolled.xml、usb.log、checks.log、run1/logs、layouts.log、layouts2.log 和对应界面截图。未将设备数据或截图纳入仓库。

### Android 存储与封面专项

- [x] 独立 dev.localaudio.player.qa.m0probe 在 Android 14 x86_64 调用 tools/M0Probe.kt 与 tools/CoverCheck.kt。日志 probe-result.log 三组 PASS。12 次并发缓存、截断拒绝、损坏与删除后重建、人工图保护通过。中日文 M3U 编解码、替换去重、过期导入与删除快照拒写、非法名称整批拒绝通过。真实 SharedPreferences 3→99→1 重关联并去重通过。
- [ ] 此项不覆盖系统文件选择器、真实媒体文件移动或联网封面。复跑只在临时副本把两份夹具加入源集，独立 applicationId 和 debug 清单声明 dev.localaudio.player.M0Probe。常规 APK 不含此入口。

## M0 升级和规模对照

- [x] 05db3e6 在独立包 dev.localaudio.player.qa.upgrade150m0 从 09a7194（17）原地升至 18。alpha.1 全新安装后由 run-as 在该包创建 10000 条虚构元数据、120 个有序 ID 的长单、2 项收藏和曲库/输出/播放底栏。升级前后验证数据库行数、全部 ID、收藏和偏好，进入曲库确认数量及三个底栏入口。未以真实音频或全量资料迁移作结论。
- [x] U06 基线采样，同一模拟器和同一合成库，七次 350ms 上滑。旧→新，冷启 am start -W TotalTime 2126→2069 ms（首个 Activity 帧，非完整歌曲可用时间），首屏出现的曲目标题 8→10。gfxinfo 186→184 帧，卡顿 50→40，P50 38→34、P95 61→61、P99 81→85 ms。滑动后 PSS 143109→139321 KiB。日志 seed.log、upgraded.log、perf-old.log、perf-new.log。单轮有波动，未证明真机性能。
- [x] F02 模拟器 20 首样本，点继续浏览回到 PlaylistA，页面路径与 3 首数量一致，Disc1/Album 固定及取消固定，原先固定后需回滚可见。05db3e6 增加置顶后滚回首行，待复验。

## M1 软件增量

- [x] [A01 技术对照](../USB_COMPARISON.md) 与 a734cbb USB 开流音量回读。
- [x] 152e58b Android 14 解码回归。1 秒 48 kHz 双声道静音 AAC，在独立 probe 的 debug/assets 下作为 m0-silence.m4a 读取，获得 48128 个 PCM16 帧，声明 24 位无损源则拒绝，未实际播放。probe-decoder.log。
- [x] 569d11a A02 解码、传输、增益分开，暂停与未持有焦点禁止继续显示活动验证。ARM64 QA 编译及 check_audio.py 退出码 0。A03–A06 的软件子项含 60030 次槽位转换、DSF/DFF 64/128/256、DoP 3/4 字节 CRC 9F905D52、2000 次定位竞争、六档 44.1–768 kHz 频谱帧门控与 50 ms 内部时间差。日志 audio-new.log。
- [ ] 硬件输出、DAC 增益实际生效、反馈和物理同步仍为 BLOCKED。

## M0 补测

- [x] P05/P06 长单 120 项，第 4 项置顶后拖到第 3 位，保存后核对全部 120 个 ID。点击撤销恢复原序，单曲菜单上移、下移复核通过。证据 drag.log、interactions.log。未覆盖从列表首行持续拖至末尾。
- [x] 53a7b42 后 Android 独立探针拒绝旧快照编辑、删除和折叠重名创建，接受当前快照。68c66db 后取消的封面任务无残留，补充发布前及 Room 提交前取消检查。probe 的预取消断言未模拟磁盘写入中途强停。
- [x] F02 新固定项跳到首行、取消固定、删除最近记录通过。首轮目录滚动恢复偏差 114 px，增加样式与行内偏移后在 100 首目录滚动、强停、冷启、继续浏览，首个标题 Track 00416 距列表起点均为 17px（479−462 与 611−594）。标题栏恢复展开。删除访问记录后不再保留目录 ID 和偏移。证据 anchor.log 与 big-subscroll.xml、big-resumed.xml。
- [x] S1 独立包跨 UID Media3 控制器连接可见导出服务返回 SecurityException，未发送任何播放命令。S2 端点策略验证 HTTPS 与资料/封面域名隔离，S3 长字段、双向字符、歌词上限通过。证据 guard.log。探针 debug 清单 queries 仅声明 dev.localaudio.player.qa.upgrade150m0，使用 checkController=true 开启。未模拟完整网络重定向及系统蓝牙控制。
