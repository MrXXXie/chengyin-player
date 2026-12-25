# 澄音 1.0.0 视觉设计说明

> 设计来源：Antigravity（2026-12-25），「曜石黄铜 · 静谧声学」与图标「澄镜 · 声阑」。

## 诊断

- 旧版（v0.6–v0.7）同时使用琥珀 `#F2B45C`、青色 `#6FD6C4`、紫色 `#8B7CF6`，三色互相竞争；大量圆角卡片描边 + 满屏胶囊 + 圆形光晕，显得零碎、像拼凑的模板。
- 新方向：**纯曜石暗底 + 拉丝黄铜主色 + 矿青仅作校验状态**，靠明度分层（而非描边）建立秩序；去掉装饰性光晕与堆叠胶囊。

## 设计 Tokens（`app/src/main/java/dev/localaudio/player/ui/theme/Theme.kt`）

| Token | Hex | 用途 |
|---|---|---|
| Obsidian | `#090A0C` | 应用背景 |
| Surface1 | `#111317` | 列表行 / 搜索框 / 未选中卡片 |
| Surface2 | `#171A20` | 选中态 / 摘要卡 / 弹窗 |
| Surface3 | `#20242D` | 高台阶层 |
| Amber（Brass） | `#D4A359` | 主色：选中、进度、图标核心、强调 |
| AmberDeep | `#A9783A` | 渐变深端 |
| Teal（Mineral） | `#6FA89F` | 仅 Verified / 活跃状态 |
| Violet（Titanium） | `#8B8F99` | 中性辅助（WAV 徽章等），不再用紫色 |
| TextPrimary | `#F2EFE9` | 主文字 |
| TextSecondary | `#A7ABB5` | 次文字 |
| TextTertiary | `#7F8591` | 辅助说明 |
| Stroke | `#12FFFFFF` | 0.5–1dp 发丝线（少量） |
| Danger | `#D96C6C` | 错误 |

字体：标题 25sp/31，页面标题 22sp/28，小组标题 14sp，正文 15/13/12sp，标签 10–13sp；时间用等宽数字 `tnum`。圆角：小控件 8–12dp，卡片 16dp，大面 22dp。

## 图标「澄镜 · 声阑」

- 270° 开口 C 环（`#F0EDE6`，4.8 宽）：字母 C（CHENGYIN）+ 功放旋钮/黑胶转盘意象；
- 180° 钛灰细弧（`#7E8490`，2.0 宽）：呼应「澄」的静水与声学腔体；
- 中心黄铜音核（r=4.4）+ 3 个锁相点（r=1.6）：Hi-Fi 0 dB 基准灯与唱针焦点。
- 严格位于自适应图标 66dp 安全圆内（外沿 27.6–80.4dp），背景 `#0B0C0F`；另提供 `ic_launcher_monochrome.xml` 供 Android 13+ 主题图标使用；顶栏品牌标 `ic_brand_mark.xml` 同图形。

`app/src/main/res/drawable/ic_launcher_foreground.xml`（关键路径）：

```xml
<path android:pathData="M71,37 A24,24 0 1,0 71,71"
    android:fillColor="#00000000" android:strokeColor="#F0EDE6"
    android:strokeWidth="4.8" android:strokeLineCap="butt" />
<path android:pathData="M54,40 A14,14 0 0,0 54,68"
    android:fillColor="#00000000" android:strokeColor="#7E8490"
    android:strokeWidth="2.0" android:strokeLineCap="butt" />
<path android:fillColor="#D4A359" android:pathData="M54,49.6 a4.4,4.4 0 1,0 0.02,0 z" />
```

预览：`docs/icon-preview.png`。

## 逐页改造

1. **曲库**：单层紧凑头（黄铜小标「曲库」+ 数量/时长 + 在线补全）替代大标题区；搜索框无边框、容器 `Surface1`；筛选 chips 去描边；曲目行无边框/渐变/重阴影，当前曲目仅 8% 黄铜底。
2. **播放**：方形 244dp 封面（16dp 圆角）取代 276dp 圆形光晕；元信息收为单行小字；保留歌词/在线识别、进度条与播放控制；去掉底部队列卡；播放页隐藏底栏。
3. **UAC 直连**：方形 208dp 封面（15dp 圆角）取代 224dp 圆形光晕；封面不带圆环/边框；频谱改黄铜；状态胶囊合并为单一（`DSD DoP · Verified` / `无损 · Verified`）；技术详情折叠。
4. **输出**：模式选择卡去描边（仅选中黄铜 45% 边）、新增活跃输出摘要卡（设备 + 采样率/格式/独占）；系统设备/设备信息/高级与诊断仍为折叠项。
5. **底栏**：自绘 64dp，顶部 0.5dp 发丝线，无 M3 椭圆指示器；选中项 16×2dp 黄铜短杠 + `TextPrimary` 图标文字。

## 仍可继续（未做完 / 待真机确认）

- 输出页并排双列模式卡与三合一折叠清单（未落地）。
- 真机检查新 UI 的布局溢出、触控热区、图标在桌面/最近任务中的显示。
- 歌词/队列可进一步统一为 `ModalBottomSheet`（当前歌词为弹窗）。


## v1.1.0 视觉与交互增补（2026-12-25）

- **全屏歌词页**（`ui/LyricsScreen.kt`）：Obsidian 底 + 96px 封面 18% 透明度 + 纵向渐变遮罩；顶部收起键/歌名/歌手与歌词来源；当前行 22sp 加粗、逐 token 裁剪为黄铜色扫光，非当前行按距离 82%/58%/40% 透明度；`v1:`/`v2:` 左/右对齐；底部进度条。
- **播放页**：封面由 244dp 改为响应式 `min(屏宽-56dp, 400dp)` 方形封面（16dp 圆角），更接近“封面铺满上半屏”的现代播放器；顶部调音台入口。
- **调音台**（`ui/EqScreen.kt`）：弹窗全屏；顶部标题 + DSP Switch；当前曲线卡（20Hz–20kHz 对数频响曲线、±15dB、填充渐变）；三段切换（图形 EQ / 耳机库 / 内置风格）；10 段柱状滑杆（黄铜拇指/轨道/中心线，高 236dp）；前级滑杆 + 全部归零/自动前级/平直关闭；耳机库搜索 + 分类 chips + 当前耳机卡（恢复默认/频段细调/关闭 DSP）+ 736 条列表；底部固定说明（USB 直连 PCM 生效、非位精确、DSD 自动旁路、系统混音档不受影响）。
- **底栏**：保持极简 64dp + 黄铜短杠；播放/UAC 页隐藏。
- **顶栏**：品牌副标题收敛为 `CHENGYIN`（9sp、2.2 字距、单行），解决拥挤换行；图标沿用刷新/调音台/设置。
- **UAC 页**：封面 208dp 方形；状态胶囊新增 `DSP · 名称 · Verified`（黄铜色）；证据卡“位”显示 `应用内 PEQ · 名称（非源码位精确）`，CRC 显示“写入 DAC 的 DSP PCM CRC32”。
