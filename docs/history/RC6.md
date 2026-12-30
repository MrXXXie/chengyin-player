# RC6 独立 QA 交付

基线 `632f976`，冻结源码 `273c52651e4e82e1cb49cde2383435b79782794d`。用户提供的 rc5-navigation.patch（标识 c53ff33，SHA-256 258815DEE6FDE8A1B79CE1E78D348BD392F5D20DC4C0959B32A2F2C1B6D0A087）提供初始导航修改及合成夹具。沿用源码前保留来源，公开发布前确认贡献授权。外部 APK 和旧测试结论均未纳入本次构建及验收。

- 歌手详情在离开前保存展开状态、首个可见条目及偏移。恢复时等待媒体库首帧和异步排序，按歌曲 ID 重新计算位置。
- 侧边栏避开系统安全区域；末组定位保持用户选择，手动滚动恢复跟随。两行及以上固定首尾，单行上下区域可达首尾。按下后以实际选中字母为锚点，扣除触摸容差再映射拖动距离。
- 音频、数据库与签名配置未改。SDK 36、NDK 28.2.13676358、CMake 3.31.1，ARM64 离线构建，启用完整解码。原 QA 与 RC6 的 v3 签名指纹相同。APK SHA-256 为 `CC211FFC98CDE5509ADE5135C7FCF181C4B7EC76632DCD33E70503ECAF103DC9`。
- QA 包名 `dev.localaudio.player.qa.integration`。仅同证旧 QA 可尝试保数据升级，不覆盖正式应用。未进行安装或功能测试。
- 下一步按 [路线图](../../ROADMAP.md) 独立验收，使用 tools/LetterScaleCheck.kt 与 tools/make_navigation_fixtures.py。不得用原补丁或 RC5 证据替代本次结果。
