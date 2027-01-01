package dev.localaudio.player

import android.content.SharedPreferences
import dev.localaudio.player.data.playlist.ImportMode
import dev.localaudio.player.data.playlist.PlaylistStore
import java.lang.reflect.Proxy
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

/** In-memory preferences only; exercises the production store without Android I/O. */
class P16PlaylistStateTest {
    private class Prefs {
        private val values = linkedMapOf<String, Any>("unrelated" to 7)
        var failNextCommit = false
        val prefs: SharedPreferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getAll" -> values.toMap()
                "edit" -> editor()
                else -> error("Unexpected preferences call: ${method.name}")
            }
        } as SharedPreferences

        private fun editor(): SharedPreferences.Editor {
            val changes = linkedMapOf<String, Any?>()
            return Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java)
            ) { proxy, method, args ->
                when (method.name) {
                    "putString" -> { changes[args!![0] as String] = args[1]; proxy }
                    "remove" -> { changes[args!![0] as String] = null; proxy }
                    "commit" -> {
                        if (failNextCommit) { failNextCommit = false; false }
                        else {
                            for ((key, value) in changes) {
                                if (value == null) values.remove(key) else values[key] = value
                            }
                            true
                        }
                    }
                    else -> error("Unexpected editor call: ${method.name}")
                }
            } as SharedPreferences.Editor
        }
    }

    @Test fun editsAndConditionalUndoAgainstListModel() {
        for (seed in listOf(12, 871, 160048)) {
            val random = Random(seed)
            val store = Prefs()
            val prefs = store.prefs
            var model = emptyList<Long>()
            var undo: Pair<List<Long>, List<Long>>? = null
            assertTrue(PlaylistStore.write(prefs, "Mix", model))
            repeat(250) { step ->
                // Include IDs not exactly representable as a Double and duplicate titles by ID.
                val input = List(random.nextInt(0, 7)) {
                    9_007_199_254_740_992L + random.nextInt(0, 6)
                }
                when (random.nextInt(5)) {
                    0 -> {
                        val before = model
                        val expected = (model + input).distinct()
                        assertEquals(expected.size - model.size, PlaylistStore.saveFromQueue(prefs, "Mix", input))
                        model = expected
                        if (before != model) undo = before to model
                    }
                    1 -> {
                        val before = model
                        assertTrue(PlaylistStore.writeIfUnchanged(prefs, "Mix", input, model))
                        model = input.distinct()
                        if (before != model) undo = before to model
                    }
                    2 -> {
                        val before = model
                        val outcome = PlaylistStore.importPlanToPlaylistDetailed(prefs, "Mix", input, ImportMode.REPLACE)
                        assertTrue(outcome.ok)
                        if (input.isNotEmpty()) model = input.distinct()
                        if (before != model) undo = before to model
                    }
                    3 -> undo?.let { (before, after) ->
                        val shouldSucceed = model == after
                        assertEquals(shouldSucceed, PlaylistStore.writeIfUnchanged(prefs, "Mix", before, after))
                        if (shouldSucceed) { model = before; undo = null }
                    }
                    4 -> {
                        // Simulate a rejection BEFORE publication, not Android disk failure semantics.
                        store.failNextCommit = true
                        assertFalse(PlaylistStore.writeIfUnchanged(prefs, "Mix", input, model))
                    }
                }
                assertEquals("seed=$seed step=$step input=$input", model, PlaylistStore.readAll(prefs)["Mix"])
                assertEquals(7, prefs.all["unrelated"])
            }
        }
    }

    @Test fun twoConditionalEditsCannotBothReplaceTheSameRevision() {
        val prefs = Prefs().prefs
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(64) {
                val old = listOf(9L)
                assertTrue(PlaylistStore.write(prefs, "Mix", old))
                val gate = CyclicBarrier(2)
                val results = listOf(41L, 42L).map { id ->
                    pool.submit<Long?> {
                        gate.await(5, TimeUnit.SECONDS)
                        id.takeIf { PlaylistStore.writeIfUnchanged(prefs, "Mix", listOf(id), old) }
                    }
                }.mapNotNull { it.get(10, TimeUnit.SECONDS) }
                assertEquals(1, results.size)
                assertEquals(results, PlaylistStore.readAll(prefs)["Mix"])
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun favoritesAndStaleSnapshotsCannotBeDestructivelyReplaced() {
        val prefs = Prefs().prefs
        assertTrue(PlaylistStore.write(prefs, PlaylistStore.FAVORITES, listOf(3, 3, 4)))
        val before = PlaylistStore.readAll(prefs)
        assertFalse(PlaylistStore.importPlanToPlaylistDetailed(
            prefs, PlaylistStore.FAVORITES, listOf(5), ImportMode.REPLACE
        ).ok)
        assertFalse(PlaylistStore.remove(prefs, PlaylistStore.FAVORITES))
        assertFalse(PlaylistStore.rename(prefs, PlaylistStore.FAVORITES, "Other"))
        assertTrue(PlaylistStore.write(prefs, "Mix", listOf(8)))
        val result = PlaylistStore.applyChanges(prefs, mapOf("Mix" to listOf(9)), expected = before)
        assertFalse(result.ok)
        assertEquals(listOf(8L), PlaylistStore.readAll(prefs)["Mix"])
        assertEquals(listOf(3L, 4L), PlaylistStore.readAll(prefs)[PlaylistStore.FAVORITES])
    }

    @Test fun movingRemovingAndUndoingByIdDoesNotTouchOtherLists() {
        val prefs = Prefs().prefs
        val original = listOf(41L, 42L, 43L, 44L)
        assertTrue(PlaylistStore.write(prefs, "Mix", original))
        assertTrue(PlaylistStore.write(prefs, "Other", listOf(42L, 41L)))
        // Equal display titles are deliberately irrelevant: the selected ID owns the edit.
        val moved = listOf(43L, 41L, 42L, 44L)
        assertTrue(PlaylistStore.writeIfUnchanged(prefs, "Mix", moved, original))
        val removed = listOf(43L, 41L, 44L)
        assertTrue(PlaylistStore.writeIfUnchanged(prefs, "Mix", removed, moved))
        assertFalse(PlaylistStore.writeIfUnchanged(prefs, "Mix", original, moved))
        assertTrue(PlaylistStore.writeIfUnchanged(prefs, "Mix", moved, removed))
        assertTrue(PlaylistStore.writeIfUnchanged(prefs, "Mix", original, moved))
        assertEquals(original, PlaylistStore.readAll(prefs)["Mix"])
        assertEquals(listOf(42L, 41L), PlaylistStore.readAll(prefs)["Other"])
    }
}
