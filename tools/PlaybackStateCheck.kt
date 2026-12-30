import dev.localaudio.player.data.playbackstate.PlaybackMemo
import dev.localaudio.player.data.playbackstate.PlaybackModes
import dev.localaudio.player.data.playbackstate.PlaybackQueueItem
import dev.localaudio.player.data.playbackstate.PlaybackRestorePlanner
import dev.localaudio.player.data.playbackstate.PlaybackSource
import dev.localaudio.player.data.playbackstate.PlaybackStateCodec
import dev.localaudio.player.data.playbackstate.PlaybackStateStore
import dev.localaudio.player.data.playbackstate.ShuffleMemory
import dev.localaudio.player.data.store.Json
import dev.localaudio.player.data.store.JsonValue
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private var passed = 0
private var failed = 0

private fun check(name: String, condition: Boolean) {
    if (condition) {
        passed++
        println("PASS $name")
    } else {
        failed++
        println("FAIL $name")
    }
}

private fun <T> checkEq(name: String, expected: T, actual: T) {
    if (expected == actual) {
        passed++
        println("PASS $name")
    } else {
        failed++
        println("FAIL $name expected=<$expected> actual=<$actual>")
    }
}

private fun section(title: String) {
    println("== $title ==")
}

private fun runSection(name: String, block: () -> Unit) {
    try {
        block()
    } catch (e: Throwable) {
        failed++
        println("FAIL section $name threw ${e::class.simpleName}: ${e.message}")
        e.printStackTrace(System.out)
    }
}

private fun sampleQueue(): List<PlaybackQueueItem> = listOf(
    PlaybackQueueItem(1L, "file:///music/a.flac", "A", "Artist A", "Album A", 245000L),
    PlaybackQueueItem(2L, "file:///music/b.m4a", "B", "Artist B", "Album B", 180000L),
    PlaybackQueueItem(3L, "file:///music/c.mp3", "C", "Artist C", "Album C", 200000L),
)

private fun testRoundTrip() {
    section("roundtrip")
    val memo = PlaybackMemo(
        version = 1,
        source = PlaybackSource.USB,
        queue = sampleQueue(),
        index = 1,
        positionMs = 62000L,
        durationMs = 180000L,
        mode = PlaybackModes.SHUFFLE,
        shuffleHistory = listOf(3L, 1L, 2L),
        shuffleUpcoming = listOf(3L, 1L),
        wasPlaying = true,
        updatedAt = 1_700_000_000_000L,
    )
    val text = PlaybackStateCodec.encode(memo)
    val decoded = PlaybackStateCodec.decode(text)
    checkEq("roundtrip equal", memo, decoded)
    check(
        "roundtrip json contains fields",
        text.contains("\"version\":1") &&
            text.contains("\"source\":\"USB\"") &&
            text.contains("\"mode\":\"SHUFFLE\"") &&
            text.contains("\"wasPlaying\":true") &&
            text.contains("\"index\":1"),
    )
    val root = Json.parse(text) as JsonValue.Obj
    checkEq("json root has 11 fields", 11, root.fields.size)
    val text2 = PlaybackStateCodec.encode(decoded!!)
    checkEq("roundtrip stable text", text, text2)
    checkEq("roundtrip stable decode", decoded, PlaybackStateCodec.decode(text2))

    val empty = PlaybackMemo()
    checkEq("empty memo roundtrip", empty, PlaybackStateCodec.decode(PlaybackStateCodec.encode(empty)))
    checkEq("empty json defaults", empty, PlaybackStateCodec.decode("{}"))

    // 特殊字符转义往返
    val tricky = PlaybackQueueItem(
        9L,
        "file:///music/\"quote\"\\sl.flac",
        "标题\n换行\t制表",
        "Artist \u0001 ctrl",
        "专辑 😀",
        12345L,
    )
    val trickyMemo = PlaybackMemo(queue = listOf(tricky), index = 0, positionMs = 500L, durationMs = 12345L)
    checkEq("tricky strings roundtrip", trickyMemo, PlaybackStateCodec.decode(PlaybackStateCodec.encode(trickyMemo)))
}

private fun testCorruptJson() {
    section("corrupt-json")
    val bad = listOf(
        "",
        "   ",
        "{",
        "not json",
        "[]",
        "123",
        "\"text\"",
        "null",
        "true",
        "{\"queue\":[]} trailing",
        "{\"version\":1,\"version\":2}",
        "{\"queue\":[}",
        "{\"queue\":[{\"id\":1}],}",
        "\u0000",
        "{" + "\"a\":[".repeat(30) + "1" + "]".repeat(30) + "}",
    )
    for (text in bad) {
        check("corrupt -> null for <${text.take(24).replace("\n", "\\n")}>", PlaybackStateCodec.decode(text) == null)
    }
    // 非法的条目级数据被跳过而不是让整个文件失败
    val mixedQueue = """{"queue":[{"id":5,"uri":"u","title":"t","artist":"ar","album":"al","durationMs":9000},{"id":"bad"},42,{"title":"no-id"},{"id":6.5},{"id":7,"durationMs":-5},{"id":5,"title":"dup"}]}"""
    val mq = PlaybackStateCodec.decode(mixedQueue)
    checkEq(
        "mixed queue drops invalid and dedupes",
        listOf(PlaybackQueueItem(5L, "u", "t", "ar", "al", 9000L), PlaybackQueueItem(7L, durationMs = 0L)),
        mq?.queue,
    )

    // 未知字段忽略
    val withExtra = """{"version":1,"source":"USB","mode":"SHUFFLE","futureField":{"a":[1,2,3]},"queue":[{"id":7,"title":"T","extra":true}]}"""
    val extra = PlaybackStateCodec.decode(withExtra)
    check(
        "unknown fields ignored",
        extra != null && extra.source == PlaybackSource.USB && extra.mode == PlaybackModes.SHUFFLE &&
            extra.queue.size == 1 && extra.queue[0].id == 7L && extra.queue[0].title == "T",
    )

    // 字段类型错误回退默认值
    val wrongTypes = """{"version":"x","source":5,"queue":"nope","index":[],"positionMs":"10","durationMs":null,"mode":{},"shuffleHistory":[1,"2",3.5,4],"shuffleUpcoming":[{"x":1},7],"wasPlaying":"yes","updatedAt":"now"}"""
    checkEq(
        "wrong field types fall back to defaults",
        PlaybackMemo(shuffleHistory = listOf(1L, 4L), shuffleUpcoming = listOf(7L)),
        PlaybackStateCodec.decode(wrongTypes),
    )

    // 超长文本 fail-closed
    check("over max chars -> null", PlaybackStateCodec.decode(" ".repeat(PlaybackStateCodec.MAX_CHARS + 1)) == null)
}

private fun testClamping() {
    section("clamping")
    val bigQueue = (1L..20_050L).map { PlaybackQueueItem(it) }
    val bigMemo = PlaybackMemo(queue = bigQueue, index = 20_049, durationMs = 100_000L, positionMs = 50_000L)
    val capped = PlaybackStateCodec.sanitize(bigMemo)
    checkEq("queue capped to 20000", 20_000, capped.queue.size)
    checkEq("queue keeps first items", 1L to 20_000L, capped.queue.first().id to capped.queue.last().id)
    checkEq("index clamped to capped last", 19_999, capped.index)
    checkEq("index negative -> 0", 0, PlaybackStateCodec.sanitize(bigMemo.copy(index = -5)).index)
    checkEq("index huge -> last", 19_999, PlaybackStateCodec.sanitize(bigMemo.copy(index = 999_999)).index)
    val small = PlaybackMemo(queue = listOf(PlaybackQueueItem(1L), PlaybackQueueItem(2L)), index = 99)
    checkEq("index clamp small queue", 1, PlaybackStateCodec.sanitize(small).index)

    // history 上限 + keep-last 去重
    val history = (1L..6000L).toList() + listOf(10L, 20L)
    val hs = PlaybackStateCodec.sanitize(PlaybackMemo(shuffleHistory = history))
    checkEq("history capped to 5000", 5_000, hs.shuffleHistory.size)
    checkEq(
        "history keeps most recent 5000",
        (1003L..6000L).toList() + listOf(10L, 20L),
        hs.shuffleHistory,
    )
    checkEq(
        "history dedupe keep last occurrence",
        listOf(2L, 1L, 3L),
        PlaybackStateCodec.sanitize(PlaybackMemo(shuffleHistory = listOf(1L, 2L, 1L, 3L))).shuffleHistory,
    )

    // upcoming 上限 + keep-first 去重
    val upcoming = (1L..6000L).toList() + listOf(1L)
    val us = PlaybackStateCodec.sanitize(PlaybackMemo(shuffleUpcoming = upcoming))
    checkEq("upcoming capped to 5000", 5_000, us.shuffleUpcoming.size)
    checkEq("upcoming keeps first 5000", 1L to 5000L, us.shuffleUpcoming.first() to us.shuffleUpcoming.last())
    checkEq(
        "upcoming dedupe keep first occurrence",
        listOf(1L, 2L, 3L),
        PlaybackStateCodec.sanitize(PlaybackMemo(shuffleUpcoming = listOf(1L, 2L, 1L, 3L, 2L))).shuffleUpcoming,
    )

    // position 钳制与结尾保护
    val base = PlaybackMemo(
        queue = listOf(PlaybackQueueItem(1L, durationMs = 300_000L)),
        index = 0,
        durationMs = 300_000L,
        positionMs = 60_000L,
    )
    checkEq("position normal kept", 60_000L, PlaybackStateCodec.sanitize(base).positionMs)
    checkEq("position negative -> 0", 0L, PlaybackStateCodec.sanitize(base.copy(positionMs = -100L)).positionMs)
    checkEq("position beyond duration -> 0", 0L, PlaybackStateCodec.sanitize(base.copy(positionMs = 999_999L)).positionMs)
    checkEq("position at end guard boundary -> 0", 0L, PlaybackStateCodec.sanitize(base.copy(positionMs = 298_500L)).positionMs)
    checkEq("position just before end guard kept", 298_499L, PlaybackStateCodec.sanitize(base.copy(positionMs = 298_499L)).positionMs)
    checkEq("duration 0 -> position 0", 0L, PlaybackStateCodec.sanitize(base.copy(durationMs = 0L, positionMs = 5000L)).positionMs)
    val negativeDuration = PlaybackStateCodec.sanitize(base.copy(durationMs = -1000L, positionMs = 5000L))
    checkEq("negative duration & position -> 0", 0L to 0L, negativeDuration.durationMs to negativeDuration.positionMs)
    checkEq("short track (<1500ms) end guard -> 0", 0L, PlaybackStateCodec.sanitize(base.copy(durationMs = 1000L, positionMs = 1L)).positionMs)

    // 模式与来源规范化
    for ((raw, expected) in listOf(
        "ORDER" to "ORDER",
        "all" to "ALL",
        "One" to "ONE",
        "shuffle" to "SHUFFLE",
        " shuffle " to "SHUFFLE",
        "RANDOM" to "ORDER",
        "" to "ORDER",
        "loop" to "ORDER",
    )) {
        checkEq("mode normalize '$raw'", expected, PlaybackModes.normalize(raw))
    }
    checkEq("mode normalize null", "ORDER", PlaybackModes.normalize(null))
    check("mode isValid", PlaybackModes.isValid("shuffle") && !PlaybackModes.isValid("random") && !PlaybackModes.isValid(null))

    checkEq("source lower usb", PlaybackSource.USB, PlaybackSource.parse("usb"))
    checkEq("source padded Usb", PlaybackSource.USB, PlaybackSource.parse(" Usb "))
    checkEq("source system", PlaybackSource.SYSTEM, PlaybackSource.parse("system"))
    checkEq("source unknown", PlaybackSource.SYSTEM, PlaybackSource.parse("bluetooth"))
    checkEq("source null", PlaybackSource.SYSTEM, PlaybackSource.parse(null))
    checkEq("source empty", PlaybackSource.SYSTEM, PlaybackSource.parse(""))

    // JSON 解码时的越界/未知值
    val json = """{"version":0,"source":"Usb","queue":[{"id":1},{"id":2,"durationMs":-5}],"index":-9,"positionMs":-20,"durationMs":10000,"mode":"random","shuffleHistory":[1,1,2],"shuffleUpcoming":[2,2,1],"wasPlaying":true,"updatedAt":-5}"""
    val m = PlaybackStateCodec.decode(json)!!
    checkEq("decode clamps index", 0, m.index)
    checkEq("decode clamps position", 0L, m.positionMs)
    checkEq("decode normalizes mode", "ORDER", m.mode)
    checkEq("decode normalizes source", PlaybackSource.USB, m.source)
    checkEq("decode version fallback", 1, m.version)
    checkEq("decode history dedupe", listOf(1L, 2L), m.shuffleHistory)
    checkEq("decode upcoming dedupe", listOf(2L, 1L), m.shuffleUpcoming)
    checkEq("decode updatedAt clamp", 0L, m.updatedAt)
    checkEq("decode item negative duration -> 0", 0L, m.queue[1].durationMs)
    check("decode wasPlaying", m.wasPlaying)
    checkEq("decode version preserved when valid", 3, PlaybackStateCodec.decode("""{"version":3}""")?.version)
}

private fun testKnownIds() {
    section("known-ids")
    val queue = (1L..5L).map { PlaybackQueueItem(it, title = "T$it", durationMs = 100_000L) }
    val base = PlaybackMemo(queue = queue, index = 2, durationMs = 100_000L, positionMs = 40_000L)

    // knownIds 为 null 不改变任何内容
    checkEq("knownIds null keeps memo", base, PlaybackStateCodec.sanitize(base, null))

    // 移除当前项之前的曲目：当前项仍存在，索引重映射、进度保留
    val before = PlaybackStateCodec.sanitize(base, setOf(2L, 3L, 4L, 5L))
    checkEq("filter before current ids", listOf(2L, 3L, 4L, 5L), before.queue.map { it.id })
    checkEq("filter before current index", 1, before.index)
    checkEq("filter before current position kept", 40_000L, before.positionMs)

    // 移除当前项之后的曲目
    val after = PlaybackStateCodec.sanitize(base, setOf(1L, 2L, 3L))
    checkEq("filter after current ids", listOf(1L, 2L, 3L), after.queue.map { it.id })
    checkEq("filter after current index", 2, after.index)
    checkEq("filter after current position kept", 40_000L, after.positionMs)

    // 当前曲目在中间失效：[1,2,4,5]，最近候选为 2(旧1) 与 4(旧3)，等距优先后一项 -> id4(index 2)，进度归零
    val mid = PlaybackStateCodec.sanitize(base, setOf(1L, 2L, 4L, 5L))
    checkEq("filter current removed queue", listOf(1L, 2L, 4L, 5L), mid.queue.map { it.id })
    checkEq("filter current removed nearest prefers next", 2, mid.index)
    checkEq("filter current removed -> position 0", 0L, mid.positionMs)

    // 当前项是队首且失效：回退到后一项
    val head = PlaybackStateCodec.sanitize(base.copy(index = 0), setOf(2L, 3L, 4L, 5L))
    checkEq("filter head removed fallback next", 0, head.index)
    checkEq("filter head removed fallback id", 2L, head.queue[head.index].id)

    // 当前项是队尾且失效：回退到前一项
    val tail = PlaybackStateCodec.sanitize(base.copy(index = 4), setOf(1L, 2L, 3L))
    checkEq("filter tail removed fallback previous", 2, tail.index)
    checkEq("filter tail removed fallback id", 3L, tail.queue[tail.index].id)

    // 全部失效：空队列、索引 0、进度 0
    val none = PlaybackStateCodec.sanitize(base, emptySet())
    checkEq("all missing queue empty", emptyList<PlaybackQueueItem>(), none.queue)
    checkEq("all missing index 0", 0, none.index)
    checkEq("all missing position 0", 0L, none.positionMs)

    // 队内重复 id：只保留首次出现；当前项指向重复项时映射到保留项并保留进度
    val dupQueue = listOf(PlaybackQueueItem(1L), PlaybackQueueItem(2L), PlaybackQueueItem(1L))
    val dup = PlaybackStateCodec.sanitize(PlaybackMemo(queue = dupQueue, index = 2, durationMs = 100_000L, positionMs = 30_000L))
    checkEq("dup queue keeps first occurrence", listOf(1L, 2L), dup.queue.map { it.id })
    checkEq("dup current maps to kept item", 0, dup.index)
    checkEq("dup current position kept", 30_000L, dup.positionMs)
}

private fun testStore(root: File) {
    section("store")
    val dir = File(root, "store").apply { mkdirs() }
    val file = File(dir, "playback-memo.json")
    val store = PlaybackStateStore(file)
    check("load missing -> null", store.load() == null)
    check("quarantine missing -> null", store.quarantineCorrupt() == null)

    val memo = PlaybackMemo(
        source = PlaybackSource.USB,
        queue = listOf(
            PlaybackQueueItem(1L, "u1", "t1", "a1", "al1", 30_000L),
            PlaybackQueueItem(2L, "u2", "t2", "a2", "al2", 40_000L),
        ),
        index = 1,
        positionMs = 12_345L,
        durationMs = 40_000L,
        mode = "SHUFFLE",
        shuffleHistory = listOf(1L, 2L),
        shuffleUpcoming = listOf(1L),
        wasPlaying = true,
        updatedAt = 123_456_789L,
    )
    store.save(memo)
    check("save creates file", file.isFile && file.length() > 0)
    check("save leaves no tmp file", !File(dir, "${file.name}.tmp").exists())
    checkEq("load equals saved", memo, store.load())
    checkEq("saved file equals encoded", PlaybackStateCodec.encode(memo), file.readText(StandardCharsets.UTF_8))

    // 原子覆盖
    val memo2 = memo.copy(index = 0, positionMs = 100L, wasPlaying = false)
    store.save(memo2)
    checkEq("overwrite load equals new memo", memo2, store.load())
    checkEq("overwrite file equals encoded", PlaybackStateCodec.encode(memo2), file.readText(StandardCharsets.UTF_8))
    check("overwrite leaves no tmp file", !File(dir, "${file.name}.tmp").exists())

    // save 前 sanitize
    store.save(memo.copy(positionMs = 39_999L, durationMs = 40_000L, mode = "weird", index = 99))
    val loaded = store.load()!!
    checkEq("USB save retains last playable millisecond", 39_999L, loaded.positionMs)
    checkEq("save sanitizes mode", "ORDER", loaded.mode)
    checkEq("save sanitizes index", 1, loaded.index)

    // 损坏 JSON：load 返回 null，原文件被隔离改名
    file.writeText("{bad json", StandardCharsets.UTF_8)
    check("corrupt load -> null", store.load() == null)
    check("corrupt original file renamed away", !file.exists())
    val corrupt1 = File(dir, "${file.name}.corrupt")
    check("corrupt quarantined file exists", corrupt1.isFile)
    checkEq("corrupt content preserved", "{bad json", corrupt1.readText(StandardCharsets.UTF_8))
    check("load after quarantine -> null", store.load() == null)

    // 第二次损坏使用不冲突的名字 .corrupt-1
    file.writeText("also bad", StandardCharsets.UTF_8)
    check("second corrupt load -> null", store.load() == null)
    val corrupt2 = File(dir, "${file.name}.corrupt-1")
    check("second corrupt quarantined uniquely", corrupt2.isFile && corrupt2.readText(StandardCharsets.UTF_8) == "also bad")

    // 合法 JSON 但非对象 -> decode null -> 隔离
    file.writeText("[]", StandardCharsets.UTF_8)
    check("non-object json load -> null", store.load() == null)
    val corrupt3 = File(dir, "${file.name}.corrupt-2")
    check("non-object json quarantined", !file.exists() && corrupt3.isFile && corrupt3.readText(StandardCharsets.UTF_8) == "[]")

    // 手动隔离
    file.writeText("manual", StandardCharsets.UTF_8)
    val q = store.quarantineCorrupt()
    check(
        "quarantineCorrupt direct returns renamed file",
        q != null && q.name == "${file.name}.corrupt-3" && q.isFile &&
            q.readText(StandardCharsets.UTF_8) == "manual" && !file.exists(),
    )

    // 超限文件 -> 隔离
    val big = File(dir, "big.json")
    big.writeText("x".repeat(16 * 1024 * 1024 + 10), StandardCharsets.UTF_8)
    val bigStore = PlaybackStateStore(big)
    check("oversized load -> null", bigStore.load() == null)
    val bigCorrupt = File(dir, "big.json.corrupt")
    check("oversized file quarantined", !big.exists() && bigCorrupt.isFile)
    bigCorrupt.delete()

    // clear
    store.save(memo)
    check("saved before clear", file.isFile)
    store.clear()
    check("clear removes file", !file.exists())
    check("load after clear -> null", store.load() == null)
    store.clear()
    check("clear twice safe", !file.exists())

    // 并发 save/load 不抛异常、结果始终可解析
    val concurrentFile = File(dir, "concurrent.json")
    val cstore = PlaybackStateStore(concurrentFile)
    val errors = ConcurrentLinkedQueue<Throwable>()
    val latch = CountDownLatch(4)
    val pool = Executors.newFixedThreadPool(4)
    try {
        for (t in 0 until 4) {
            pool.execute {
                try {
                    repeat(25) { i ->
                        if (t % 2 == 0) {
                            cstore.save(
                                memo.copy(
                                    index = 0,
                                    positionMs = 1000L + i,
                                    durationMs = 40_000L,
                                    updatedAt = i.toLong(),
                                ),
                            )
                        } else {
                            val loadedNow = cstore.load()
                            if (loadedNow != null && loadedNow.queue.size != 2) {
                                throw IllegalStateException("unexpected queue size ${loadedNow.queue.size}")
                            }
                        }
                    }
                } catch (e: Throwable) {
                    errors.add(e)
                } finally {
                    latch.countDown()
                }
            }
        }
        check("concurrent threads finished", latch.await(30, TimeUnit.SECONDS))
    } finally {
        pool.shutdownNow()
    }
    check("concurrent save/load no errors", errors.isEmpty())
    val finalConcurrent = cstore.load()
    check(
        "concurrent final load valid",
        finalConcurrent != null && finalConcurrent.index == 0 && finalConcurrent.queue.size == 2 &&
            finalConcurrent.positionMs in 1000L..1024L,
    )
}

private fun testShuffleMemory() {
    section("shuffle-memory")
    checkEq("record empty -> [played]", listOf(5L), ShuffleMemory.record(emptyList(), 5L))
    checkEq("record moves replayed to end", listOf(1L, 3L, 2L), ShuffleMemory.record(listOf(1L, 2L, 3L), 2L))
    checkEq("record appends new", listOf(1L, 2L, 3L), ShuffleMemory.record(listOf(1L, 2L), 3L))
    checkEq("record dedupes existing keep last", listOf(2L, 1L, 3L), ShuffleMemory.record(listOf(1L, 2L, 1L, 3L), 3L))
    checkEq("record limit keeps most recent", listOf(2L, 3L), ShuffleMemory.record(listOf(1L, 2L), 3L, limit = 2))
    checkEq("record limit 1", listOf(3L), ShuffleMemory.record(listOf(1L, 2L), 3L, limit = 1))
    checkEq("record limit 0", emptyList<Long>(), ShuffleMemory.record(listOf(1L, 2L), 3L, limit = 0))
    checkEq("record negative limit", emptyList<Long>(), ShuffleMemory.record(listOf(1L, 2L), 3L, limit = -1))
    checkEq("record within limit keeps order", listOf(1L, 2L, 3L), ShuffleMemory.record(listOf(1L, 2L), 3L, limit = 10))
    // record 后接 upcoming 的典型流程
    var history = emptyList<Long>()
    for (id in listOf(2L, 3L, 1L, 2L)) history = ShuffleMemory.record(history, id, limit = 3)
    checkEq("record sequence result", listOf(3L, 1L, 2L), history)

    checkEq("upcoming filters history keeps candidate order", listOf(2L, 4L), ShuffleMemory.upcoming(listOf(1L, 3L), listOf(1L, 2L, 3L, 4L)))
    checkEq("upcoming dedupes candidates keep first", listOf(2L, 4L), ShuffleMemory.upcoming(emptyList(), listOf(2L, 4L, 2L, 4L)))
    checkEq("upcoming all seen -> empty", emptyList<Long>(), ShuffleMemory.upcoming(listOf(1L, 2L), listOf(1L, 2L)))
    checkEq("upcoming limit", listOf(2L), ShuffleMemory.upcoming(listOf(1L), listOf(1L, 2L, 3L), limit = 1))
    checkEq("upcoming limit 0", emptyList<Long>(), ShuffleMemory.upcoming(emptyList(), listOf(1L, 2L), limit = 0))
    checkEq("upcoming empty candidates", emptyList<Long>(), ShuffleMemory.upcoming(listOf(1L), emptyList()))
    checkEq("upcoming handles duplicate history", listOf(2L), ShuffleMemory.upcoming(listOf(1L, 1L), listOf(1L, 2L)))

    checkEq("orderIndex found", 1, ShuffleMemory.orderIndex(listOf(1L, 2L, 3L), 2L))
    checkEq("orderIndex first", 0, ShuffleMemory.orderIndex(listOf(1L, 2L, 3L), 1L))
    checkEq("orderIndex missing -> -1", -1, ShuffleMemory.orderIndex(listOf(1L, 2L, 3L), 9L))
    checkEq("orderIndex empty -> -1", -1, ShuffleMemory.orderIndex(emptyList(), 1L))
    checkEq("orderIndex duplicate takes last", 2, ShuffleMemory.orderIndex(listOf(1L, 2L, 1L), 1L))
}

private fun testPlanner() {
    section("restore-planner")
    val queued = listOf(
        PlaybackQueueItem(1L, "old1", "Old A", "Artist", "Album", 100_000L),
        PlaybackQueueItem(2L, "old2", "Old B", "Artist", "Album", 120_000L),
        PlaybackQueueItem(3L, "old3", "Old C", "Artist", "Album", 90_000L),
    )
    val memo = PlaybackMemo(
        source = PlaybackSource.SYSTEM,
        queue = queued,
        index = 1,
        positionMs = 30_000L,
        durationMs = 120_000L,
        mode = "SHUFFLE",
        shuffleHistory = listOf(3L, 1L),
        shuffleUpcoming = listOf(3L, 2L),
        wasPlaying = true,
        updatedAt = 42L,
    )

    check("plan null memo -> null", PlaybackRestorePlanner.plan(null, emptyMap()) == null)
    check("plan empty queue -> null", PlaybackRestorePlanner.plan(PlaybackMemo(), mapOf(1L to queued[0])) == null)
    check("plan available empty -> null", PlaybackRestorePlanner.plan(memo, emptyMap()) == null)

    // 当前曲目缺失（中间）：回退到最近候选，等距优先后一项 -> id3，进度归零，时长取回退项
    val missingCurrent = mapOf(
        1L to queued[0].copy(title = "New A", uri = "new1"),
        3L to queued[2].copy(title = "New C", uri = "new3"),
    )
    val plan = PlaybackRestorePlanner.plan(memo, missingCurrent)
    check("plan non-null with fallback", plan != null)
    if (plan != null) {
        checkEq("plan items only available in order", listOf(1L, 3L), plan.items.map { it.id })
        checkEq(
            "plan uses resolved metadata",
            listOf("new1", "New A", "new3", "New C"),
            listOf(plan.items[0].uri, plan.items[0].title, plan.items[1].uri, plan.items[1].title),
        )
        checkEq("plan missing ids in queue order", listOf(2L), plan.missingIds)
        checkEq("plan fallback nearest prefers next", 1, plan.index)
        checkEq("plan fallback item id", 3L, plan.items[plan.index].id)
        checkEq("plan fallback position 0", 0L, plan.positionMs)
        checkEq("plan fallback duration from item", 90_000L, plan.memo.durationMs)
        checkEq("plan memo sync queue", plan.items, plan.memo.queue)
        checkEq("plan memo sync index", plan.index, plan.memo.index)
        checkEq("plan memo sync position", plan.positionMs, plan.memo.positionMs)
        checkEq("plan memo preserves mode", "SHUFFLE", plan.memo.mode)
        checkEq("plan memo preserves history", listOf(3L, 1L), plan.memo.shuffleHistory)
        checkEq("plan memo preserves upcoming", listOf(3L, 2L), plan.memo.shuffleUpcoming)
        checkEq("plan memo preserves wasPlaying", true, plan.memo.wasPlaying)
        checkEq("plan memo preserves source", PlaybackSource.SYSTEM, plan.memo.source)
        checkEq("plan memo preserves updatedAt", 42L, plan.memo.updatedAt)
    }

    val fallback = PlaybackRestorePlanner.plan(memo.copy(source = PlaybackSource.USB),
        mapOf(3L to queued[2].copy(durationMs = 0)))!!
    checkEq("USB fallback never borrows missing track duration", 0L, fallback.memo.durationMs)
    checkEq("USB fallback never borrows missing track position", 0L, fallback.positionMs)

    // 全部可解析：当前项保留，进度保留，元数据刷新
    val availableAll = mapOf(
        1L to queued[0],
        2L to queued[1].copy(title = "New B", uri = "new2", durationMs = 120_000L),
        3L to queued[2],
    )
    val full = PlaybackRestorePlanner.plan(memo, availableAll)!!
    checkEq("plan full items", listOf(1L, 2L, 3L), full.items.map { it.id })
    checkEq("plan full index", 1, full.index)
    checkEq("plan full position kept", 30_000L, full.positionMs)
    checkEq("plan full missing empty", emptyList<Long>(), full.missingIds)
    checkEq("plan full resolved metadata", "New B" to "new2", full.items[1].title to full.items[1].uri)
    checkEq("plan full memo duration refreshed", 120_000L, full.memo.durationMs)

    // 可解析项时长为 0 时回退到记忆时长
    val zeroDuration = mapOf(
        1L to queued[0],
        2L to queued[1].copy(durationMs = 0L),
        3L to queued[2],
    )
    val zeroPlan = PlaybackRestorePlanner.plan(memo, zeroDuration)!!
    checkEq("plan duration falls back to memo", 120_000L, zeroPlan.memo.durationMs)
    checkEq("plan position kept with memo duration", 30_000L, zeroPlan.positionMs)

    // 结尾保护与按最新时长重新钳制
    val nearEnd = PlaybackRestorePlanner.plan(memo.copy(positionMs = 119_000L), availableAll)!!
    checkEq("plan end guard position 0", 0L, nearEnd.positionMs)
    val shortResolved = mapOf(
        1L to queued[0],
        2L to queued[1].copy(durationMs = 31_000L),
        3L to queued[2],
    )
    val shortPlan = PlaybackRestorePlanner.plan(memo, shortResolved)!!
    checkEq("plan shortened duration end guard", 0L, shortPlan.positionMs)
    val resolved80k = mapOf(
        1L to queued[0],
        2L to queued[1].copy(durationMs = 80_000L),
        3L to queued[2],
    )
    val keptPlan = PlaybackRestorePlanner.plan(memo.copy(positionMs = 70_000L), resolved80k)!!
    checkEq("plan resolved duration keeps early position", 70_000L, keptPlan.positionMs)
    checkEq("plan duration uses resolved 80k", 80_000L, keptPlan.memo.durationMs)
    val clampPlan = PlaybackRestorePlanner.plan(memo.copy(positionMs = 79_900L), resolved80k)!!
    checkEq("plan position clamped then end guard", 0L, clampPlan.positionMs)

    // 队首失效 -> 后一项；队尾失效 -> 前一项
    val headPlan = PlaybackRestorePlanner.plan(memo.copy(index = 0), mapOf(2L to queued[1], 3L to queued[2]))!!
    checkEq("plan head fallback next index", 0, headPlan.index)
    checkEq("plan head fallback item id", 2L, headPlan.items[headPlan.index].id)
    checkEq("plan head missing", listOf(1L), headPlan.missingIds)
    checkEq("plan head fallback position 0", 0L, headPlan.positionMs)
    val tailPlan = PlaybackRestorePlanner.plan(memo.copy(index = 2), mapOf(1L to queued[0], 2L to queued[1]))!!
    checkEq("plan tail fallback previous index", 1, tailPlan.index)
    checkEq("plan tail fallback item id", 2L, tailPlan.items[tailPlan.index].id)
    checkEq("plan tail missing", listOf(3L), tailPlan.missingIds)

    // 只有当前项可解析：队列缩成一项，进度保留
    val onlyCurrent = PlaybackRestorePlanner.plan(memo, mapOf(2L to queued[1]))!!
    checkEq("plan only current items", listOf(2L), onlyCurrent.items.map { it.id })
    checkEq("plan only current index 0", 0, onlyCurrent.index)
    checkEq("plan only current missing", listOf(1L, 3L), onlyCurrent.missingIds)
    checkEq("plan only current position kept", 30_000L, onlyCurrent.positionMs)

    // 越界 index 先经 sanitize 修正
    val badIndex = PlaybackRestorePlanner.plan(memo.copy(index = 99), availableAll)!!
    checkEq("plan sanitizes out-of-range index", 2, badIndex.index)
    checkEq("plan position kept for sanitized current", 30_000L, badIndex.positionMs)
    checkEq("plan duration from sanitized current item", 90_000L, badIndex.memo.durationMs)

    // 缺失项顺序与队列一致
    val multiMissing = PlaybackRestorePlanner.plan(memo, mapOf(2L to queued[1], 3L to queued[2]))!!
    checkEq("plan missing multi order", listOf(1L), multiMissing.missingIds)
    checkEq("plan multi index remapped", 0, multiMissing.index)
    checkEq("plan multi position kept", 30_000L, multiMissing.positionMs)
}

private fun testSourceAudit() {
    section("source-audit")
    val dir = File("app/src/main/java/dev/localaudio/player/data/playbackstate")
    if (!dir.isDirectory) {
        println("SKIP source audit (playbackstate dir not found from cwd=${File(".").absolutePath})")
        return
    }
    val files = dir.listFiles { f -> f.extension == "kt" }?.sortedBy { it.name } ?: emptyList()
    checkEq("source audit sees 4 files", 4, files.size)
    val forbidden = listOf("android.", "UsbDirectPlayer", "MediaController", "ExoPlayer", "MediaPlayer", "import dev.localaudio.player.playback")
    for (f in files) {
        val src = f.readText(StandardCharsets.UTF_8)
        val hits = forbidden.filter { src.contains(it) }
        check("source ${f.name} has no android/playback dependency $hits", hits.isEmpty())
    }
}

fun main() {
    val root = Files.createTempDirectory("playback-state-check").toFile()
    println("workdir=${root.absolutePath}")
    try {
        runSection("roundtrip") { testRoundTrip() }
        runSection("corrupt-json") { testCorruptJson() }
        runSection("clamping") { testClamping() }
        runSection("known-ids") { testKnownIds() }
        runSection("store") { testStore(root) }
        runSection("shuffle-memory") { testShuffleMemory() }
        runSection("restore-planner") { testPlanner() }
        runSection("source-audit") { testSourceAudit() }
    } finally {
        root.deleteRecursively()
    }
    println("SUMMARY passed=$passed failed=$failed")
    if (failed > 0) {
        println("RESULT FAIL")
        kotlin.system.exitProcess(1)
    } else {
        println("RESULT OK")
    }
}
