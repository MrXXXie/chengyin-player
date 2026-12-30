# 澄音 1.6.0-preview.9 独立验收报告

- 验收日期：2026-12-30。
- 验收对象：冻结源码 `5efbabb55adb9c8329b8623ae32ca26f5f4df5a6`（`integration/160-preview9` 上文档提交 `3c5293e` 所指源码），版本 `1.6.0-preview.9` / versionCode 41。
- 已读：`DEVELOPMENT_PLAN.md`、`ROADMAP.md`、`CHENGYIN_PROGRESS.md`、`docs/UI160P9.md`，并参照 `docs/UI160P8.md`、`docs/RC5_AUDIO_RELIABILITY.md`、`docs/RC5_LIBRARY_SCALE.md`、`docs/RC5_LIBRARY_PERF.md`、`docs/RC5_RELIABILITY_LAB.md` 设计复核。
- 独立工作树：`Chengyin-UI160P9-QA`，分支 `acceptance/ui160p9-deepseek`，起点 `5efbabb`（clean，无业务源码修改）。主仓 `Chengyin-UI160P9`（`integration/160-preview9`）未改动；`Chengyin-UI160P8` 开发树未触碰。
- 约束执行：只用合成曲库/音频/封面与独立 `DOT_RC5` 模拟器（x86_64 API 34）；未操作手机、DAC 或其他 Agent/Codex 窗口；未向远端推送、合并或发布；未将历史版本测试结果计入本候选（本报告全部数据均在本候选 `5efbabb` 上重新测取；仅文档级对照引用历史说明）。
- 环境：WSL `ChengyinQA`（JDK 17/Gradle 9.6.0 离线）、独立工作目录 `<QA_WORK>`（模拟器/夹具/日志）；仅用本机软件与模拟器。

## 0 结论速览

- 冻结源码 `5efbabb`：双 ABI 构建与 APK 校验通过（包名 `dev.localaudio.player.qa.integration`、41、`1.6.0-preview.9`、`source_sha=5efbabb…`、v2 签名、16 KiB 对齐、9 个原生库含新增 `libcyreadings.so`）；Lint `0 errors / 96 warnings / 3 hints`；Host 检查 `31/31 PASS`。
- **未发现 preview.9 新增的候选行为缺陷；本次未产生候选源码修复提交，qa-tools 补丁仅含独立 QA 工具脚本。**
- 重点复核结果（本候选、模拟器软件层）：
  1. **新 JNI `libcyreadings`**：打包双 ABI 均含且 16 KiB 对齐；运行时原生路径启用（`LibrarySearchProbe` 在 `LibraryIcu.nativeAvailable` 断言后输出 ICU parity / 检索等价 PASS）；另用只去掉 cyreadings 的 QA 变体（CMake 省略 UI 专用库，同签名）验证 Java 回退：中文拼音检索 `tongmingqu`→2 首、`duodie`→5 首、`yequ`→4 首（含夜曲）与候选原生路径结果一致，无崩溃。
  2. **USB 断连与 Seek 软件回归（A05 软件路径）**：仓库 `tools/probe_direct_android.py` 在 x86_64 模拟器上 **32 项全 PASS + DIRECT PASS**（替换设备/授权/焦点/输出为软件模拟，覆盖 DEVICE_LOST、暂停/连续 Seek、旧回调、恢复位置、禁止自动回退、Native/DoP 字节校验）；`--stress 1` 轮通过（1024 首连播、3072 控制、2 次丢失、49 次焦点失效令牌、652 会话/661 流全部关闭、0 非法关闭、source SHA 匹配）。**WV+WVC 混合校正（需 wavpack CLI）与真机/DAC/物理输出 NOT RUN/BLOCKED**。
  3. **大库检索不漏项**：`LibrarySearchProbe` 报告 `PASS search-equivalence rows=512 queries=133`、`PASS scale-index 32768 32769 50000 65536 65537 ICU parity`、`PASS queue-lookup corrections, DSD exclusion, missing, duplicate and resume`（含 32769+ 共位桶、尾项、共享关键词、索引在冷扫描中发布、ICU 读音对照）。独立 UI 复测 9/9：快速改词只显示最终结果、无匹配提示、清空恢复全量、首尾项（星河 QA09998 / Delta QA09999）、首字母 `delta`→5000、专辑页 `找专辑 · 500` 与单专辑检索。**未发现漏项或错序。**
  4. **内存回收**：10k 库搜索后压后台再 trim（raw 20/40）：PSS 152,503 → 144,270 → 135,818 KB，回前台 143,818 KB；回收后 4 组检索（QA00018/QA00007/xh QA09998/QA00500）仍全部正确（索引在 `onTrimMemory` 后按代重建）。
  5. **拒播不跳页**：混合来源夹具（队列含非白名单 `content://p9/...` 条目）点搜索结果后：停留搜索页、旧 37 首队列/索引/曲目不变、Toast“队列包含不支持的文件来源，请重新导入或单独选择可播放的歌曲”可见（截图 + 区域像素差 7.38/7.89，约 1.5 s 后消失）；DSD 曲目点击提示“DSD 需通过 USB DAC 直连（Native/DoP）播放，请先在「输出」页启用 USB DAC 直连”，同样不跳页、队列不变。
  6. **歌词取消拖动（沉浸歌词 `AfterglowLyrics`）**：7/7 PASS——拖动预览 6 s（active 第二行）期间不提交；注入系统 `CANCEL` 后回退到拖动前 12 s（active 第四行）；正常抬手提交 6 s（active 第二行）。
  7. **Preview 8 交互保持**：队列查找（拼音/循环/无结果/键盘搜索/定位当前）、队列命令（展开不改队列、排在当前曲后、移至队尾、移出、撤销）、左滑展开/右滑收起、队列内查找不改变播放状态、歌单复制（含新名字、原文不变）、歌单拼音检索（加入歌单对话框）、多选+已选复核（顺序、移除、旋转保持、提交、撤销）、追加去重与“跳过重复”、字母栏拖动、横屏+字号 2.0、动态减少动画下导航、专辑详情“定位当前曲”均 PASS。
- 严格状态矩阵见 §12；首轮/夹具/脚本例外与保留记录见 §10。

## 1 交付物

- 本报告 `验收报告.md`。
- QA 包 `澄音-UI160-P9-独立验收-QA包.zip`：双 ABI APK、构建/Lint/Host/A05/M2 日志与摘要、证据截图/XML/结果 JSON、QA 工具脚本、`patch/qa-tools.patch`、`manifest/apk-verify.json`、`manifest/SHA256SUMS`。
- APK：`apk/chengyin-1.6.0-preview.9-qa-arm64.apk`、`apk/chengyin-1.6.0-preview.9-qa-x86_64.apk`。
- 补丁：`patch/qa-tools.patch`（仅新增 `qa/preview9/...` 工具脚本，不改业务源码）；`patch/README.md`。**无源码修复补丁**（未发现候选缺陷）。
- 待办：`待办.md`（P1 真机/硬件、P2 自动化与统计、P3 可选优化）。
- 证据/日志/工具/清单：`evidence/`、`logs/`、`tools/`、`manifest/`。
- 额外 QA 派生包（非候选，仅用于 Java 回退验证，不随交付包提供 APK）：`<QA_WORK>/fallback-x86_64.apk`（源码仅 CMake 省略 UI 专用 `cyreadings`、同签名、版本同为 41）。

## 2 构建与静态检查

### 2.1 构建命令（WSL 离线）

```
bash gradlew --offline --max-workers=5 -Pqa=true -PqaAbi=<abi> -PlosslessCodecs=true \
  -PsourceSha=5efbabb55adb9c8329b8623ae32ca26f5f4df5a6 :app:assembleDebug  # arm64-v8a, x86_64
bash gradlew --offline --max-workers=5 -Pqa=true -PqaAbi=x86_64 -PlosslessCodecs=true \
  -PsourceSha=5efbabb... :app:assembleDebugAndroidTest   # 探针包（用于 A05/LibrarySearchProbe）
bash gradlew --offline --max-workers=5 -Pqa=true -PqaAbi=arm64-v8a -PlosslessCodecs=true \
  -PsourceSha=5efbabb... :app:lintDebug
```
- 复用 P5 的 `.lossless` 与 rc5 x86_64 `jniLibs`（同 P7 构建方式）；新增 `cyreadings` 由 CMake 用 SDK ICU 构建。

### 2.2 构建产物与校验（`manifest/apk-verify.json`）

| 构建 | ABI | 大小(B) | SHA-256 | source_sha | 包名/版本 | v2 | 16KiB对齐 | 原生库 |
|---|---|---|---|---|---|---|---|---|
| 冻结 | arm64 | 86,806,792 | `cd38f29392bdd70e2109c9a77642896ab0d966acb482a17df5d0368bef465e9d` | `5efbabb…df5a6` | qa.integration / 41 / preview.9 | ✔ | ✔ | 9 |
| 冻结 | x86_64 | 87,541,869 | `84c51d84517c7a06558c814b90fea93eab14156b5e66b074fa139b9afb09b0e9` | 同上 | 同上 | ✔ | ✔ | 9 |

- 签名证书 SHA-256（调试证书）：`a714ef2d488b739b7e1906db28432f5d25d862f12e1c90feb2f0325a32e450f7`。minSdk 34 / targetSdk 36。
- 新增 `libcyreadings.so`：arm64 5,456 B `7dea77f74c65d23c23f45e8af10c323f63d262af0cb007afec625dcb39247e66`；x86_64 5,576 B `2bfcf63c17e465e4d751389d8eec0af5778dd0dcf4264a726a7209da7748f4cb`；两份 APK 均为 9 个原生库（原 8 个 + cyreadings），全部 STORED 且 16 KiB 对齐校验通过。
- 构建日志：`logs/build-arm64-v8a.log`、`logs/build-x86_64.log`。

### 2.3 Lint（arm64 变体）

- `0 errors, 96 warnings, 3 hints`（`logs/lint-arm64.txt`），与 P6/P7 持平，未新增阻断项。

## 3 Host 检查与契约测试（31/31 PASS）

- 运行方式：仓库 `tools/check_host.py`（离线编译 Kotlin 并用 JVM 执行；要求 JDK 21；本机无 JDK 21，使用 JDK 25 并在独立包装器中仅放宽脚本的“javac 21”版本断言，未改候选源码或断言逻辑）。结果 `logs/host-checks.json`、`logs/host-checks-stderr.txt`。
- 通过的 31 项：`compile`；JVM 功能：`DirectControl`（信号链/焦点/DSP/DoP 标签）、`TrackQueue`（4 模式/编辑边界/100 轮 shuffle）、`DirectPcm`（Seek 合并/零位置/2000 次 EOF-Seek 竞态）、`DirectHealth`（驱动快照/8h 模拟租约续期/丢失/清理/失败）、`Dsd`（DSF+DFF 64/128/256/512、DSF 位序、native 适配、seek、截断、DoP 3/4 字节槽 CRC=9F905D）、`Spectrum`、`Meter`、`AiffLayout`（20 例）、`DstBoundary`、`DecodeAhead`（119 例）、`PlaybackState`、`PatchedRegression`（23 项）、`LibraryTabs`、`LetterScale`（891 布局）、`Sorting`（含 10000 首 105 ms）、`Album`、`AlbumGrouping`、`Candidate`（CRC=6D5C640D）、`LocalMetadata`、`M3u`（268）、`Maintenance`、`Backup`（232 断言）；脚本契约：`trace-contract`（8）、`library-scale-contract`（4）、`migration-6-7`、`migration-current-sql`（3 数据集/5 回滚点）、`c2-simulated`、`k17-synthetic-mutations`（16 拒绝变异）、`metadata-sanitization`（3）、`metadata-editions`（1）。
- 说明：这是候选自带 host 套件的复跑，不是对其声明的直接采信；脚本/用例与候选 `tools/` 同提交，源码变更时快照校验通过（`source_changed_during_run=false`）。

## 4 模拟器与夹具

- AVD `DOT_RC5`：Android 14 / x86_64 / 1080×2160@480dpi / headless + `-no-audio` + SwiftShader 软件渲染（独立专用 AVD；未操作真机/DAC）。
- 合成夹具：P6 保留的 53 首基础夹具 + `seed_p7.py` 的 P7 多碟/同名/合辑/检索/原顺序夹具（70 首），本候选追加 `seed_p9.py`：
  - 7301 `P9 jbonly 坏`（`content://p9/track/7301`，非白名单 authority）、7302 `P9 jbonly 好`（`content://media/...`）用于混合来源拒播；
  - 歌单夹具：`收藏`(空)、`P7 顺序歌单`、`P9 复制歌单`(7001,3001,3002,3003)、`P9 流光歌单`(3001,3002)、`P9 空歌单`；合计 72 首/42 专辑；
  - 歌词：3001 `夜曲` 同步双语（每句同时间戳中文+英文，20 秒），3002 纯文本；封面（cover_a/big/c/7000×7000/broken/撤权代理）沿用。
- 大库夹具：`LibraryBenchmark.seed`（`qa` 变体）为 M2 生成 10000 / 30000 / 50000 首（每 20 首一专辑、512×512 PNG 合成封面、ID 1000000+i），通过 instrumentation 套件 `seed` 注入；每次 clear 数据后重新 seed。
- 版本与升级：`Chengyin-UI160-P8`（`ae3b8c8`）冻结源码按同一方式构建 x86_64 QA（versionCode 40），先安装并写入夹具数据，再 `adb install -r` 本候选（41）。

## 5 Preview 8 → Preview 9 同签名升级保留数据（PASS）

`evidence/results/upgrade-test.json`、截图 `evidence/p9-upgrade-after.png`：
- 安装 P8（40）启动并写入合成夹具（70 首 DB、5 张封面、歌单、外观、`upgrade-marker.bin`），记录文件哈希；
- `adb install -r` 本候选 P9（41，成功保留数据）：`localaudio.db`、`shared_prefs/playlists.xml`、`shared_prefs/appearance.xml`、`files/covers/upgrade-marker.bin`、`files/covers/cover_a.jpg` 5 项 SHA-256 前后完全一致；
- 升级后启动 P9 正常显示 歌曲 70 / 专辑 41 / 歌手 22（同一份夹具），首页“继续聆听”卡片可见，无崩溃。

## 6 A05 音频可靠性软件回归（USB 断连 / Seek）

调用仓库 `tools/probe_direct_android.py`（Windows Python + 桌面 ffmpeg 生成合成 PCM 夹具；`--adb <SDK>/adb.exe --ffmpeg <ffmpeg.exe>`；x86_64 API34 模拟器）：
- **基础 32 项 + DIRECT PASS**（`logs/direct-probe-32.txt`，32 行 PASS）：替换设备发现/权限/焦点/USB 输出为内存输出，使用真实播放线程、队列、文件解析、JNI 解码、Native 适配与 DoP 封装。覆盖播放中/暂停 DEVICE_LOST、自然结束排空、连续与预读 Seek、旧回调/焦点令牌、关闭失败、恢复位置不继承、Native/DoP DSD64-128-512（含 3/4 字节槽、奇数尾、位序 1/8、跨曲余字）、同规格 WAV→FLAC→ALAC→WV 逐字节、跨速 44.1→96→48→192→44.1、错速拒播等。日志末尾 `DIRECT PASS`，`INSTRUMENTATION_CODE: -1`。
- **压力 1 轮 + STRESS PASS**（`logs/direct-stress1.txt`）：`rounds=1`、`continuous_tracks=1024`、`controls=3072`、`losses=2`、`focus_stale=49`、`verified_tracks=1051`、`sessions_open=652`、`sessions_closed=652`、`streams_open=661`、`streams_closed=661`、`invalid_closes=0`、`bytes_written=12039900`、`source=5efbabb…`（与候选一致）；`STRESS PASS`。
- **NOT RUN/BLOCKED**：WV+WVC 混合校正（需 wavpack CLI，本机无；仅列出不运行）；真机实拔/锁屏/通知栏/后台焦点/物理回录；API36 ARM64 AVD（协作者文档的 `CyReliabilityQA` 设备条件不同，本报告改为 x86_64 API34 专用 AVD 并如实记录）；`--search-load/--joint-ui` 联合长跑未跑。
- 说明：直接探针的 `--rows/--search-load` 限制专用 `CyReliabilityQA` AVD，本次未运行，故“音频+检索负载联合”NOT RUN。

## 7 新 JNI `libcyreadings`（原生加载与 Java 回退）

- 源码核对：`library_readings.c` 在 `JNI_OnLoad` 用 Android ICU `Han-Latin; Latin-ASCII` 建 transliterator；`ConvertNative` 输入 ≥4096 UTF-16 返回 NULL；`LibraryIcu` 捕获 `UnsatisfiedLinkError` 置 `nativeAvailable=false`，`convert()` 改用平台 Java `Transliterator`，长度超限亦回退 Java（`convertNative` 返回 null）；`LibraryLookup.prepareReadings()` 预加载。**仅界面/检索使用，不参与音频链路**（CMake 注释、无音频目标依赖）。
- 打包：双 ABI APK 均包含 `libcyreadings.so`（见 §2.2），未压缩 STORED、16 KiB 对齐。
- 原生路径：`LibrarySearchProbe`（instrumentation `search` 套件）在 `compare()` 中先 `check(LibraryIcu.nativeAvailable)`，随后输出 `PASS search-equivalence rows=512 queries=133`、`PASS scale-index … ICU parity`——证明运行时原生库已加载、原生读音与 Java 全串转换（含 4096/512 限制、多语/混合/emoji/组合字符等 22 个样本）逐项一致。
- **Java 回退验证**：另建 QA 变体 `fallback-x86_64.apk`（仅 CMake 删除 cyreadings 目标，仍用同一调试签名与版本 41；不是交付候选），安装后运行同一搜索 UI：`tongmingqu`→“全部播放 · 2”、`duodie`→“全部播放 · 5”、`yequ`→“全部播放 · 4”（含 夜曲；因“夜曲集”专辑与“P6L 长夜曲”也命中 yequ，测试初写“1 首”属断言错误）、`p7rank` 原始 ASCII→3 项，日志无 `FATAL EXCEPTION`/`UnsatisfiedLinkError` 崩溃；恢复候选 APK 后同一 `yequ` 原生路径同样返回 4 条（`u-yequ-consistency.json` PASS），两路径结果一致。
- 结果：`u-jni-fallback-results.json` 9/10（唯一失败为上述断言期望错误，实际行为正确并已复测一致）。测试后已 `adb install -r` 恢复冻结候选 APK（41）。

## 8 大库检索、等价性与内存

### 8.1 正确性（不漏项）

- `LibrarySearchProbe`（instrumentation `search` 套件，10k 库已 seed）：`evidence/results/m2-10000-search-suite.txt`（`logs/m2-10000-search-suite.txt`）输出
  - `PASS search-equivalence rows=512 queries=133`（133 组中文/拼音/首字母/混合/文件名/重复歌名等查询，索引结果与逐条全量匹配结果及顺序一致）；
  - `PASS scale-index 32768 32769 50000 65536 65537 ICU parity`（>32k 每桶两位共享位时不误配/不漏尾项；32769/50000/65536/65537 边界与两首分占关键词均验证；ICU 与 Java 一致）；
  - `PASS queue-lookup corrections, DSD exclusion, missing, duplicate and resume`（系统队列惰性查找与全量映射一致：人工校正、DSD 排除、缺失、重复 ID、恢复规划）。
  - 备注：套件末段 `latestResult()` UI 断言因本 AVD 软键盘可见时“全部播放 · 1”行被输入区裁剪出无障碍树而超时（`INSTRUMENTATION_CODE: 0`）；收起 IME 后该文本正常出现（截图与独立 UI 测试覆盖），属该机键盘配置与探针可见性假设不一致，非产品缺陷。
- 独立 UI 检索测试 `u-search-ui-results.json` **9/9 PASS**：快速替换 `D→xinghe→no-such-track→xh QA00018` 仅显示最终 `星河 QA00018` 且 `全部播放 · 1`；清空恢复 10000；无匹配提示；尾部偶/奇项（`xh QA09998`、`QA09999`）；`delta`→5000；专辑页 `找专辑 · 500` 与单专辑检索（1 张专辑、`专辑：Series 0…`）。
- 覆盖范围限制：探针 compare 使用 512 首合成（含混合语言/emoji/组合字符/长 520 字符名/文件名/文件夹/拼音），大规模等价性以位图边界与 512×133 查询验证；未做 5 万首全量逐条 512×133 对照（NOT RUN）。

### 8.2 M2（M1–M4）10k/30k/50k 单轮测量（x86_64 API34，软件渲染，n=1）

条件：同一 AVD/分辨率 1080×2160@480/字体 1.0/动画缩放 1/外观 style 3 深色；`LibraryBenchmark`（候选 `androidTest` 探针）：启动至首行可见 + 25 次检索（首搜 1 次 + 热搜 24 次，更换目标，覆盖编号/中文/拼音/首字母/多词）+ 24 次滚动 + 30 次歌曲↔专辑往返 + 旋转 + 后台/恢复，采样 PSS/Java/native/GC 与帧指标。结果 `evidence/results/m2-{10000,30000,50000}-r1.json`。

| 指标 | 10,000 首 | 30,000 首 | 50,000 首 |
|---|---:|---:|---:|
| 系统冷启 `am start -W -S` TotalTime | 996 ms | 1028 ms | 1059 ms |
| 启动至首条曲目可见 | 1676.7 ms | 2956.0 ms | 4817.9 ms |
| 首次检索 | 1060.1 ms | 3517.0 ms | 5448.0 ms |
| 热搜 24 次中位 / 最慢 | 94.3 / 169.9 ms | 92.7 / 159.7 ms | 86.2 / 131.8 ms |
| 帧数 / 迟到指标 / P95 / P99 | 632 / 0 / 104.5 / 136.5 ms | 927 / 0 / 96.2 / 139.7 ms | 1154 / 0 / 94.4 / 129.6 ms |
| 后台恢复至首行可见 | 122.2 ms | 167.3 ms | 264.2 ms |
| PSS：载入 / 搜索后 / 滚动峰值(采样) | 139,598 / 141,238 / 165,638 KB | 158,280 / 161,144 / 179,048 KB | 163,661 / 178,298 / 189,414 KB |
| PSS：30 切页 / 后台 / 恢复 | 172,319 / 176,943 / 183,439 KB | 199,907 / 199,614 / 207,605 KB | 207,960 / 243,151 / 238,211 KB |
| Java 已用堆峰值（恢复时） | 43,548 KB | 67,721 KB | 101,494 KB |
| 阻塞 GC 累计增量 | 0 ms | 0 ms | 0 ms |
| GC 计数（末次采样） | 13 | 23 | 29 |
| source SHA | 5efbabb… | 5efbabb… | 5efbabb… |

- 口径：单轮（n=1）全新 seed、x86_64 API 34 软件渲染 AVD，非协作者文档的 API36 ARM64 条件，**不能与历史 1万/3万/5万读数或是否达标直接比较**；帧 P95/P99 受 SwiftShader 影响；搜索耗时含输入提交与读回；冷启与启动至首行起点不同。仅说明本候选在本机软件环境下的行为与无崩溃/无资源异常，不作真机或路线图达标结论。
- 检索正确性：每次检索探针等待的目标“星河/Delta QAxxxxx”均出现（25×3 次）；等价性结果见 §8.1。

### 8.3 内存回收与重建（`mem-reclaim-10k.json`，5/5 PASS）

10k 库搜索 `QA00018` 正常 → 关闭搜索回曲库 → Home 2 s（PSS 152,503 KB）→ `am send-trim-memory 20` 与 `40`（PSS 135,818 KB，Java 27,092→17,100 KB，native 27,572→21,140 KB）→ 回前台（PSS 143,818 KB）→ 重新搜索：`QA00018`、`QA00007`、`xh QA09998`、`QA00500` 全部命中（`onTrimMemory` 清空虚 `LibraryLookup` 与 `TrackSearch` 索引后按代重建）。**内存回收时机下检索重建无漏项。**

### 8.4 首轮探针环境例外（保留记录）

- `LibraryBenchmark` 默认外观为 style 4（`nova` 首页），冷启进入“早上好/新近入库”而非曲库页，探针 `No visible 10000 library`；按 P7 验收同样的 style 3 深色预设后通过。
- 该探针旋转后 `UiAutomation.setRotation(UNFREEZE)` 在本 AVD 未把 `user_rotation` 复归 0（停留在 ROTATION_90），导致 `No visible portrait`；用外部守护线程在旋转冻结后把 `user_rotation` 置 0 后通过（仅环境适配，未改候选/测试源码）。
- `LibrarySearchProbe latestResult()` 的 IME 可见性裁剪见 §8.1。

## 9 拒播不跳页与歌词取消拖动

- **混合来源拒播**：`u-reject-lyrics-results.json` + `u-toast-evidence.json`（4/4）+ 截图 `evidence/p9-reject-mixed-toast.png` / `p9-reject-mixed-after.png`。
  - 先以 `p5_` 搜索结果播放 `稻香` 形成 37 首队列并暂停（state: index 7, queue_len 37, title 稻香）；
  - 查 `jbonly`（2 条：一条 `content://p9/track/7301` 不在白名单 + 一条正常 media）点击 `P9 jbonly 好`：界面仍停留搜索页（EditText 仍为 `jbonly`、两结果仍在、无播放页/`系统输出`），`playback_state` 的 queue/index/title 完全不变；Toast“队列包含不支持的文件来源，请重新导入或单独选择可播放的歌曲”在点击后 0.08–0.3 s 截图区域差 7.38/7.89（基线 0），约 1.5 s 后回到 0（消失），`uiautomator` 未收录该 Toast 文本，故以截图/像素差为证。
  - DSD：查 `dsd` 点击 DSD 曲目：Toast 文本被无障碍树捕获“DSD 需通过 USB DAC 直连（Native/DoP）播放，请先在「输出」页启用 USB DAC 直连”；停留搜索页、队列/索引不变。
  - 说明：该守卫由 P9 `playFrom` 在 `setMediaItems` 前按 `acceptsLocalItem` 整批预检，失败时返回 false，上层不再切页/清浏览器；正常来源播放路径仍可用（U4/队列测试均以此建立队列）。
- **歌词取消拖动**（`u-lyrics-cancel-results.json` **7/7 PASS**；截图 `p9-immersive-lyrics.png`、`p9-immersive-cancel-hold.png`、`p9-immersive-cancel-after.png`、`p9-immersive-release.png`）：
  - 样式 4（`nova`，`immersive=true`）→ 首页“继续聆听”卡片 `沉浸歌词` 打开 `AfterglowLyrics`；预置暂停恢复状态并点击播放/暂停后验证时长 0:20、双语多行（主行中文、副行英文）。
  - 点“夜曲第四行”→ seek 12 s（active 夜曲第四行）；按住滑块从 0.6 拖到 0.30 → 预览 0:06 / active 夜曲第二行（未提交）；注入系统 `CANCEL` → 1.1 s 后回 0:12 / active 夜曲第四行（拖动状态被清除、未提交 seek）；重新拖动并 `UP` → 0:06 / active 夜曲第二行（正常提交）。
  - 实现核对：`AfterglowLyrics` 新增 `pointerInput` 在 `Initial` pass 观察指针事件（不消费），手指未释放而流被取消/消费时在 `finally` 清 `drag=null`；正常抬手交给 Slider 的 `onValueChangeFinished` 提交并清拖动。
  - 备注：非沉浸样式（style 3）的旧版 `LyricsScreen` 在同时间戳去重时保留较长行（英文），只显示主行；该文件在 P7→P9 未被修改，属既有行为，本次不计为 P9 缺陷，列为观察项。

## 10 Preview 8 交互保持（重点项）

- **队列**（`u-queue-results.json` 24/32，失败均为脚本/夹具期望见 §11；另 `u-queue-swipe-results.json` 8/9、`u-swipe-right-recheck.json` 2/2）：
  - 通过：5 首队列显示 `1/5` + “顺序播放” + 提示“左滑展开操作 · 拖动手柄排序”；展开任一行“队列操作”不改变播放状态与队列；点“排在当前曲后”改变顺序且出现“已调整队列顺序/撤销”，撤销恢复；点“移至队尾”并撤销恢复；队列内查找 `tongmingqu` 命中 2 项（“2 项 · 点箭头定位”），下一处 1/2→2/2→1/2（向前循环），上一处回到 2/2（向后循环），查找全程保持播放状态/队列/索引不变；`zzzz`→“未找到”；“结束查找”回队列头；`xuqu` 命中 1 项，键盘 Enter/Search 触发定位到 `1/1`；“定位当前”保持状态；“后退”关闭面板；左滑展开“排在当前曲后/移至队尾/加入歌单/移出队列”、状态不变；右滑收起命令（复测 PASS）。
  - 重复 ID：手工推送 6 条含重复 ID 的 `playback_state.json` 后启动，恢复规划归一化为 5 条唯一 ID（`dup_saved_queue_normalized_on_restore` PASS）——重复状态被安全去重、无崩溃；正常 UI/恢复路径无法构造重复队列，因此队列页“存在重复曲目，已停用排序和移除”的防御分支 **NOT RUN**（源码静态核对存在）。
  - 未测（NOT RUN）：空队列/单曲/万首队列查找、长按进入操作、拖拽手柄跨行/跨屏/自动滚动、当前曲移出确认对话框的取消/确认、编辑中外部替换与“队列已变化，无法撤销”、关闭动画/横屏/360/412dp/大字/TalkBack、多轮快速拖动录像与帧统计。
- **歌单与多选复核**（`u-playlist-results.json` 20/25 + `u-ui-recheck-results.json` 10/12 + `u-review-recheck.json` **13/13**）：
  - 通过：歌单页显示 收藏/P7 顺序歌单/P9 复制歌单/P9 流光歌单/P9 空歌单；`P7 顺序歌单` 顺序 尾声、序曲、同名曲、A 曲、p7rank 前缀（与存储 ID 顺序一致）；歌单拼音检索在“加入歌单”对话框验证 `fuzhi`→仅 P9 复制歌单、`liuguang`→仅 P9 流光歌单；复制歌单对话框标题/默认名“P9 复制歌单 副本”，改名 `P9 CopyA` 保存后新歌单 ID 与原文一致、原歌单不变、列表出现；`P9 空歌单` 添加歌曲：选 `p7rank`（1）→选 `p7rank 前缀`（2）→“已选 · 2”复核页“按勾选顺序 · 2 首”顺序一致→“取消勾选第 2 首”变 1 首→“继续选歌”保留 1；切“专辑”页搜 `duodie` 选“P7 多碟专辑”（5 首）累计 6；旋转横屏（2160×1080）后“已选 · 6 / 添加 (6)”保持；旋转回竖屏提交“添加 (6)”→`P9 空歌单` 写入 7041,7001,7002,7003,7004,7005；撤销按钮“撤销对「P9 空歌单」的修改”→恢复为空；向 `P9 复制歌单` 添加 `p7d_` 全选 5 首：只新增 4 首（7001 已存在被跳过），撤销恢复原 4 首；`u-playlist-results.json` 中 `playlist_pinyin_search_*`/`picker_two_selected`/`selection_review_order`/`submit_adds_6_to_empty_playlist` 失败为脚本问题（前者误在曲库检索框查歌单名，后者在选歌时点击了编辑框节点/期望集合笔误），已由复测脚本以独立录制方式验证通过。
  - 未测（NOT RUN）：歌单原始顺序/内置收藏/失效引用/空歌单/同名冲突、复制前外部修改（已通过代码里 `writeIfUnchanged`/`已变更` 提示存在，但未做并发注入）、重命名/删除、从单曲或队列存歌单、重复曲目标记、跨页勾选仅做了“歌曲→专辑”两页、旋转后再提交已做、重启复扫、撤销 10 条上限与 10 万 ID 引用预算（仅静态核对 `PlaylistEdits.record` 的 10 条/100,000 预算与至少保留 1 条逻辑，运行时未做 11+ 次链式撤销或大快照演练）。
- **其他交互**（`u-misc-results.json` 12/14 + `u-ui-recheck-results.json` + `u-landscape-results.json` 4/4）：
  - 字母栏（desc“首字母快速定位”）拖动后列表从 `Alpha 一首` 跳至 `夜曲` 区域且字母栏仍在；专辑页 `找专辑 · 42`（首轮误写 41，夹具含 P9 拒播专辑）；搜索 `duodie` 打开 P7 多碟专辑详情并点“定位当前曲”滚动到当前曲（序曲，仍在专辑页）；横屏 + 字体 2.0：截图 2160×1080（`p9-landscape-real.png`，`mRotation=1`）且内容可见，恢复竖屏/字体 1.0 正常；动态减少动画（运行时 `animator_duration_scale=0`，不重启）：曲库 72 → 专辑 42 → 搜索 `duodie` → 打开 P7 多碟专辑详情均正常（`reduce_motion_live_navigation_works` PASS）。
  - 未测（NOT RUN）：360/412dp、TalkBack、真机 60fps 动画观感/逐帧（`LocaReducedMotion` 即时切换的动画帧数未做逐帧统计，仅功能路径验证）、分屏/多窗口、备份与队列恢复回归、P6 信号/叠层模块全量回归。

## 11 首轮失败、夹具与脚本例外清单（均保留原始 JSON/记录）

| 模块 | 记录/现象 | 性质与处置 |
|---|---|---|
| Host | `check_host.py` 要求 JDK 21；本机仅 JDK 25（WSL 17） | 包装器仅放宽版本断言；31/31 PASS（不修改候选断言） |
| A05 | 无 wavpack CLI；文档要求 API36 ARM64 `CyReliabilityQA` | 在 x86_64 API34 专用 AVD 跑 32 项 + DIRECT PASS + stress 1；WV+WVC/API36/联合负载 NOT RUN |
| M2 | 默认 style 4 进入 nova 首页，探针报 `No visible 10000 library`；记录在 `logs/m2-10000-stage.log` 等 | 环境/夹具：按 style 3 深色预设后通过 |
| M2 | 旋转后 UNFREEZE 未复位 `user_rotation`，报 `No visible portrait` | 环境：外部守护在冻结后置 `user_rotation=0` 后通过；未改候选/测试代码 |
| M2/Search | `latestResult()` 在 IME 可见时看不到“全部播放 · 1” | 无障碍可见性/键盘差异：收起 IME 即见；独立 UI 9/9 覆盖 |
| 检索 UI | `u-search-ui-results.json` 首轮 0/0 前先有 probing 失败（输入中文/查询空格） | 夹具：Android `input text` 不支持中文，改用拼音/转义空格；最终 9/9 |
| 拒播 | `reject_mixed_hint_toast` 在 `u-reject-lyrics-results.json` 中 uiautomator 未收录 Toast（9/10） | 补证：`u-toast-evidence.json` 4/4（截图区域差 7.38/7.89，1.5 s 后 0）；行为与旧队列不变均通过 |
| 队列 | `u-queue-results.json` 24/32：`library_ready`/`dup_queue_restored_library` 断言写 70（夹具实为 72）；`player_open` 误按播放页判断（style 3 播放停留曲库）；`dup_queue_*` 假定重复状态可保留 | 脚本/夹具：其余 24 项通过；重复状态实测被安全归一化为 5（`dup_saved_queue_normalized_on_restore` PASS）；UI 重复分支 NOT RUN |
| 队列滑动 | 首轮右滑仍见命令（左滑展开后旧坐标落在命令按钮上） | 夹具：重取行坐标后 `u-swipe-right-recheck.json` 2/2 PASS |
| 歌单 | `u-playlist-results.json` 20/25：`playlist_pinyin_search_*` 误在曲库检索框查歌单名；`picker_two_selected`/`selection_review_order` 选行误点 EditText；`submit_adds_6` 期望集合写错 | 脚本：`u-ui-recheck-results.json`（含歌单拼音检索）与 `u-review-recheck.json` 13/13 全部复测通过 |
| 其他 | `u-misc-results.json` 12/14：`albums_tab` 写 41（实 42）；`script_exception` 为减少动画段返回层级过多退出到桌面 | 脚本：`albums_tab_42` 与 `reduce_motion_live_navigation_works` 复测 PASS；横屏大字另以 `u-landscape-results.json` 4/4 验证（首轮截图未旋转，`p9-landscape-real.png` 为 2160×1080） |
| 歌词 | 首次沉浸歌词测试时长 0:00/滑块禁用：`pm clear` 清掉 `READ_MEDIA_AUDIO` 运行时权限（环境夹具）；首轮把主行/副行判断写反；`input text` 中文限制 | 授权后 `u-lyrics-cancel-results.json` 7/7 PASS（含 CANCEL 回退与释放提交）；旧版非沉浸显示英文主行为既有行为，不计 P9 缺陷 |
| JNI 回退 | `fallback_pinyin_yequ` 断言“1 首”实得 4 首 | 夹具预期：原生路径同查询亦为 4（`u-yequ-consistency.json` PASS），两路径一致 |

（上述原始 JSON 均在 `evidence/results/`；每个失败项的详情字段保留其 expected/actual 以便审计。部分更早尝试的日志被同名复测覆盖，本表已注明。）

## 12 缺陷与待办汇总

| 编号 | 严重度 | 现象 | 状态 |
|---|---|---|---|
| — | — | preview.9 新增候选行为缺陷 | 未发现；无源码修复补丁 |
| O1 | 信息（既有） | 非沉浸样式（style 3）旧版 LyricsScreen 同时间戳双语去重保留较长行（英文），只显示主行；页面文件 P7→P9 未改 | 观察项，不计 P9 缺陷；建议后续统一双行显示策略 |
| O2 | 信息（环境） | 默认 Look style 4 启动为 nova 首页；仓库 `LibrarySearchProbe.latestResult/LibraryBenchmark` 假设冷启即曲库页且依赖软键盘不遮挡，在本机 AVD 上需 style 3 预设/收起 IME 才通过；旋转 UNFREEZE 不复位 `user_rotation` | 环境/夹具差异；建议后续探针改用显式切页并隐藏 IME 后断言 |

- 待办（`待办.md`）：真机/ARM64 运行、真实 USB 拔插与 DAC 物理输出、真实 SAF/撤权、TalkBack、60fps 逐帧与动画观感、3 万/5 万首 3 轮重复与 GC 日志、WV+WVC 混合校正、队列/歌单未测清单补齐、探针环境适配。

## 13 执行矩阵与严格状态

| 项 | 结果 |
|---|---|
| 双 ABI 构建 / APK 校验（含 libcyreadings、v2、16KiB、source_sha） | PASS |
| Lint（arm64） | PASS（0 errors / 96 warnings / 3 hints） |
| Host 检查（JVM + 脚本契约，JDK 25 包装） | PASS（31/31） |
| P8 → P9 同签名升级保留数据（哈希 + UI 70 首） | PASS |
| 新 JNI 原生加载与 ICU parity（LibrarySearchProbe） | PASS（compare + scale-index/queue-lookup） |
| Java 回退（去 cyreadings QA 变体，同签名） | PASS（拼音 tongmingqu/duodie 与原生一致；yequ 4=4）；变体非交付候选 |
| A05 软件：32 项 USB 断连/Seek/Native/DoP + DIRECT PASS | PASS |
| A05 软件：stress 1 轮计数器与资源回收 | PASS（1 轮；5 轮/20 轮与联合负载 NOT RUN） |
| A05 WV+WVC 混合校正 | NOT RUN（无 wavpack CLI） |
| 大库检索等价（512×133、32768/32769/50000/65536/65537、队列查找） | PASS |
| M2 10k/30k/50k（单轮，x86_64 API34 软件渲染） | 完成（n=1；不作达标/对照结论） |
| 内存回收后搜索重建 | PASS（5/5） |
| 检索 UI（快速改词/清空/无结果/首尾/首字母/专辑） | PASS（9/9） |
| 拒播不跳页（混合来源 + DSD） | PASS（旧队列/页面不变；Toast 截图 + 像素差） |
| 歌词沉浸拖动取消（CANCEL 回退 + 释放提交） | PASS（7/7） |
| Preview 8 交互保持（队列/歌单/多选/字母栏/横屏大字/动态减少动画/定位当前曲） | PASS（重点项）；未覆盖项 NOT RUN（见 §10） |
| 真机 / ARM64 运行 | BLOCKED（仅 x86_64 模拟器运行；ARM64 APK 仅构建校验） |
| USB DAC / Native DSD / DoP / 物理输出 | BLOCKED（无硬件；本次全部为软件模拟输出） |
| 真实 SAF 慢提供者 / 权限撤销 | BLOCKED / NOT RUN |
| TalkBack / 无障碍朗读 | BLOCKED / NOT RUN |
| 60 fps 真机帧时序 / 动画逐帧 / 3 轮重复与 GC 日志 | BLOCKED / NOT RUN |
| P8 未覆盖清单（空队列/单曲/万首队列查找、长按、拖拽跨屏、当前曲移除确认、外部替换、歌单重命名/删除/失效引用/外部修改、撤销 10 条与 10 万 ID 预算、360/412dp、分屏、备份/队列回归） | NOT RUN |
| P6 既有模块（信号/叠层/歌词旧视图）在 P9 上的全量回归 | NOT RUN（P9 diff 不含这些模块；本次只做重点项） |
| P9 下 DSD 检索拒绝 Toast 复验（之前仅 P6 截图） | 已在本候选复验 PASS（见 §9） |

**FAIL（候选行为）**：无新增候选 FAIL。**BLOCKED**：真机/ARM64、USB DAC/Native DSD/DoP/物理输出、真实 SAF/撤权、TalkBack、真机 60fps/动画观感、3 轮重复与 GC 采集。**NOT RUN**：见上表未覆盖清单与 WV+WVC、联合负载、旧模块全量回归。

## 14 证据索引

- 构建/静态：`logs/build-arm64-v8a.log`、`logs/build-x86_64.log`、`logs/lint-arm64.txt`、`logs/host-checks.json`、`logs/host-checks-stderr.txt`、`manifest/apk-verify.json`。
- A05：`logs/direct-probe-32.txt`、`logs/direct-stress1.txt`。
- 大库/检索：`logs/m2-10000-search-suite.txt`、`logs/m2/m2-{10000,30000,50000}-library-r1.txt`、`logs/m2/m2-*-seed.log`。
- 结果 JSON：`evidence/results/`（`upgrade-test`、`m2-10000-r1`、`m2-30000-r1`、`m2-50000-r1`、`mem-reclaim-10k`、`u-search-ui-results`、`u-reject-lyrics-results`、`u-toast-evidence`、`u-queue-results`、`u-queue-swipe-results`、`u-swipe-right-recheck`、`u-playlist-results`、`u-misc-results`、`u-ui-recheck-results`、`u-review-recheck`、`u-lyrics-cancel-results`、`u-jni-fallback-results`、`u-yequ-consistency`、`u-landscape-results`）。
- 可读摘要：`logs/emulator/*-summary.txt`（由结果 JSON 生成；原 PowerShell 重定向日志编码损坏，不放入包内）。
- 截图/XML：`evidence/`（`p9-*.png`、`ui-p9-*.xml`）。
- 工具：`tools/emulator/`（`p9emu.py`、`p9lib.py`、`p9ui.py`、`rel_suite.py`、`m2_stage.py`、`m2_seed.py`、`m2_library_round.py`、`seed_p9.py`、`p9_*` 测试/复测/探针、`verify_apk_p9.py`、`run_host_checks_p9.py` 等）、`tools/`。
- 补丁与清单：`patch/qa-tools.patch`、`patch/README.md`、`manifest/SHA256SUMS`。

## 15 遗留风险与建议

1. 本报告全部运行证据来自 x86_64 API34 软件渲染 AVD；ARM64 APK 仅构建校验。发布前须在真机（含目标机型）补跑冷启/检索/滚动、USB 实拔/回录、Native/DAC 物理路径与 60fps 动画观感。
2. 大库性能为单轮（每规模 1 次），且与协作者文档的 API36 ARM64 条件不可比；如需达标判定应在指定 AVD/真机各跑 3–5 轮并记录 GC/帧分布（`--rounds`、`--joint-ui`）。
3. A05 的 WV+WVC 混合校正、SAF 真实授权/撤权、锁定/通知栏/后台焦点与物理听感未覆盖；软件模拟通过不等于硬件/DAC 结论。
4. 队列/歌单的未测清单（§13）建议在后续版本或专项自动化中补齐，特别是“当前曲移出确认取消/确认”、拖拽跨屏与撤销预算（10 条/100k ID）运行时演练。
5. 探针环境适配建议（O2）：`LibrarySearchProbe.latestResult`/`LibraryBenchmark` 显式切换/断言曲库页并在断言前收起 IME；旋转恢复不要依赖 `ROTATION_UNFREEZE` 自动复位 `user_rotation`；默认 style 4 的 nova 首页应在探针启动前显式处理。
6. 非沉浸歌词双语主行选择（O1）为既有行为，建议产品层面统一：双语同时间戳时保持中文为主行、副行显示翻译，避免只显示英文。
