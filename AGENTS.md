# 澄音开发约定

- 先确认任务所属平台。Windows 任务默认只改 `windows/`，Android 任务只改 `android/`。跨端变更说明影响范围，保留其他开发者的改动。
- Windows 用 .NET 10、C#、Avalonia 和 MVVM。在 `windows/` 执行 `.\dev.ps1 build`。界面放在 `Chengyin.App`，媒体控制、设备管理及音频后端放在 `Chengyin.Platform`。
- Android 用 Kotlin 和 Jetpack Compose。构建、脚本与验收说明见 [android/README.md](android/README.md)。
- 仅将两端确实共用的算法或规则提取到 `core/`。使用 C++ 和 CMake，平台 API、UI、JNI 和 P/Invoke 留在各端。
- 播放队列只由一个组件推进。独占输出失败要明确提示，DoP 旁路 DSP。区分软件校验与硬件实测。
- 修改后运行受影响模块的检查，说明通过项与未验证项。不要提交密钥、私人曲库、构建产物或设备标识。
