package dev.localaudio.player

import dev.localaudio.player.data.*
import dev.localaudio.player.data.backup.*
import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class P16CatalogPropertyTest {
    @Test fun codecIsAnInverseOnValidCanonicalDocuments() {
        val random = Random(160048)
        val ids = listOf(1L, 2L, 9_007_199_254_740_992L, 9_007_199_254_740_993L, Long.MAX_VALUE)
        repeat(128) { i ->
            val order = ids.shuffled(random).take(random.nextInt(1, ids.size + 1))
            val doc = BackupDocument(createdAt = i + 1L,
                playlists = listOf(PlaylistBackup("試聴 🎧 $i", order)),
                corrections = order.map { CorrectionBackup(it, title = "同名 $i", artist = "A&B") },
                relinkMapping = mapOf(42L to order.first()))
            val text = BackupCodec.encode(doc)
            val parsed = BackupCodec.decode(text) as BackupDecodeResult.Ok
            assertEquals("seed=160048 i=$i " + parsed.warnings, doc, parsed.backup)
            assertTrue(parsed.warnings.isEmpty())
        }
    }

    @Test fun orderedRowsUseStableIdsNotInputPositions() {
        val rand = Random(160048)
        val titles = listOf("", "未知曲目", "—", "曲 02", "曲 2", "曲 20", "同名", "同名",
            "Vol 123456789012345678901", "Vol 123456789012345678902", "Ｒ２", "R2", "🎧")
        val rows = List(90) { i ->
            TrackEntity(i + 1L, titles.random(rand), titles.random(rand), titles.random(rand),
                rand.nextLong(-1, 3), "", 0, titles.random(rand), trackNumber = i % 5, addedOrder = i % 8L)
        }
        assertEquals(rows.sortedWith(compareBy<TrackEntity> { it.addedOrder }.thenBy { it.id }),
            rows.shuffled(rand).sortedWith(catalogueOrder))
        for (field in SortField.entries) for (descending in listOf(false, true)) {
            val order = LibraryOrdering(BrowseOrder(field, descending), Locale.ROOT)
            val sorted = rows.sortedWith(order.songs)
            repeat(10) { assertEquals(sorted, rows.shuffled(rand).sortedWith(order.songs)) }
            for (i in sorted.indices) for (j in i + 1 until sorted.size) {
                assertTrue("$field $descending seed=160048 pair=$i/$j", order.songs.compare(sorted[i], sorted[j]) < 0)
            }
            if (field == SortField.TITLE) {
                assertTrue(order.text("—", "曲 2") > 0)
                assertEquals(0, order.text("曲 02", "曲 2"))
                assertEquals(!descending, order.text("曲 2", "曲 20") < 0)
            }
        }
    }

    @Test fun albumKeyRequiresExactlyOneDistinctOwnerAndKeepsFirstAppearance() {
        val rng = Random(160048)
        val sample = TrackEntity(1, "same", "guest", "Album", 1, "", 0, "")
        repeat(256) { n ->
            val rows = List(1 + rng.nextInt(12)) { i ->
                sample.copy(id = i + 1L, album = listOf("ＡLBUM", "album", " ", "未知专辑").random(rng),
                    albumArtist = listOf("", "One", "ONE", "Two", "—").random(rng))
            }
            fun owner(s: String) = if (s == "—") "" else s.lowercase(Locale.ROOT)
            fun unknown(s: String) = s == " " || s == "未知专辑"
            val single = rows.filterNot { unknown(it.album) }.map { owner(it.albumArtist) }
                .filter { it.isNotEmpty() }.distinct().singleOrNull().orEmpty()
            val groups = rows.groupBy { t ->
                if (unknown(t.album)) AlbumKey.UNKNOWN else AlbumKey("album", owner(t.albumArtist).ifEmpty { single })
            }
            val index = AlbumGrouping.index(rows)
            assertEquals("seed=160048 n=$n", groups.keys.toList(), index.keys)
            for ((key, members) in groups) {
                assertEquals(members, index.members(key.encode()))
                assertEquals(members.first(), index.members(key).first())
                for (member in members) assertEquals(key, index.keyOf(member.id))
            }
        }
    }
}
