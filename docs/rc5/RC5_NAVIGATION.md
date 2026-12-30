# RC5 后续：曲库定位与歌手详情返回

基线 `51c43a0`，修复源码 `c53ff33`。这是 **本地 QA 验证**，不是新的 Release。版本仍为 1.5.0-rc.5 / 31。公开 RC5 的原始验收结果见 [RC5.md](RC5.md)。

## 复现与对照

Android 16 / API 36、ARM64 模拟器，320 dpi，离线。基线与修复版均从源码构建，使用独立包名 `dev.localaudio.player.qa.integration` 和相同的本机 Debug 签名。以 Android 无障碍节点的屏幕坐标、系统导航区域及截图核对；坐标单位为物理像素。

| 项目 | 基线 | 修复版 |
|---|---|---|
| UI-F1 详情 → 全屏播放 → 返回 | 播放中，9 个共同标题全部下移 160px（80dp） | 播放、暂停两种状态分别对照，同一组 9 个标题全部偏移 0px。播放页转横屏再返回仍在原歌手的展开列表，转回竖屏后 9 个标题偏移仍为 0px |
| UI-F2 侧边导航 | 短边 412dp、字号 2.0，右侧三键导航占 x=[1584,1680)，字母栏 x=[1616,1680)，完全重叠 | 相同配置索引 x=[1488,1584)，与系统栏交集为 0。短边 412/360dp 左右三键、360dp 手势及横向分屏均可点 A 和 Z |
| UI-F3 末组与空组 | 点击末尾 L，松手后显示 E；歌曲页点 Z 显示 R | 点 L 后即使顶部仍是 E，选中态保持 L，进出播放页后也保留。手动滑动列表后跟随可见组。连续拖动可达 Z。搜索结果为单组或空时无轨道 |

基线横屏截图没有迷你条，修复版横屏有迷你条；只对照导航栏和轨道的交集，不比较两图的可见行数。无障碍 `ACTION_SET_PROGRESS` 逐项选中 A/B/C/D/E/G/L，并核对实际歌曲。未做真人 TalkBack 朗读、焦点顺序或实体机验收。

## 构建与回归

- 本次本机环境为 macOS ARM64、JDK 21（JVM 目标 17）、Gradle 9.6.0、SDK 36、NDK 28.2.13676358、CMake 3.31.1。按仓库脚本准备静态解码库；ARM64 完整 QA 的 assembleDebug 与 lintDebug 成功。Lint 为 0 错误、86 警告、3 提示；按文件、规则、级别和消息与基线逐项比对，无新增。
- 最终 QA 包 SHA-256：`862c99ab0f750a39ba425c8b7fd90588a23c8a941a785cf9b21c3ea6b998b840`。已核验 v2 签名、ARM64 原生库和清单内的 `source_sha`。本机 Debug 签名不能代表公开 QA 或正式签名，遇到签名冲突不要卸载或清除数据。
- JVM：LetterScaleCheck、LibraryTabsCheck、TrackQueueCheck、SortingCheck 通过，含万首混合语言排序。不是端到端搜索延迟测试。

## 如何复测

1. 按 [CODECS.md](../CODECS.md) 准备 ARM64 解码库，在干净的候选提交运行 `./gradlew -Pqa=true -PqaAbi=arm64-v8a -PlosslessCodecs=true -PsourceSha="$(git rev-parse HEAD)" :app:assembleDebug :app:lintDebug`。使用独立模拟器，不要覆盖已有用户应用。
2. 运行 `python3 tools/make_navigation_fixtures.py _work/RailFixtures`，输出目录必须不存在。把生成的 56 个静音 WAV 放入模拟器 Music 子目录，待 MediaStore 收录后用「导入音乐 → 全设备媒体库 → 开始扫描」。核对识别 56、失败 0，保持在线匹配关闭。
3. 竖屏 824×1680，字号 1.0。进入「歌手 → Anchor Artist」，展开全部 8 张专辑，再按歌名展开全部 30 首。点 L，播放 L Demo 01，等迷你条显示后再点 L 到底。记录 E Demo 08–14、G Demo 02、L Demo 01 的标题上沿。点迷你条进播放器，系统返回，比较同一组标题。暂停和旋转分别复测。
4. 回到「歌曲」，字号 2.0。用 1680×824 和 1680×720，分别检查左右三键和手势导航、分屏。点轨道两端、连续拖动、用无障碍操作选择中间组；核对实际歌曲与高亮。搜索 `Z Other` 和不存在的字符串，核对轨道隐藏，退出搜索后恢复。
5. 纯 JVM 检查：一同编译 `app/src/main/java/dev/localaudio/player/ui/LetterScale.kt` 与 `tools/LetterScaleCheck.kt`，运行 `LetterScaleCheckKt`，覆盖 2–28 组、0–32 行容量共 891 种组合。

本次不改播放引擎、音频格式、数据结构、正式签名和版本号。静音样本仅用来验证界面与导航，不能据此判断 USB 输出、爆音或位精确性。[正式发布门禁](../RELEASE_CHECKLIST.md) 仍需独立验收。
