package dev.localaudio.player.data

/**
 * Local-only fallback suggestions (no network). They are never applied automatically:
 * only a user action (bulk fill in 音乐资料管理) persists them as manual corrections.
 */
internal object LocalFallbacks {
    private val genericFolders = setOf(
        "music", "musics", "download", "downloads", "audio", "audios", "songs", "song",
        "recordings", "sound", "新建文件夹", "音乐", "下载", "音声", "bt", "bluetooth",
        "weixin", "wechat", "telegram"
    )
    private val discLeaf = Regex("""(?i)^(disc|disk|cd)[\s_-]*\d+$""")
    private val volumeNames = setOf("primary", "internal", "external", "sdcard", "storage", "emulated")

    /** Strip the app's volume prefix ("primary/...", "primary:...") so paths look like MediaStore RELATIVE_PATH. */
    fun volumeStripped(folder: String): String {
        var f = folder.trim().replace('\\', '/').trim('/')
        if (f.isEmpty()) return ""
        val sep = f.indexOfFirst { it == '/' || it == ':' }
        if (sep > 0) {
            val head = f.substring(0, sep).lowercase()
            if (head in volumeNames) {
                var rest = f.substring(sep + 1).trimStart('/')
                if (head == "storage" || head == "emulated" || head == "sdcard") {
                    val parts = rest.split('/')
                    val cut = parts.indexOfFirst { it == "0" || it.equals("primary", true) }
                    if (cut >= 0) rest = parts.drop(cut + 1).joinToString("/")
                }
                f = rest
            }
        }
        return f.trim('/')
    }

    /** Relative folder (no volume prefix) of a track, or "" when unknown. */
    fun folderOf(t: TrackEntity): String = volumeStripped(t.folder)

    fun leaf(path: String): String =
        path.trim().replace('\\', '/').trim('/').substringAfterLast('/').trim()

    fun looksLikeDisc(folder: String): Boolean = discLeaf.matches(leaf(folder))

    /** Local cover search folders for a stored track folder: own folder, plus parent when leaf is a Disc/CD folder. */
    fun artSearchFolders(folder: String): List<String> {
        val rel = volumeStripped(folder)
        if (rel.isEmpty()) return emptyList()
        val out = ArrayList<String>(2)
        out += rel
        if (looksLikeDisc(rel)) {
            val parent = rel.substringBeforeLast('/', "")
            if (parent.isNotEmpty()) out += parent
        }
        return out.distinct()
    }

    fun artSearchFolders(t: TrackEntity): List<String> = artSearchFolders(t.folder)

    /** Suggested album name from the folder leaf for a blank album; null for generic/disc folders. */
    fun albumFromFolderPath(folder: String): String? {
        val path = volumeStripped(folder)
        if (path.isEmpty()) return null
        val name = leaf(path)
        if (name.isEmpty() || name.lowercase() in genericFolders || discLeaf.matches(name)) return null
        return MatchRules.cleanMetadataField(name)
    }

    fun albumFromFolder(t: TrackEntity): String? = albumFromFolderPath(t.folder)
}
