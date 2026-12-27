# 澄音 Windows

桌面客户端使用 .NET 10、C#、Avalonia 和 MVVM。当前可启动基础窗口，尚未接入音频播放。开发无需完整 Visual Studio、Android SDK 或元数据服务。

## 本地运行

安装 .NET 10 x64 SDK 并将包含 `dotnet.exe` 的目录加入 PATH。在本目录打开 PowerShell，首次构建会通过 NuGet 下载依赖。

```powershell
.\dev.ps1 --version
.\dev.ps1 build
.\dev.ps1 run --project Chengyin.App
```

`global.json` 允许使用 .NET 10 的稳定版 SDK。若系统先找到旧版 `dotnet.exe`，直接执行 `dotnet` 可能报找不到兼容 SDK。`dev.ps1` 会从环境变量和用户 PATH 选择 .NET 10，执行后恢复原环境。

## 目录

- `Chengyin.slnx` 包含界面和平台两个项目。
- `Chengyin.App/` 放应用入口、AXAML 视图和 ViewModel。
- `Chengyin.Platform/` 预留给 Windows 系统媒体控制、音频设备、托盘和本地文件访问。

## 下一步

1. 验证窗口缩放、中文显示和键盘操作。
2. 接入本地文件选择，使用 libmpv 和 WASAPI 共享模式验证 WAV、FLAC、MP3 播放。
3. 接通播放、暂停、拖动和切歌，确认自然结束时只前进一首。

界面与播放状态通过 ViewModel 连接。音频设备、系统媒体按键和托盘由 Windows 适配层处理。独占输出与 DoP 单独验收。
