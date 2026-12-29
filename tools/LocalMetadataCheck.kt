import dev.localaudio.player.data.*
import java.io.File
import java.nio.file.Files

/**
 * JVM checks for v1.3.0 local metadata helpers (no Android/network):
 * folder-name fallbacks, local cover planning, cover-cache retention.
 */
fun main() {
    fun eq(actual: Any?, expected: Any?, name: String) =
        check(actual == expected) { "$name: expected=$expected actual=$actual" }

    // ---- LocalFallbacks: stored folder -> MediaStore-style relative folder ----
    eq(LocalFallbacks.volumeStripped("primary/Download/Samples/Example5/「Example5 The Royal」」 OST/Disc 1"),
        "Download/Samples/Example5/「Example5 The Royal」」 OST/Disc 1", "strip primary/")
    eq(LocalFallbacks.volumeStripped("primary:Download/Browser/音声/[RJ300204]"),
        "Download/Browser/音声/[RJ300204]", "strip primary:")
    eq(LocalFallbacks.volumeStripped("Download/Samples/Example5"), "Download/Samples/Example5", "keep relative")
    eq(LocalFallbacks.volumeStripped("storage/emulated/0/Music/A"), "Music/A", "strip storage/emulated/0")
    eq(LocalFallbacks.volumeStripped("external/Download/Bluetooth"), "Download/Bluetooth", "strip external")

    eq(LocalFallbacks.artSearchFolders("primary/Download/Samples/Example5/「Example5 The Royal」」 OST/Disc 1"),
        listOf("Download/Samples/Example5/「Example5 The Royal」」 OST/Disc 1",
            "Download/Samples/Example5/「Example5 The Royal」」 OST"), "disc child searches parent")
    eq(LocalFallbacks.artSearchFolders("primary/Download/Samples/Example5/X/Disc 02"),
        listOf("Download/Samples/Example5/X/Disc 02", "Download/Samples/Example5/X"), "Disc 02 parent")
    eq(LocalFallbacks.artSearchFolders("primary/Download/Samples/Example5/X/CD1"),
        listOf("Download/Samples/Example5/X/CD1", "Download/Samples/Example5/X"), "CD1 parent")
    eq(LocalFallbacks.artSearchFolders("primary/Download/Browser/音声/[RJ300204]"),
        listOf("Download/Browser/音声/[RJ300204]"), "normal folder does not search parent")
    eq(LocalFallbacks.artSearchFolders(""), emptyList<String>(), "empty folder")

    // ---- album suggestion from folder leaf ----
    fun track(id: Long, folder: String, embedded: Boolean = false) = TrackEntity(
        id, "t", "a", "al", 1000, "audio/flac", 100, "f.flac", folder = folder, hasEmbeddedArt = embedded
    )
    eq(LocalFallbacks.albumFromFolder(track(1, "primary/Download/Browser/音声/[RJ300204]")), "[RJ300204]", "rj album")
    eq(LocalFallbacks.albumFromFolder(track(2, "primary/Music/CyMark127")), "CyMark127", "folder album")
    eq(LocalFallbacks.albumFromFolder(track(3, "primary/Download/Bluetooth")), null, "generic folder skipped")
    eq(LocalFallbacks.albumFromFolder(track(4, "primary/Download/Samples/Example5/X/Disc 1")), null, "disc folder skipped")
    eq(LocalFallbacks.albumFromFolder(track(5, "primary/Music")), null, "music root skipped")
    eq(LocalFallbacks.albumFromFolder(track(6, "primary/Music/Album.With.Dots")), "Album.With.Dots", "dots kept")

    // ---- local cover image names and planning ----
    eq(LocalArtworkPlan.priority("cover.jpg"), 0, "cover priority")
    eq(LocalArtworkPlan.priority("Cover.PNG"), 0, "case-insensitive Cover")
    eq(LocalArtworkPlan.priority("Folder.JPEG"), 1, "folder priority")
    eq(LocalArtworkPlan.priority("front.webp"), 2, "front priority")
    eq(LocalArtworkPlan.priority("AlbumArtLarge.jpg"), 5, "albumartlarge priority")
    eq(LocalArtworkPlan.isCoverName("P3R OST Booklet Cover.png"), false, "booklet not cover-like")
    eq(LocalArtworkPlan.isCoverName("EX5_logo3.jpg"), false, "logo not cover-like")
    eq(LocalArtworkPlan.isCoverName("cover.gif"), false, "gif ignored")
    eq(LocalArtworkPlan.isCoverName("cover.jpg.txt"), false, "double extension rejected")

    check(!LocalArtworkPlan.needsCover(hasEmbeddedArt = true, hasExistingCoverChoice = false)) { "embedded blocked" }
    check(!LocalArtworkPlan.needsCover(hasEmbeddedArt = false, hasExistingCoverChoice = true)) { "existing choice blocked" }
    check(LocalArtworkPlan.needsCover(hasEmbeddedArt = false, hasExistingCoverChoice = false)) { "blank eligible" }

    val entries = listOf(
        LocalPlanEntry(1, "primary/Download/Samples/Example5/「Example5 The Royal」」 OST/Disc 1"),
        LocalPlanEntry(2, "primary/Download/Samples/Example5/「Example5 The Royal」」 OST/Disc 1"),
        LocalPlanEntry(3, "primary/Download/Samples/Example5/「Example5 The Royal」」 OST/Disc 2"),
        LocalPlanEntry(4, "primary/Download/Browser/音声/[RJ300204]"),
        LocalPlanEntry(5, "primary/Download/Bluetooth"),
        LocalPlanEntry(6, "primary/Music/NoCover")
    )
    val images = listOf(
        LocalImage("Download/Samples/Example5/「Example5 The Royal」」 OST", "cover.jpg", "uri:royal-cover"),
        LocalImage("Download/Samples/Example5/「Example5 The Royal」」 OST", "EX5_logo3.jpg", "uri:royal-logo"),
        LocalImage("Download/Browser/音声/[RJ300204]", "cover.jpg", "uri:rj-cover"),
        LocalImage("Download/Browser/音声/[RJ300204]", "宣传图.jpg", "uri:rj-promo"),
        LocalImage("Download/Bluetooth", "cover.jpg", "uri:bt-cover"),
        LocalImage("Download/Bluetooth", "!P3R OST Booklet Cover.png", "uri:bt-booklet")
    )
    val plan = LocalArtworkPlan.plan(entries, images)
    eq(plan["uri:royal-cover"], listOf(1L, 2L, 3L), "disc1+disc2 share parent cover")
    eq(plan["uri:rj-cover"], listOf(4L), "same-folder cover")
    eq(plan["uri:bt-cover"], listOf(5L), "own-folder cover")
    eq(plan.size, 3, "no plan for folder without cover / rejected images")

    val choice = listOf(
        LocalImage("A", "cover.png", "uri:a-png"),
        LocalImage("A", "cover.jpg", "uri:a-jpg"),
        LocalImage("A", "front.jpg", "uri:a-front"),
        LocalImage("B", "Folder.JPG", "uri:b-folder")
    )
    val p2 = LocalArtworkPlan.plan(listOf(LocalPlanEntry(11, "A"), LocalPlanEntry(12, "B")), choice)
    eq(p2["uri:a-jpg"], listOf(11L), "cover priority then name tie-break")
    eq(p2["uri:b-folder"], listOf(12L), "folder accepted (case-insensitive)")

    // ---- scopedPlan: volume identity, mixed albums, album-name, Artwork subfolder fallback ----
    fun scoped(id: Long, album: String, folder: String, mime: String = "audio/flac", name: String = "01.flac") =
        TrackEntity(id, "t", "a", album, 1000, mime, 100, name, folder = folder)
    val scopedTracks = listOf(
        scoped(1, "Shared Album", "primary/Music/Shared"),
        scoped(2, "Shared Album", "sd/Music/Shared"),
        scoped(3, "Named Album", "primary/Music/Named"),
        scoped(4, "Mixed One", "primary/Music/Mixed"),
        scoped(5, "Mixed Two", "primary/Music/Mixed"),
        scoped(6, "Best Harvest SACD", "primary/Music/Best Harvest SACD", mime = "audio/x-dsd-iso", name = "Best Harvest SACD.iso"),
        scoped(7, "Art Album", "primary/Music/ArtAlbum")
    )
    val scopedImages = listOf(
        LocalImage("primary/Music/Shared", "cover.jpg", "uri:primary-shared"),
        LocalImage("primary/Music/Named", "Named Album.jpg", "uri:named-album"),
        LocalImage("primary/Music/Mixed", "cover.jpg", "uri:mixed-cover"),
        LocalImage("primary/Music/Mixed", "Mixed One.jpg", "uri:mixed-one"),
        LocalImage("primary/Music/Best Harvest SACD/Artwork", "folder.jpg", "uri:sacd-artwork"),
        LocalImage("primary/Music/ArtAlbum/Artwork", "folder.jpg", "uri:art-subfolder")
    )
    val scoped = LocalArtworkPlan.scopedPlan(scopedTracks, scopedTracks.map { it.id }.toSet(), scopedImages)
    eq(scoped["uri:primary-shared"], listOf(1L), "volume isolation: only primary track gets its cover")
    eq(scoped["uri:named-album"], listOf(3L), "album-name image in single-album folder")
    eq(scoped["uri:mixed-cover"], null, "mixed album folder rejects generic cover")
    eq(scoped["uri:mixed-one"], null, "mixed album folder does not guess by album-name image")
    eq(scoped["uri:sacd-artwork"], listOf(6L), "Artwork/folder.jpg fallback for single-album ISO")
    eq(scoped["uri:art-subfolder"], listOf(7L), "Artwork/folder.jpg fallback for single-album folder")
    val discTracks = listOf(
        scoped(8, "Disc Album", "primary/Music/Multi/CD1"),
        scoped(9, "Disc Album", "primary/Music/Multi/CD2")
    )
    val discPlan = LocalArtworkPlan.scopedPlan(
        discTracks, setOf(8L, 9L), listOf(LocalImage("primary/Music/Multi/CD2", "cover.jpg", "uri:cd2-own")))
    eq(discPlan["uri:cd2-own"], listOf(9L), "sibling disc cover stays with its own disc")
    check(LocalArtworkPlan.candidateFolder("primary/Music/A/Artwork", setOf("primary/music/a"))) { "child folder allowed" }
    check(!LocalArtworkPlan.candidateFolder("primary/Music/A/Artwork/Deep", setOf("primary/music/a"))) { "deeper folder rejected" }

    // ---- cover cache retention policy ----
    val dir = Files.createTempDirectory("cy-cache-policy").toFile()
    try {
        fun mk(name: String, ageMs: Long): File = File(dir, name).apply {
            writeBytes(ByteArray(100) { (it % 251).toByte() })
            setLastModified(System.currentTimeMillis() - ageMs)
        }
        val now = System.currentTimeMillis()
        val used = mk("1_used.img", 120_000)
        val unused = mk("2_unused.img", 120_000)
        val fresh = mk("3_fresh.img", 1_000)
        val tmpOld = mk("cover_stale.tmp", 120_000)
        val tmpFresh = mk("cover_new.tmp", 1_000)
        val other = mk("note.txt", 120_000)
        val refs = coverReferencePaths(listOf(used.absolutePath, " ", File(dir, "../../../" + used.name).path, "", "  "))
        val listed = unusedCoverFiles(dir, refs, now, 60_000).map { it.name }.sorted()
        eq(listed, listOf("2_unused.img", "cover_stale.tmp"), "unused cover files list")
        val (n, bytes) = cleanupUnusedCovers(dir, refs, now, 60_000)
        eq(n, 2, "deleted count")
        eq(bytes, 200L, "freed bytes")
        check(used.exists() && fresh.exists() && tmpFresh.exists() && other.exists()) { "protected files kept" }
        check(!unused.exists() && !tmpOld.exists()) { "unused files deleted" }
        val again = cleanupUnusedCovers(dir, refs, now, 60_000)
        eq(again, 0 to 0L, "cleanup idempotent")
    } finally {
        dir.deleteRecursively()
    }

    println("LocalMetadataCheck PASS: folder fallbacks, local cover planning, cache retention")
}
