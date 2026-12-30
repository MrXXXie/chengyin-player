# 独立 QA 构建、源码与再链接

本页为整合快照的操作说明，尚未执行。使用独立副本、JDK 17、Android SDK 36、NDK 28.2.13676358、CMake 3.31.1。Gradle 使用仓库 wrapper。完整验收必须指定 losslessCodecs，普通 debug 缺少 FFmpeg 时不可用来判断 ALAC/APE/DST。

## 构建

Linux、WSL 或 macOS 需对应宿主 NDK。WSL 不能直接调用 Windows NDK。先将 ANDROID_NDK_ROOT 指向 NDK 根目录。首次使用需准备 Gradle 依赖。两种 ABI 使用各自的独立目录，避免同名 APK 被替换。

```bash
bash tools/prepare_lossless.sh arm64-v8a
./gradlew -Pqa=true -PqaAbi=arm64-v8a -PlosslessCodecs=true :app:assembleDebug :app:lintDebug
```

x86_64 额外从 com.google.oboe:oboe:1.11.2 的同架构 AAR 内容及匹配 NDK 取得 liboboe.so 和 libc++_shared.so，放入临时副本 app/src/main/jniLibs/x86_64/，记录来源和哈希。仓库只带 ARM64 运行库。将上面两行的 arm64-v8a 一起改为 x86_64。Windows 端如需单独执行 Gradle，复制准备好的 .lossless/<ABI> 整目录，再用同版本 Windows NDK。

## 组件与再链接

- 归档 third_party/usbdac-0.2.6-source.tar.gz 内 usbdac-0.2.6/native/ffmpeg/vendor/ffmpeg-9.1.tar.xz 和 native/wavpack/vendor/wavpack-5.9.0.tar.xz 的预期哈希见 [局部 SBOM](../licenses/codecs.cdx.json)。这只列两份输入源码。
- tools/prepare_lossless.sh 使用静态 FFmpeg，关闭网络，启用 MOV/APE 解复用、ALAC/APE/DST 解码。app/src/main/cpp/CMakeLists.txt 将 libavformat、libavcodec、libavutil 与 lossless.c 链接为 libcylossless.so。旧 FFmpeg WV 路径已删除，必须重新准备静态库。
- WavPack 独立由 CMake 提取源码，与 wavpack_direct.c 链为 libcywv.so。纯 WV 与 WV+WVC 共用整块检查。不要改用有损核心。两个组件的原文许可在 licenses/，Gradle 将声明复制到 assets/legal/。
- 复现或替换 FFmpeg 时先按脚本核对原始归档，再在独立副本解包，保留修改差异，使用相同目标 ABI 和脚本 configure、make 参数生成替代头文件与静态库。替换该副本 .lossless/<ABI> 下 include、lib 和配置头，使用全新 CMake 构建目录运行上述 Gradle 命令重链 JNI。使用自己的 QA 签名。不要修改正式签名或覆盖用户应用。
- 发布门禁仍需记录实际配置及启用组件许可、完整依赖 SBOM、归档/补丁/对象文件和链接命令、对应源码下载地址，以及第三方可复现的替换重链记录。此说明本身不能代替这些材料。
