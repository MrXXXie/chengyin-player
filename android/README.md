# 澄音 Android

[下载 v1.2.4 APK](https://github.com/MrXXXie/chengyin-player/releases/download/v1.2.4/chengyin-v1.2.4-release.apk) · [校验文件](https://github.com/MrXXXie/chengyin-player/releases/download/v1.2.4/SHA256SUMS.txt) · [开发计划](ROADMAP.md) · [整合验收](docs/INTEGRATION_150.md)

当前源码为 v1.5.0-alpha.1（versionCode 17），面向 Android 14 及以上的 ARM64 设备。QA 包与正式应用分开安装，首次启动需重新授权和扫描。

## 使用与数据

- 扫描全库需要「音乐和音频」权限，也可只授权单个文件或目录。歌单、M3U、播放记忆和备份恢复在「设置 → 曲库与备份工具」中管理。
- 系统混音使用 Media3，支持系统媒体控制。连接外置 DAC 后，可在「输出」选择 USB DAC 直连并授予 USB 权限。两条路径分别管理队列。
- USB 直连支持 WAV、FLAC 及 DSF/DFF 原始 DSD 的 DoP 封装。格式协商失败时拒绝静默降级。PEQ 只处理直连 PCM，DoP 旁路。驱动回读只能验证部分链路，见[设备实测记录](docs/archive/VERIFICATION.md)。
- 本地播放可离线使用。主动查询或启用自动匹配后，应用向 iTunes 或 LRCLIB 等服务发送文字元数据，不上传音频。校正内容保存在应用内，原始文件保持不变。另有[可选元数据服务](../server/README.md)。

## 构建与检查

在 Android Studio 打开本目录。使用 JDK 17 或更高版本、SDK 36、NDK `28.2.13676358`、CMake `3.31.1` 和仓内 Gradle 9.6.0 Wrapper。通过 `ANDROID_HOME` 或本目录 `local.properties` 中的 `sdk.dir` 指定 SDK。首次构建需访问 Google Maven 和 Maven Central。

从仓库根目录打开 PowerShell，依次执行以下命令。

```powershell
Set-Location .\android
.\gradlew.bat -Pqa=true :app:assembleDebug :app:lintDebug
python -B tools/check_migration_6_7.py
```

QA 包名为 `dev.localaudio.player.qa.integration`，产物位于 `app/build/outputs/apk/debug/`。常规 Debug 构建去掉 `-Pqa=true`。音频 JVM 检查需要已解压的 Gradle，见[复现步骤](docs/archive/AUDIO_140.md)。

## 旧工作区迁移与签名

- 从旧目录结构更新后，请把原根目录未纳入 Git 的 `local.properties`、`keystore.properties` 放到 `android/`。签名配置中的相对 `storeFile` 也以该目录为基准，必要时更新路径。不要提交密钥和口令。
- Debug 无需发布签名。Release 缺少配置时停止打包。`standard` 直接签名，`lineage` 产出未签名 APK，另行执行受控签名。配置模板见[历史发布清单第 9 节](docs/archive/RELEASE_CHECKLIST.md)。
- v1.2.4 使用 Android Debug 自签名证书。切换签名之前需验证覆盖升级兼容性，卸载会清除应用数据。先导出歌单并备份校正记录。

## 工程索引

- `app/` 包含 Kotlin 客户端、JNI、Oboe、Room 数据库版本及资源。`local-maven/` 提供 usbdac 依赖，[对应源码与校验值](../THIRD_PARTY_NOTICES.md)保留在仓库根目录的依赖说明中。
- [元数据匹配](docs/METADATA_MATCHING.md) · [专辑顺序决策](docs/adr/ADR-001-album-local-order.md) · [历史设计与测试档案](docs/archive/)
- 历史文档中的 `app/`、`tools/` 与 Gradle 命令均以本目录为基准。版本状态以[当前验收记录](docs/INTEGRATION_150.md)为准。
