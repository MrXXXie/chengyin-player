package dev.localaudio.player.audio

/** User preference for how DSD reaches a USB DAC. PCM conversion is never an option here. */
enum class DsdOutputMode(val key: String, val label: String, val description: String) {
    AUTO(
        key = "auto",
        label = "自动选择（推荐）",
        description = "已确认设备支持对应规格的 Native DSD 时优先用 Native；Native 不可用且 DoP 明确可用时用 DoP；两者都不支持则拒播"
    ),
    NATIVE(
        key = "native",
        label = "Native DSD 原生直出",
        description = "只使用已验证的原生 DSD 端点；设备不支持时拒绝播放，不会静默改为 DoP 或 PCM"
    ),
    SOURCE_NATIVE(
        key = "source_native",
        label = "Native DSD · 扩展设备兼容",
        description = "仅使用驱动已收录的设备规则。请先静音并探测，核对 DAC 指示。未匹配即拒播，不转换 PCM 或 DoP。"
    ),
    K17_RAW(
        key = "k17_raw",
        label = "K17 · Native DSD 兼容模式（实验）",
        description = "只接受匹配的 K17 UAC2 RAW 双声道端点。请先静音并探测，未确认时拒播，不回退。"
    ),
    DOP(
        key = "dop",
        label = "DoP 无损封装",
        description = "只使用 DoP 24/32-bit PCM 载波；设备不支持时拒绝播放，不会静默改为 Native DSD 或 PCM"
    );

    val experimental get() = this == SOURCE_NATIVE || this == K17_RAW

    companion object {
        fun fromKey(key: String?): DsdOutputMode =
            entries.firstOrNull { it.key == key } ?: AUTO
    }
}
