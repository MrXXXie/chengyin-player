> 历史 v1.3 验收模板，旧状态仅作参考。当前版本见 [进度](../../ROADMAP.md)。

# 澄音 · v1.3.0 发布检查清单

> 状态：**待执行**。本清单基于准备包骨架 `docs骨架/RELEASE_CHECKLIST.md`，按 v1.3.0 工作树实际改动填写；**未执行项保持 `[ ]` / `[待填]`，未执行不得签字**。
> 更新日期：2026-12-27。当前 v1.3.0 改动**未提交、未构建、未跑门禁/JVM、未安装模拟器/真机**。
> 关联：[ROADMAP.md](../../ROADMAP.md) · [METADATA_MATCHING.md](../METADATA_MATCHING.md) · [DESIGN-v1.3.0.md](DESIGN-v1.3.0.md) · [v1.3.0-TEST-PLAN.md](v1.3.0-TEST-PLAN.md) · [ADR-001](../adr/ADR-001-album-local-order.md)

---

## 0. 发布元数据

| 字段 | 值 | 证据/命令 |
|---|---|---|
| 版本名 / versionCode | `1.3.0` / `15`（已改） | `app/build.gradle.kts:38-39` |
| Git commit / tag | `[待填：尚未提交；HEAD 仍为 aaf8028]` | `git rev-parse HEAD`、`git describe --tags --exact-match` |
| 分支与工作树状态 | `[待填：应为干净]`；当前有未提交改动（20 M + 1 ??） | `git status --short` |
| 构建时间 / 构建机 JDK/SDK/NDK/Gradle | `[待填]`（基线环境：JDK 25、SDK 36、NDK 28.2.13676358、Gradle 9.6.0） | 构建日志 |
| 构建变体与 ABI | `[待填：release]`；预期 `arm64-v8a`、minSdk 34、targetSdk 36 | `aapt2 dump badging` |
| APK/AAB 路径与字节数 | `[待填]` | `[待填]` |
| APK SHA-256 | `[待填]` | `sha256sum` / `Get-FileHash` |
| 签名方案与证书指纹 | `[待填：A1 lineage 或 A2 新密钥断代；新 release 证书 SHA-256 待生成后记录]` | `apksigner verify --print-certs` |
| 签名模式与决定人/日期 | `[待填：A1 / A2；决定人；日期]` | 见 §9 |
| 新 release 证书 SHA-256 / alias / 有效期 / keystore 备份位置（**只记元数据，不记口令/私钥**） | `[待填]` | 见 §9 |
| 与上一发布版本的变更摘要 | v1.3.0 工作树改动：D1–D4/D4-R1、专辑分组、F3–F6、S1–S4、版本号 15/1.3.0、Room 6 / MatchDatabase 2、发布签名门禁；详见 `ROADMAP.md` | `git diff --stat`（提交后 `git log aaf8028..HEAD`） |

- **发布阻断条件**：本表任一字段缺失或与证据不一致 → 停止发布。

## 1. 代码冻结与审查

- [ ] 变更范围已列清，无未提交/未审查的调试代码（`[待填：diff 统计/审查人]`）
- [ ] 主工程与独立测试目录互不污染（独立测试只在自身目录的 `src-copy`/`gate-src` 操作；本轮 docs-release 只改文档）
- [ ] 新增/修改文件清单已复核（含 `AndroidManifest.xml`、`build.gradle.kts`、Room schema、`.gitignore`）
- [ ] 未包含密钥/keystore/个人数据/测试音频（`[待填：git ls-files 检查]`；`.gitignore` 已忽略 `keystore.properties`、`rotation-lineage.bin`、`*.keystore`、`*.jks`、`key.properties`、`*.p12`、`*.pfx`、`*.pem`、`*.apk`、`*.aab` 等）
- [ ] 文档已同步（README / `ROADMAP.md` / `docs/METADATA_MATCHING.md` / `docs/archive/DESIGN-v1.3.0.md` / `docs/archive/VERIFICATION.md` / ADR-001；**不覆盖** `docs/archive/DESIGN.md`）

## 2. 构建与静态检查

- [ ] `assembleDebug` 通过（命令/exit code/日志：`[待填]`）
- [ ] `assembleRelease` 通过（命令/exit code/日志：`[待填]`；需要维护者提供 `keystore.properties`，见 §9）
- [ ] `lintRelease` / `lintVitalRelease` 通过（0 error；warning 数量与处置：`[待填]`）
- [ ] Release 非 debuggable、包名/ABI/minSdk/targetSdk 核对：`[待填]`
- [ ] 构建环境与上版一致（或差异已说明）：`[待填]`
- [ ] **U5 负向测试**：在无 `keystore.properties` 的干净副本执行 `./gradlew :app:assembleDebug :app:lintRelease` 应成功；执行 `./gradlew :app:assembleRelease` 应在任务图就绪时失败并输出中文提示「缺少发布签名配置…」，且 `app/build/outputs/apk/release/` **不产出 APK，绝不回退 debug 签名**：`[待填：日志/exit code]`
- [ ] 从 tag `v1.3.0` 导出的干净目录构建（工作树干净、版本 15/1.3.0）：`[待填]`
- [ ] 构建环境说明：`keystore.properties` 缺失时 `assembleDebug`/`lintRelease` 正常，任何 `(assemble|bundle|package|sign|validateSigning).*Release` 任务失败；`signingMode=standard` 产出 `app-release.apk`（新 release 签名），`signingMode=lineage` 产出 `app-release-unsigned.apk` 并打印警告，由受控步骤 `apksigner --lineage` 双签。

## 3. 自动化测试门禁

- [ ] 既有 JVM 检查全部在目标快照上实际重跑：`TrackQueueCheck`、`CandidateCheck`、`SpectrumCheck`、`DsdCheck`、`MeterCheck`、`SortingCheck`、`AlbumCheck`（`[待填：逐项命令/exit code/日志]`；上一轮 G7 未覆盖）
- [ ] `../server/test_metadata.py` 通过（`[待填]`；`../server/metadata.py` 本轮新增 `clean_field`/`validate` 清洗与测试）
- [ ] 独立测试回归门禁 `bash harness/gate/run-gate.sh` 一键脚本 PASS（预期 `TOTAL=5|PASS=5|FAIL=0|OVERALL=PASS`、exit 0；`GATE-D1-T1d`/`D1-T1e`/`D2-T8a2`/`D3-T8f`/`D4-DAO`）：`[待填：日志 evidence/gate-latest.log]`
- [ ] 刷新 `src-copy` 后重跑 `lookup` / `enrich` / `legacy` / `corrupt` / `rules` / `cover`（封面探针）全部 PASS 或已登记豁免：`[待填]`
- [ ] SQLite 顺序证据更新（T10 未核验期望 `[304, 302, 303, 301, 305]`；`observeAll` 无 `ORDER BY`）：`[待填]`
- [ ] 新增回归用例已入库或附独立目录路径：`[待填]`（F3/F4/S1/S2/S3/专辑分组/迁移/排序 JVM 尚未加入）
- [ ] 已知失败用例清单为空，或每项有缺陷 ID + 处置：`[待填]`

## 4. 模拟器测试

- [ ] 模拟器型号/API/ABI 与安装包已记录：`[待填]`
- [ ] 首次启动/曲库扫描/导入（SAF + MediaStore）冒烟：`[待填]`
- [ ] 专辑页「在线曲序」：确认弹窗、查询成功/失败/取消、重开保持（对应 G4/G6）：`[待填]`
- [ ] 专辑分组回归：同 `album`、`albumArtist` 空、`artist` A/B/C 4 首 → 专辑网格 1 张卡片、详情 4 首（真机「4 卡→1 卡」）：`[待填]`
- [ ] D4-R1：已有缓存专辑冷/热启动首帧连点「播放全部」≥10 次，不得按兜底/标题序建队：`[待填]`
- [ ] 音乐资料管理页面全部入口冒烟（M-01..M-08）：**本轮未实现 UI** → 保持 `[ ]`，排期后执行
- [ ] UI 文案断言（中文错误提示、无英文模板/内部异常直出，对应 D3/T8f；`未核对 · 本地曲序`）：`[待填]`
- [ ] 截图/录屏/日志归档路径：`[待填]`
- [ ] 数据库迁移 5→6（`corrections.albumArtist`）与 `match-recovery.db` 1→2：`[待填]`

## 5. 真机测试

- [ ] 机型、系统版本、安装包 SHA-256、`dumpsys package` 确认版本：`[待填]`
- [ ] 升级安装（旧版 → 本版，数据保留、曲库不重复/不丢）：`[待填]`（依赖签名方案与 U1/U2）
- [ ] 扫描/重启/重新扫描后的顺序与资料一致性：`[待填]`
- [ ] 真实专辑联网匹配成功案例（发布标准；不得以 mock 代替）+ 失败/离线/取消场景保持原顺序：`[待填]`
- [ ] 人工校正保存后不被自动覆盖（含 `albumArtist` 校正）：`[待填]`
- [ ] 封面/歌手/专辑在曲库、详情、播放页、队列、歌词页等界面一致：`[待填]`
- [ ] 权限拒绝/撤销/恢复后的行为：`[待填]`
- [ ] 未执行真机项保留 `[ ]` 并说明原因（不可用「模拟器通过」替代）

### 5.1 签名升级用例（Android 14+ 模拟器/独立设备，不操作用户手机）

- [ ] **U1（A1）**：已装官方 v1.2.4（Debug 签名）+ 合成歌单/校正数据，`adb install -r` 新包成功；`dumpsys package` 显示 versionCode=15/versionName=1.3.0；歌单/人工校正/收藏保留：`[待填]`
- [ ] **U1b（A1 逆向防呆）**：旧 debug key 签 versionCode 16 的 v2-only 包覆盖安装应被拒绝：`[待填]`
- [ ] **U2（A2）**：旧版上 `adb install -r` 预期 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`；卸载后安装成功、数据为空：`[待填]`
- [ ] **U3 全新安装**：成功、可启动、重扫正常、非 debuggable：`[待填]`
- [ ] **U4 后续升级**：同签名/同 lineage 的 versionCode 16 测试包覆盖安装成功、数据保留：`[待填]`
- [ ] **U5 签名错误防线**：见 §2：`[待填]`
- [ ] **U6 媒体控制回归**：播放音乐检查通知栏/锁屏/蓝牙耳机媒体键/输出切换与 v1.2.4 一致（可与 S1 合并）：`[待填]`

## 6. 物理硬件验证

- [ ] 结论：**v1.3.0 未改动音频解码/USB DAC/DoP/seek/DSP 链路**（改动集中在 `data/` 匹配与数据库、`playback/PlaybackService.kt` 的 MediaSession 回调/命令、`ui/` 列表与资料对话框）。本版**未重跑** USB DAC 硬件验证。
- [ ] 引用上一版证据并注明「未重跑」：`docs/archive/VERIFICATION.md` §1–§3、§7（LINK20 UAC2，PCM/DoP CRC 与 `bp=Verified`；仅驱动回读层，未做 DAC 外部环回）。
- [ ] 若后续版本涉及音频链路：`[待填：设备型号/固件/连接方式、位深/采样率/DoP 或 PCM 路径实测与 CRC/日志]`
- [ ] 结论边界：既有硬件结论仅证明应用侧解码/写入数据与 usbdac 驱动回读层，**不宣称端到端 bit-perfect**；本版未做外部环回。

## 7. 数据、Schema 与迁移

- [ ] Room `exportSchema` 输出已提交：`AppDatabase` 与 `MatchDatabase` 已设 `exportSchema = true`（F6），**`app/schemas/` 尚未生成** → `[待填：构建后提交 schema JSON 路径]`
- [ ] `tracks` / `corrections` / `matches` 表结构变更与迁移脚本已核对：
  - `AppDatabase` **5→6**：`ALTER TABLE corrections ADD COLUMN albumArtist TEXT NOT NULL DEFAULT ''`
  - `MatchDatabase` **1→2**：`ALTER TABLE matches ADD COLUMN candidate_albumArtist TEXT`，并把存在待确认候选的旧行回填 `''`
  - `TrackDao.corrections()` 加 `ORDER BY trackId`、`snapshot()` 加 `ORDER BY id`、`MatchJournal.read()` 加 `ORDER BY id`
  - 状态：代码已改，待构建与迁移测试：`[待填]`
- [ ] 迁移测试通过（2→3→4→5→6，含 `MatchDatabase` 1→2；旧库升级）：`[待填]`
- [ ] 旧版 `enrichments.json` / `verified_albums` SharedPreferences 兼容与清理策略已验证：`[待填]`
  - 兼容：legacy 读取新增 `albumArtist` 默认 `""`、非 String 字段丢弃该条、字段/歌词清洗；`verified_albums` 指纹加入 `discNumber`/`trackNumber` 后旧键自然 miss（安全回落本地曲序）
  - **遗留**：旧 `verified_albums` 指纹键清理未实现
- [ ] 数据库无隐式业务排序（D4/T10 门禁）：`TrackDao.observeAll()` 现为 `SELECT * FROM tracks`（代码已改），`GATE-D4-DAO` 待运行：`[待填]`
- [ ] 孤儿数据清理策略（封面/corrections/journal）：**未实现**（S4 遗留）；保持 `[ ]`
- [ ] 收藏/歌单/最近播放/人工校正/已核验顺序在升级、重启、重扫后的保留：`[待填]`

## 8. 安全与隐私

- [ ] 导出组件清单已复核（`PlaybackService` 等调用方限制，对应 S1）：代码已改（`onConnect` 白名单本 App/SystemUI/蓝牙；系统侧移除媒体条目命令；`onCustomCommand` 仅本 App；`onAdd/onSetMediaItems` 限本 App 的本地 content URI 白名单；`onStartCommand` 仅 `super`；`OutputScreen` 改 `sendCustomCommand`）；动态验证（TC-S1-1..5）`[待填]`
- [ ] 网络重定向与主机白名单（iTunes/封面/LRCLIB/自建端点，对应 S2）：代码已改（手动逐跳 ≤3、https、443、拒 IP/userInfo/ref；元数据 `itunes.apple.com`/`lrclib.net`，封面 `mzstatic.com`，含子域）；**自建 `/v1/candidates` 端点未走 `fetchBytes` 白名单，待核对**；动态验证 `[待填]`
- [ ] 远端字段清洗与长度限制（对应 S3）：代码已改（字段 ≤180、歌词 ≤65536、去 ISO 控制符/双向控制符、拒 `/` `\` `://`；用于远端/supplement/save/legacy/人工保存/服务端）；动态验证 `[待填]`
- [ ] 总超时/退避/取消清理（对应 S5）：总预算 12s 已加；429/5xx 退避与取消后封面清理未实现 → `[ ]`（待排期/豁免）
- [ ] 外发数据字段核对（仅元数据；不上传文件/路径/曲库/设备信息）：代码审阅通过，实网抓包/日志 `[待填]`
- [ ] 安全项若未修复，须有负责人书面接受的「已接受风险」记录（姓名/日期/理由），否则阻断发布：`[待填]`（S1–S3 尚未动态验证；S4/S5 部分未修）

## 9. 签名与分发（非 Play 商店，GitHub 分发）

### 9.1 签名身份与密钥

- [ ] 旧版核对（维护者本机）：官方 v1.2.4 APK SHA-256 = `6c50aa386b1aaa330ec6bd3338fcf41544eadb5ce837bb8b9b14f1b448348c45`；`apksigner verify --verbose --print-certs` 证书 SHA-256 = `856cabff98744b5c72d138f079ca098c39d9fc0588989fef6a5fc752c5817a8e`（Android Debug，RSA 2048，v2）。证据：`[待填：输出摘录/日期]`
- [ ] 旧调试密钥核对（维护者本机，不记录口令）：`keytool -list -v -keystore %USERPROFILE%\.android\debug.keystore -alias androiddebugkey` 的 SHA-256 与上项一致 → **A1 可行**；不一致/取不到 → **A2**。证据：`[待填：匹配/不匹配 + 日期]`
- [ ] 签名模式决定：`[A1 lineage / A2 新密钥断代]`；决定人/日期：`[待填]`
- [ ] **推荐**：优先尝试 **A1（v3 lineage 覆盖升级）**——前提是旧 debug keystore 指纹 = `856cabff…7a8e` 且与官方 v1.2.4 APK 一致，并完成离线备份；否则走 **A2（新密钥断代）**，必须在 README/Release notes 写明**卸载重装、应用数据全部丢失**（`allowBackup=false`）。
- [ ] 新 release 密钥（PKCS12，RSA ≥4096 或 EC P-256，有效期 ≥25 年，alias=`chengyin-release`，强口令只存密码管理器）已生成并离线备份 ≥2 份（与口令分开），恢复演练签名验证通过：`[待填]`
- [ ] `keystore.properties` 仅存在于构建机的 Android 工程根目录（`android/`）；`git status --short` 干净；`git check-ignore -v keystore.properties` 命中（`.gitignore` 已含 `keystore.properties`、`rotation-lineage.bin`、`*.keystore`、`*.jks`、`key.properties`、`*.p12`、`*.pfx`、`*.pem`）；`git ls-files` 无任何密钥/配置文件：`[待填]`
- [ ] `app/build.gradle.kts` release 不再引用 `signingConfigs.getByName("debug")`（已改）；U5 负向测试通过：`[待填]`（见 §2）

#### A1 专项（若选 A1）

- [ ] `rotation-lineage.bin` 由 `apksigner rotate`（旧 debug key + 新 release key）生成并离线归档；`apksigner lineage --in rotation-lineage.bin --print-certs` 显示旧→新，旧证书 `rollback=false`（**不使用 `--set-rollback true`**）：`[待填]`
- [ ] 最终 APK 用 `apksigner sign --lineage rotation-lineage.bin` 对 Gradle 未签名包双签（旧 key 签 v2、新 key 签 v3/v3.1，`--rotation-min-sdk-version 33`，minSdk 34 全部走新密钥）：`[待填]`
- [ ] `apksigner verify --verbose --print-certs --min-sdk-version 34`：v2/v3/v3.1=true，当前签名者 = 新 release 证书；`apksigner lineage --in <APK> --print-certs` 显示旧→新：`[待填]`
- [ ] 后续版本（v1.3.1+）继续携带同一 `rotation-lineage.bin`；lineage 纳入备份清单：`[待填]`
- [ ] A1 前提未满足（旧 keystore 指纹不匹配/无法取得/U1 失败）→ 改 A2，不要硬上 A1。

#### A2 专项（若选 A2）

- [ ] 最终 APK 仅由新 release key 签名；当前签名者 = 新 release 证书，无 Android Debug 证书：`[待填]`
- [ ] README、GitHub Release notes（及应用内提示，如有）明确：**旧版用户必须先导出歌单 M3U，再卸载重装 v1.3.0；应用数据全部丢失**（曲库索引、人工校正、歌单/收藏、最近播放、已核验专辑顺序、匹配设置、外观、封面缓存、未完成匹配进度）；重装后重扫曲库：`[待填]`
- [ ] 升级测试记录（U2/U3）：旧版→v1.3.0 `adb install -r` 预期 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`；卸载后安装成功、数据为空：`[待填]`

### 9.2 `keystore.properties` 配置（仅本地创建；禁止提交）

```properties
# 本文件已在 .gitignore 忽略，禁止提交/上传/发聊天；口令只存密码管理器。
# signingMode: standard（Gradle 直接签名，A2/常规）| lineage（A1：Gradle 产出未签名包，再由 apksigner 加 lineage）
signingMode=lineage
# .properties 会把单个反斜杠当转义符，Windows 路径请用 / 或双反斜杠
storeFile=D:/keys/chengyin-release.p12
storePassword=
keyAlias=chengyin-release
keyPassword=
```

- 字段：`storeFile`（指向仓库外的 keystore，正斜杠路径）、`storePassword`、`keyAlias`、`keyPassword` 为必填；`signingMode` 可选，默认 `standard`，只接受 `standard|lineage`。
- **缺失/异常时的行为（U5 验收口径，代码已实现）**：

| 场景 | `assembleDebug` / `lintRelease` | `assembleRelease` / `bundleRelease` / `installRelease` / `build` | 是否可能产出 debug 签名的 release 包 |
|---|---|---|---|
| 无 `keystore.properties` | 正常 | **失败**，任务图就绪即中止并提示中文「缺少发布签名配置…」；不产出 APK | 否（已移除 `getByName("debug")`） |
| 存在但缺字段 | 失败（提示缺哪个字段，属配置错误） | 失败 | 否 |
| `storeFile` 不存在 | 失败（提示路径不存在） | 失败 | 否 |
| `signingMode=standard` | 正常 | 成功；`app-release.apk` 用新 release 证书（v2+v3） | 否 |
| `signingMode=lineage` | 正常 | 成功；产出 `app-release-unsigned.apk` 并打印警告，需外部 `apksigner --lineage` | 否（未签名） |

- **不要**把 `keystore.properties`、keystore、口令、`rotation-lineage.bin` 提交到仓库或发到聊天/Issue/日志。

### 9.3 产物与发布

- [ ] `aapt2 dump badging`：package `dev.localaudio.player`、versionCode `15`、versionName `1.3.0`、无 `application-debuggable`、minSdkVersion 34、targetSdkVersion 36、native-code `arm64-v8a`：`[待填]`
- [ ] `zipalign -c -P 16 -v 4 <APK>` 通过（16 KB 页对齐）：`[待填]`
- [ ] 最终 APK 文件名 `澄音-v1.3.0-release.apk`，SHA-256 `[待填]`；`SHA256SUMS.txt`（UTF-8 **无 BOM**，`sha256sum -c` 通过）：`[待填]`
- [ ] README、`docs/archive/VERIFICATION.md` 已更新版本号、签名方式/证书指纹与升级/重装指引；不再声称 release 使用 Debug 证书：`[待填]`（本轮文档已改版本信息与签名提醒，证书指纹待新密钥生成后填）
- [ ] GitHub Release notes（版本/变更/已知问题/升级注意事项/许可 GPL-3.0-only）：`[待填]`
- [ ] 附件仅含 APK 与 `SHA256SUMS.txt`，不含私钥/keystore/lineage/`keystore.properties`/本地数据：`[待填]`
- [ ] 发布后复核：从 Release 重新下载 APK → `sha256sum -c`、`apksigner verify --print-certs`；测试设备 `dumpsys package` 确认 versionCode=15 / versionName=1.3.0：`[待填]`

## 10. 文档与已知问题处置

- [ ] `ROADMAP.md` 已更新（六档证据 + 问题台账）：已建立（已实现档有代码位置；其余档位 `[待填]`）
- [ ] `docs/METADATA_MATCHING.md` 已按实现填写：已建立
- [ ] `docs/archive/DESIGN-v1.3.0.md` 已写明 v1.3.0 架构/数据/安全/管理页规格（**未覆盖 `docs/archive/DESIGN.md`**）：已建立
- [ ] `docs/archive/DESIGN.md` 保持 v1.0.0–v1.2.3 原内容（未改）：已核对
- [ ] README / `docs/archive/VERIFICATION.md` 版本信息已更新（v1.3.0 / 15；代码完成待交付测试、真机未验证）：已改；发布后按实测结果补充 `[待填]`
- [ ] 已知问题状态逐项核对：
  - [ ] D1 已修复且 `GATE-D1-T1d` / T1e 回归通过：`[待填]`
  - [ ] D2 已修复且 `GATE-D2-T8a2` 回归通过：`[待填]`
  - [ ] D3 已修复且 `GATE-D3-T8f` 中文文案断言通过：`[待填]`
  - [ ] D4 有书面口径（ADR-001）且对应实现与 T10/`GATE-D4-DAO` 回归通过：ADR 已落盘；回归 `[待填]`
  - [ ] F3–F6 已修复并回归通过，或登记为已知限制并产品确认：代码已改；回归 `[待填]`；F7 待排期
  - [ ] S1–S3 已修复并动态验证通过，或「已接受风险」签署：代码已改；动态验证/签署 `[待填]`
  - [ ] S4/S5：S4 部分修复、S5 部分处理，剩余项待排期或豁免：`[待填]`
  - [ ] G1–G8 已补测或明确豁免并写明影响：G1 待提交/构建/APK；G2–G7 `[待填]`；G8 管理页 UI 未实现，排期
- [ ] 每一项 `[!]` 豁免都已写入 §11 并附负责人/日期/理由

## 11. 豁免与偏差记录

| 编号 | 项目 | 为什么本版豁免 | 影响 | 批准人 / 日期 |
|---|---|---|---|---|
| `[待填]` | `[待填]` | `[待填]` | `[待填]` | `[待填]` |
| （待确认） | 音乐资料管理页面 UI（M-01..M-08） | 产品规格已定稿，本轮未实现 UI，列为后续 | v1.3.0 不含管理页；发布说明不得宣称已提供 | `[待填]` |
| （待确认） | S5 退避/取消清理、孤儿数据清理、旧指纹键清理 | 未实现 | 属遗留改进项 | `[待填]` |

## 12. 验收结论

- 上一轮基线结论（仅作历史引用）：**v1.3.0 未验收（NO-GO）**，主工程为 v1.2.4(14) / `aaf8028`；已复现 D1–D4，另有 F3–F7、S1–S5、G1–G7。
- 本轮 v1.3.0 结论：`[待填：GO / NO-GO]`。**当前状态：未提交、未构建、未跑门禁/JVM、未安装模拟器/真机，不具备 GO 条件。**
- 阻断项清单（应为空才可 GO）：`[待填：构建结果、门禁结果、签名决定、安全动态验证、真机测试……]`
- 签字：负责人 `[待填]`；日期 `[待填]`；关联提交 `[待填]`
- 附件：`[待填：证据索引]`
