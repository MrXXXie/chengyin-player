# 澄音 CHENGYIN v1.5.0-beta.1-dev25 · 源码预览

**开发预览，非正式稳定版，不提供 APK。** 正式用户仍可从 [v1.2.4](https://github.com/MrXXXie/chengyin-player/releases/tag/v1.2.4) 下载安装包，不需要卸载、清除数据或更换签名。此预览面向开发者与测试协作者，versionCode 25。应用候选源码提交 `dbddadd`，后续 `3d0f4a4` 增补离线检查工具及记录；本发布分支仅再整理说明文档。

## 开发进展

- 本地音乐曲库：文件夹、专辑、歌手分类、中文/数字排序、可自定义导航、歌单编辑与导入导出；资料管理保护人工校正，在线发行版全曲校验失败时保留原有曲序。
- 音频：USB 独占、PCM 原采样率和有效位深、24→32 位槽无损扩展；DSD 采用 Native/DoP 分离协商，DSP 在 DSD 路径旁路，不静默转 PCM。支持的解码器范围及边界见 [CODECS.md](../CODECS.md)。
- 解码预读队列：等待中的取消任务及时释放、慢关闭从 USB 写入线程隔离、阻塞中的 JNI 解码由唯一生产者释放。仍不能强制结束永久阻塞的底层读取。
- 独立 Windows Audio Monitor 配套；Player 可导出 AudioTrace，接口规范和模拟样例见 [companion/README.md](../companion/README.md)。本仓库仅发布 Android Player 源码，不提供 Windows 二进制。

## 验证范围（候选 dbddadd）

| 范围 | 实际证据 |
|---|---|
| JVM/脚本 | DecodeAheadCheck 117 项通过，15 次独立 JVM 复跑；修订压力场景 dev24 3/7、dev25 7/7；`check_audio.py` 通过，合成 DSD64–512 连续写入软件回归。 |
| 构建 | ARM64 独立 QA 构建；复用 dev23 的 8 个原生库且逐一哈希一致，重编应用层，未完成全新 NDK 构建或同版本双 ABI 验收。 |
| 数据保护 | 独立 QA dev22→25 原地升级的测试中，曲库及人工校正逐行保持，歌单及排序保持；此证据不是正式包升级验收。 |
| 真机 | 一款 K17 RAW DAC 的三个合成 DSD64 片段连续通过，单次开流、两次边界切换、末尾一次排空，累计字节帧及参考 CRC 对照一致；反馈锁定，未见超时/欠载/丢帧。 |
| 外部诊断 | C2 Pro 50 SPS 短时同步采集未报告丢样，未见明显 USB 供电跌落；无线对时和采样频率限制解释范围。 |

**尚未完成：** 同版本完整双 ABI、真实高倍率和多 DAC 连续播放、完整格式矩阵、真机 SAF/大文件与真实 DST、物理数字输出、声音回录与爆音听测、正式签名升级。应用侧 CRC、单流及计数通过不等于模拟输出无爆音或物理端到端 bit-perfect。历史不同开发版本的结果不替代本候选验收。[完整门禁](../RELEASE_CHECKLIST.md) 仍未闭环。

## 构建、许可与安全

- 使用自己的本地开发签名、隔离 QA 包、模拟器和非音乐合成夹具；参考 [构建及再链接](../CODECS.md)、[NOTICE](../../NOTICE)、[第三方许可](../../THIRD_PARTY_NOTICES.md)、[GPL-3.0-only](../../LICENSE)。本次仅发布对应源码，由开发者自行构建；不分发预构建 QA 或正式 APK。
- USB 直连可能绕过系统音量。切换设备或开始测试前请确认外接设备安全、耳机离耳，按实际端点能力使用。不要在未知设备强制 Native 输出。
- 不提交私人曲库、原始音频、私有日志、设备地址或签名密钥。

## 历史版本

- [v1.2.4](https://github.com/MrXXXie/chengyin-player/releases/tag/v1.2.4)：当前稳定版，保留历史 APK 及校验文件。
- [v1.1.0](https://github.com/MrXXXie/chengyin-player/releases/tag/v1.1.0)：历史稳定版，保留历史 APK/校验文件。
- [v0.7.0](https://github.com/MrXXXie/chengyin-player/releases/tag/v0.7.0)：早期源码版本，无安装附件。
