package dev.localaudio.player.data

data class ImportPolicy(val min: Long = 0, val max: Long = Long.MAX_VALUE) {
    init { require(min in 0..max) { "大小范围无效" } }
    fun accepts(size: Long) = size in min..max || (size < 0 && min == 0L && max == Long.MAX_VALUE)
    companion object {
        fun bytes(value: String, unit: Int, default: Long): Long {
            if (value.isBlank()) return default
            return value.toBigDecimal().multiply(1024.toBigDecimal().pow(unit + 1)).longValueExact()
        }
        fun mime(file: String, reported: String): String? = when (file.substringAfterLast('.').lowercase()) {
            "wav", "wave" -> "audio/wav"
            "flac" -> "audio/flac"
            "iso" -> "audio/x-dsd-iso"
            "dsf", "dff" -> "audio/x-" + file.substringAfterLast('.').lowercase()
            "mp3" -> "audio/mpeg"
            "m4a","alac" -> "audio/mp4"
            "aac","aiff","aif","ape","opus","ogg","wma" -> "audio/" + file.substringAfterLast('.').lowercase()
            else -> reported.takeIf { it.startsWith("audio/") }
        }
    }
}
