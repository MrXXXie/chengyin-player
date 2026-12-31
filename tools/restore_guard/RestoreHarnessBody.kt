private class RestoreOutcome(val ok: Boolean, val message: String)

private class Preview(
    val backup: BackupDocument,
    val localPlaylists: Map<String, List<Long>>,
    val localCorrections: Map<Long, TrackEnrichment>,
    val mergedMerge: MergeResult,
    val mergedReplace: MergeResult,
)

private class FakePrefs(private val file: File?) : android.content.SharedPreferences {
    private val map = LinkedHashMap<String, Any?>()
    var failCommit = false
    var commits = 0

    init {
        if (file != null && file.isFile) {
            for (line in file.readLines(Charsets.UTF_8)) {
                if (line.isEmpty()) continue
                val tab = line.indexOf('\t')
                if (tab < 0) continue
                map[line.substring(0, tab)] = String(java.util.Base64.getDecoder().decode(line.substring(tab + 1)), Charsets.UTF_8)
            }
        }
    }

    private fun persist() {
        val f = file ?: return
        f.parentFile?.mkdirs()
        f.writeText(map.entries.joinToString("\n") { e ->
            e.key + "\t" + java.util.Base64.getEncoder().encodeToString((e.value as? String ?: "").toByteArray(Charsets.UTF_8))
        }, Charsets.UTF_8)
    }

    override val all: Map<String, *> get() = LinkedHashMap(map)
    override fun edit(): android.content.SharedPreferences.Editor = EditorImpl()

    inner class EditorImpl : android.content.SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, String>()
        private val removed = HashSet<String>()
        private var clearFlag = false
        override fun putString(key: String, value: String?): android.content.SharedPreferences.Editor { pending[key] = value ?: ""; return this }
        override fun remove(key: String): android.content.SharedPreferences.Editor { removed += key; return this }
        override fun clear(): android.content.SharedPreferences.Editor { clearFlag = true; return this }
        override fun commit(): Boolean {
            if (failCommit) return false
            if (clearFlag) map.clear()
            for (k in removed) map.remove(k)
            for ((k, v) in pending) map[k] = v
            commits++
            persist()
            return true
        }
        override fun apply() { commit() }
    }
}

/** Replicates EnrichmentStore.applyBackup (OnlineMetadata.kt:313-349) on the host. */
private class FakeEnrich(private val file: File? = null) {
    private val mutex = Mutex()
    @Volatile var items: Map<Long, TrackEnrichment> = emptyMap()
    @Volatile var beforeCas: (() -> Unit)? = null

    init {
        if (file != null && file.isFile) {
            val text = file.readText(Charsets.UTF_8)
            val dec = BackupCodec.decode(text)
            if (dec is BackupDecodeResult.Ok) {
                items = dec.backup.corrections.associate { it.trackId to it.toEnrichment() }
            }
        }
    }

    fun persist() {
        val f = file ?: return
        val doc = BackupDocument(
            createdAt = 1L,
            corrections = items.values.filter { it.trackId > 0L }.sortedBy { it.trackId }.map { it.toCorrectionBackup() }
        )
        f.writeText(BackupCodec.encode(doc), Charsets.UTF_8)
    }

    var failDatabase = false
    suspend fun applyBackup(items: Map<Long, TrackEnrichment>, expected: Map<Long, TrackEnrichment>,
                            beforeSave: () -> Unit, rollback: () -> Unit, onApplied: (Map<Long, TrackEnrichment>) -> Unit): Int {
        val clean = items.values.mapNotNull { raw ->
            if (raw.trackId <= 0L) return@mapNotNull null
            val title = if (raw.title.isEmpty()) "" else MatchRules.cleanMetadataField(raw.title) ?: return@mapNotNull null
            val artist = MatchRules.cleanOptionalField(raw.artist) ?: return@mapNotNull null
            val album = MatchRules.cleanOptionalField(raw.album) ?: return@mapNotNull null
            val albumArtist = MatchRules.cleanOptionalField(raw.albumArtist) ?: return@mapNotNull null
            val local = expected[raw.trackId]
            val coverFile = local?.coverFile.orEmpty()
            raw.copy(
                title = title, artist = artist, album = album, albumArtist = albumArtist,
                coverFile = coverFile,
                coverUrl = if (coverFile.isNotBlank()) local?.coverUrl.orEmpty()
                else raw.coverUrl.takeIf { it.startsWith("https://") && it.length <= 2048 && !it.contains(' ') }.orEmpty(),
                lyricsPlain = MatchRules.cleanLyrics(raw.lyricsPlain),
                lyricsSynced = MatchRules.cleanLyrics(raw.lyricsSynced),
                lyricsSource = raw.lyricsSource.take(512),
                source = if (coverFile.isNotBlank()) raw.origins(art = local?.origin("封面").orEmpty()) else raw.source.take(512),
                confidence = raw.confidence.coerceIn(0, 100),
                updatedAt = raw.updatedAt.coerceAtLeast(0L)
            )
        }
        return mutex.withLock {
            beforeCas?.invoke()
            check(this.items == expected) { "本地资料已更新，请重新预览" }
            beforeSave()
            if (failDatabase) {
                rollback()
                error("database write failed")
            }
            this.items = expected + clean.associateBy { it.trackId }
            persist()
            onApplied(this.items)
            clean.size
        }
    }
}

private class World(val dir: File) {
    val prefs = FakePrefs(File(dir, "prefs.txt"))
    val enrich = FakeEnrich(File(dir, "enrich.json"))
    var snapshotFile = File(File(dir, "state"), "pre_restore_backup.json")
    var undoGuard = File(File(dir, "state"), "pre_restore_guard.sha256")
    val writer = Mutex()
    var tracks: Set<Long> = emptySet()
    var writeCount = 0
    /** return true = fail this write (injected). */
    var writeFault: ((Int, File) -> Boolean)? = null

    private fun writeAtomic(f: File, text: String) {
        writeCount++
        if (writeFault?.invoke(writeCount, f) == true) throw java.io.IOException("injected write failure #$writeCount")
        AtomicFiles.write(f, text)
    }

    fun preview(backup: BackupDocument): Preview {
        val localPlaylists = PlaylistStore.readAll(prefs)
        val existingIds = tracks
        val mergedMerge = BackupMerger.merge(localPlaylists, enrich.items, backup, existingIds = existingIds,
            options = RestoreOptions(mode = RestoreMode.MERGE))
        val mergedReplace = BackupMerger.merge(localPlaylists, enrich.items, backup, existingIds = existingIds,
            options = RestoreOptions(mode = RestoreMode.REPLACE_PLAYLISTS))
        return Preview(backup, localPlaylists, enrich.items, mergedMerge, mergedReplace)
    }

    val alternate = File(snapshotFile.parentFile, "pre_restore_backup_alt.json")
    // INSERT_PRODUCTION
}
private val results = ArrayList<String>()
private var failed = 0

private fun case(name: String, ok: Boolean, detail: String) {
    if (!ok) failed++
    results += (if (ok) "CASE $name PASS" else "CASE $name FAIL") + " :: " + detail
    println((if (ok) "CASE $name PASS" else "CASE $name FAIL"))
}

private fun base(w: World) {
    w.prefs.edit().putString("收藏", "10,11").putString("工作", "1,2,3").putString("旧歌单", "5").commit()
    w.enrich.items = mapOf(1L to TrackEnrichment(1L, title = "人工标题", artist = "歌手甲", album = "专辑一",
        source = "人工", updatedAt = 100L))
    w.enrich.persist()
    w.tracks = setOf(1L, 2L, 3L, 5L, 10L, 11L, 20L, 21L)
}

private fun backupDoc() = BackupDocument(
    createdAt = 777L,
    playlists = listOf(
        PlaylistBackup("收藏", listOf(10L)),
        PlaylistBackup("工作", listOf(1L, 2L, 20L)),
        PlaylistBackup("备份新", listOf(21L)),
    ),
    corrections = listOf(
        CorrectionBackup(trackId = 2L, title = "备份标题二", artist = "备份歌手", album = "备份专辑", source = "人工", updatedAt = 500L)
    )
)

private val PRE_RESTORE = "收藏=10,11|工作=1,2,3|旧歌单=5"
private val POST_RESTORE = "收藏=10,11|工作=1,2,20|备份新=21"

private fun pl(w: World): String = PlaylistStore.readAll(w.prefs).entries.joinToString("|") { it.key + "=" + it.value.joinToString(",") }

private fun newWorld(tag: String): World {
    val dir = java.nio.file.Files.createTempDirectory("restore-$tag").toFile()
    return World(dir)
}

/** Restore REPLACE + return the world. */
private suspend fun restoredWorld(tag: String): Pair<World, Preview> {
    val w = newWorld(tag)
    base(w)
    val p = w.preview(backupDoc())
    val r = w.runRestore(p, RestoreMode.REPLACE_PLAYLISTS)
    check(r.ok) { "setup restore failed: ${r.message}" }
    return w to p
}

fun main(args: Array<String>) {
    runBlocking {
        // S01 normal restore + undo (REPLACE)
        run {
            val w = newWorld("s01"); base(w)
            val p = w.preview(backupDoc())
            val r = w.runRestore(p, RestoreMode.REPLACE_PLAYLISTS)
            val restored = pl(w)
            val itemsAfter = w.enrich.items.keys.toSortedSet().toList()
            val u = w.runUndo()
            val after = pl(w)
            val u2 = w.runUndo()
            case("S01-normal-undo", r.ok && restored == POST_RESTORE && itemsAfter == listOf(1L, 2L) && u.ok && after == PRE_RESTORE
                && w.enrich.items[1L] == TrackEnrichment(1L, title = "人工标题", artist = "歌手甲", album = "专辑一", source = "人工", updatedAt = 100L)
                && w.enrich.items.containsKey(2L) && !u2.ok,
                "restore=${r.ok} restored=[$restored] items=$itemsAfter undo=${u.ok} after=[$after] secondUndo=${u2.ok} guard=${AtomicFiles.read(w.undoGuard)}")
        }

        // S02 cold start: new World objects over the same persisted files
        run {
            val w = newWorld("s02"); base(w)
            val p = w.preview(backupDoc())
            val r = w.runRestore(p, RestoreMode.REPLACE_PLAYLISTS)
            val w2 = World(w.dir)
            w2.tracks = w.tracks
            val u = w2.runUndo()
            case("S02-cold-start-undo", r.ok && u.ok && pl(w2) == PRE_RESTORE,
                "restore=${r.ok} coldUndo=${u.ok} playlists=[${pl(w2)}] guard=${AtomicFiles.read(w2.undoGuard)}")
        }

        // S03 new playlist after restore -> refuse
        run {
            val (w, _) = restoredWorld("s03")
            PlaylistStore.write(w.prefs, "恢复后新建", listOf(20L, 21L))
            val u = w.runUndo()
            case("S03-new-playlist-refuses", !u.ok && pl(w).contains("恢复后新建=20,21"), "undo=${u.ok} msg=${u.message} playlists=[${pl(w)}]")
        }

        // S04 delete playlist after restore -> refuse
        run {
            val (w, _) = restoredWorld("s04")
            PlaylistStore.remove(w.prefs, "备份新")
            val u = w.runUndo()
            case("S04-delete-playlist-refuses", !u.ok && !pl(w).contains("备份新"), "undo=${u.ok} playlists=[${pl(w)}]")
        }

        // S05 rename playlist after restore -> refuse
        run {
            val (w, _) = restoredWorld("s05")
            PlaylistStore.rename(w.prefs, "备份新", "改名歌单")
            val u = w.runUndo()
            case("S05-rename-playlist-refuses", !u.ok && pl(w).contains("改名歌单=21"), "undo=${u.ok} playlists=[${pl(w)}]")
        }

        // S06 reorder tracks after restore -> refuse
        run {
            val (w, _) = restoredWorld("s06")
            PlaylistStore.write(w.prefs, "工作", listOf(1L, 20L, 2L))
            val u = w.runUndo()
            case("S06-reorder-tracks-refuses", !u.ok && pl(w).contains("工作=1,20,2"), "undo=${u.ok} playlists=[${pl(w)}]")
        }

        // S07 add favorite after restore -> refuse
        run {
            val (w, _) = restoredWorld("s07")
            PlaylistStore.write(w.prefs, "收藏", listOf(10L, 11L, 2L))
            val u = w.runUndo()
            case("S07-add-favorite-refuses", !u.ok && pl(w).contains("收藏=10,11,2"), "undo=${u.ok} playlists=[${pl(w)}]")
        }

        // S08 remove favorite after restore -> refuse
        run {
            val (w, _) = restoredWorld("s08")
            PlaylistStore.write(w.prefs, "收藏", listOf(10L))
            val u = w.runUndo()
            case("S08-remove-favorite-refuses", !u.ok && pl(w).contains("收藏=10"), "undo=${u.ok} playlists=[${pl(w)}]")
        }

        // S09 edit correction after restore -> refuse
        run {
            val (w, _) = restoredWorld("s09")
            w.enrich.items = w.enrich.items + (2L to w.enrich.items.getValue(2L).copy(title = "用户手改"))
            w.enrich.persist()
            val u = w.runUndo()
            case("S09-edit-correction-refuses", !u.ok && w.enrich.items.getValue(2L).title == "用户手改", "undo=${u.ok} msg=${u.message}")
        }

        // S10 legacy snapshot without guard -> refuse
        run {
            val (w, _) = restoredWorld("s10")
            w.undoGuard.delete()
            val u = w.runUndo()
            case("S10-no-guard-refuses", !u.ok && pl(w) == POST_RESTORE, "undo=${u.ok} msg=${u.message} playlists=[${pl(w)}]")
        }

        // S11 wrong guard -> refuse
        run {
            val (w, _) = restoredWorld("s11")
            AtomicFiles.write(w.undoGuard, "0".repeat(64))
            val u = w.runUndo()
            case("S11-wrong-guard-refuses", !u.ok && pl(w) == POST_RESTORE, "undo=${u.ok} playlists=[${pl(w)}]")
        }

        // S12 corrupt snapshot -> refuse
        run {
            val (w, _) = restoredWorld("s12")
            AtomicFiles.write(w.alternate, "{broken")
            val u = w.runUndo()
            case("S12-corrupt-snapshot-refuses", !u.ok && pl(w) == POST_RESTORE, "undo=${u.ok} msg=${u.message}")
        }

        // One guard publication per transaction. Fail both publication points independently.
        run {
            val w = newWorld("s13"); base(w)
            w.writeFault = { _, f -> f == w.undoGuard }
            val r = w.runRestore(w.preview(backupDoc()), RestoreMode.REPLACE_PLAYLISTS)
            val u = w.runUndo()
            case("S13-guard-publish-failure", !r.ok && !u.ok && pl(w) == POST_RESTORE &&
                w.enrich.items.keys == setOf(1L, 2L), r.message)
        }
        run {
            val (w, _) = restoredWorld("s14")
            w.writeFault = { _, f -> f == w.undoGuard }
            val u = w.runUndo()
            case("S14-used-publication-failure", !u.ok && pl(w) == PRE_RESTORE && !w.runUndo().ok, u.message)
        }
        run {
            val w = newWorld("s15"); base(w)
            w.writeFault = { _, f -> f == w.alternate }
            val r = w.runRestore(w.preview(backupDoc()), RestoreMode.REPLACE_PLAYLISTS)
            case("S15-snapshot-write-failure", !r.ok && pl(w) == PRE_RESTORE &&
                w.enrich.items.keys == setOf(1L) && !w.undoGuard.exists(), r.message)
        }
        run {
            val (w, _) = restoredWorld("s16")
            val old = AtomicFiles.read(w.undoGuard)
            w.writeFault = { _, f -> f == w.snapshotFile }
            val r = w.runRestore(w.preview(backupDoc()), RestoreMode.REPLACE_PLAYLISTS)
            w.writeFault = null
            case("S16-preserve-prior-undo", !r.ok && AtomicFiles.read(w.undoGuard) == old &&
                w.runUndo().ok && pl(w) == PRE_RESTORE, r.message)
        }
        // S17 concurrent: second restore/undo while writer lock held
        run {
            val (w, p) = restoredWorld("s17")
            w.writer.lock()
            val r = w.runRestore(p, RestoreMode.REPLACE_PLAYLISTS)
            val u = w.runUndo()
            w.writer.unlock()
            case("S17-mutex-blocks-concurrent", !r.ok && r.message.contains("已有恢复操作正在进行") && !u.ok && u.message.contains("已有恢复操作正在进行"),
                "restore=${r.ok}/${r.message} undo=${u.ok}/${u.message}")
        }

        // S18 two restores racing: exactly one wins
        run {
            val w = newWorld("s18"); base(w)
            val p1 = w.preview(backupDoc())
            val p2 = w.preview(backupDoc())
            val a = async { w.runRestore(p1, RestoreMode.REPLACE_PLAYLISTS) }
            val b = async { w.runRestore(p2, RestoreMode.REPLACE_PLAYLISTS) }
            val ra = a.await(); val rb = b.await()
            val oneOk = (ra.ok != rb.ok)
            case("S18-two-restores-one-wins", oneOk && pl(w) == POST_RESTORE, "a=${ra.ok}/${ra.message} b=${rb.ok}/${rb.message} playlists=[${pl(w)}]")
        }

        // S19 stale preview: playlist edited after preview -> restore refuses, nothing written
        run {
            val w = newWorld("s19"); base(w)
            val p = w.preview(backupDoc())
            PlaylistStore.write(w.prefs, "工作", listOf(1L, 2L, 3L, 20L))
            val r = w.runRestore(p, RestoreMode.REPLACE_PLAYLISTS)
            case("S19-stale-preview-refuses", !r.ok && r.message.contains("预览后本地资料已变化") && pl(w).contains("工作=1,2,3,20"),
                "restore=${r.ok} msg=${r.message} playlists=[${pl(w)}]")
        }

        // S20 playlist commit failure during restore
        run {
            val w = newWorld("s20"); base(w)
            val p = w.preview(backupDoc())
            w.prefs.failCommit = true
            val r = w.runRestore(p, RestoreMode.REPLACE_PLAYLISTS)
            w.prefs.failCommit = false
            case("S20-restore-commit-fail", !r.ok && pl(w) == PRE_RESTORE && w.enrich.items.keys.toSet() == setOf(1L),
                "restore=${r.ok} msg=${r.message} playlists=[${pl(w)}]")
        }

        // S21 database fails after playlist commit -> automatic guarded rollback
        run {
            val w = newWorld("s21"); base(w)
            val p = w.preview(backupDoc())
            w.enrich.failDatabase = true
            val r = w.runRestore(p, RestoreMode.REPLACE_PLAYLISTS)
            w.enrich.beforeCas = null
            val u = w.runUndo()
            case("S21-corrections-fail-rolls-back", !r.ok && !u.ok && pl(w) == PRE_RESTORE,
                "restore=${r.ok}/${r.message} undo=${u.ok}/${u.message} playlists=[${pl(w)}]")
        }

        // S22 TOCTOU: concurrent correction edit lands between guard check and applyBackup inside undo
        run {
            val (w, _) = restoredWorld("s22")
            w.enrich.beforeCas = {
                w.enrich.items = w.enrich.items + (99L to TrackEnrichment(99L, title = "并发编辑", source = "人工", updatedAt = 9L))
            }
            val u = w.runUndo()
            w.enrich.beforeCas = null
            val state = pl(w)
            val retry = w.runUndo()
            case("S22-undo-stale-cas-refused", !u.ok && state == POST_RESTORE
                && w.enrich.items.containsKey(99L) && !retry.ok,
                "undo=${u.ok} msg=${u.message} playlists=[$state] has99=${w.enrich.items.containsKey(99L)} retry=${retry.ok}/${retry.message}")
        }

        // S23 undo playlist commit failure -> no partial corrections written
        run {
            val (w, _) = restoredWorld("s23")
            w.prefs.failCommit = true
            val u = w.runUndo()
            w.prefs.failCommit = false
            case("S23-undo-commit-fail", !u.ok && pl(w) == POST_RESTORE && w.enrich.items.keys.toSortedSet().toList() == listOf(1L, 2L),
                "undo=${u.ok} msg=${u.message} playlists=[${pl(w)}]")
        }

        // S24 old P14-style snapshot (file present, no guard, with edits after "restore") is refused
        run {
            val (w, _) = restoredWorld("s24")
            PlaylistStore.write(w.prefs, "工作", listOf(1L))
            w.undoGuard.delete()
            val u = w.runUndo()
            case("S24-legacy-snapshot-after-edit-refuses", !u.ok && pl(w).contains("工作=1"), "undo=${u.ok} msg=${u.message}")
        }

        // S25 identity function properties
        run {
            val s = "{\"x\":1}"
            val listsA = linkedMapOf("收藏" to listOf(1L, 2L), "a" to listOf(3L))
            val listsB = linkedMapOf("a" to listOf(3L), "收藏" to listOf(1L, 2L))
            val corr = mapOf(1L to TrackEnrichment(1L, title = "t", source = "人工"))
            val hA = restoreIdentity(s, listsA, corr)
            val hB = restoreIdentity(s, listsB, corr)
            val hC = restoreIdentity(s, linkedMapOf("收藏" to listOf(2L, 1L), "a" to listOf(3L)), corr)
            val hD = restoreIdentity(s, listsA, corr + (2L to TrackEnrichment(2L, title = "t2")))
            val hE = restoreIdentity(s, listsA, corr.mapValues { it.value.copy(title = "t2") })
            val hF = restoreIdentity(s + " ", listsA, corr)
            val hG = restoreIdentity(s, listsA, corr.mapValues { it.value.copy(updatedAt = 5L) })
            val hH = restoreIdentity(s, listsA, corr.mapValues { it.value.copy(confidence = 5) })
            case("S25-identity-properties", hA == hB && hA != hC && hA != hD && hA != hE && hA != hF && hA != hG && hA != hH && hA.length == 64,
                "orderInsensitive=${hA == hB} idOrder=${hA != hC} add=${hA != hD} title=${hA != hE} snap=${hA != hF} updatedAt=${hA != hG} conf=${hA != hH} len=${hA.length}")
        }

        // S26 MERGE mode normal undo (postState differs from pre; undo uses REPLACE to snapshot)
        run {
            val w = newWorld("s26"); base(w)
            val p = w.preview(backupDoc())
            val r = w.runRestore(p, RestoreMode.MERGE)
            val state = pl(w)
            val u = w.runUndo()
            val after = pl(w)
            case("S26-merge-undo", r.ok && state != PRE_RESTORE && u.ok && after == PRE_RESTORE, "restore=${r.ok} state=[$state] undo=${u.ok} after=[$after]")
        }
    }

    val outDir = if (args.isNotEmpty()) File(args[0]) else null
    if (outDir != null) {
        outDir.mkdirs()
        File(outDir, "harness-results.txt").writeText(results.joinToString("\n") + "\nSUMMARY cases=${results.size} failed=$failed\n", Charsets.UTF_8)
    }
    println("SUMMARY cases=${results.size} failed=$failed")
    if (failed > 0) kotlin.system.exitProcess(1)
}
