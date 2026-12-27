# 澄音 · Chengyin

<img src="android/docs/icon-preview.png" width="84" align="right" alt="澄音图标" />

澄音是一款本地音乐播放器。Android 版支持系统混音和 USB DAC 直连，Windows 版正在筹备。

[下载 Android 版](https://github.com/MrXXXie/chengyin-player/releases) · [Android 安装与构建](android/README.md) · [开发协作](AGENTS.md)

## 开发入口

| 目录 | 用途 | 当前状态 |
| --- | --- | --- |
| [windows/](windows/README.md) | C#、Avalonia、Windows 系统集成 | .NET 10 桌面工程，播放功能待开发 |
| [android/](android/README.md) | Kotlin、Jetpack Compose、Media3、USB DAC | 可用 Android Studio 单独打开，见[开发计划](android/ROADMAP.md) |
| [core/](core/README.md) | 双端共用的 C++ 音频算法和播放规则 | 按实际需求逐步提取 |
| [server/](server/README.md) | 可选的本地元数据候选服务 | 独立运行，本地播放无需启动 |

两个客户端独立构建。开发 Windows 版无需配置 Android SDK。原有 Gradle 命令请在 `android/` 目录执行。

## 许可

[GPL-3.0-only](LICENSE) · [第三方组件与署名](NOTICE) · [依赖和对应源码](THIRD_PARTY_NOTICES.md)
