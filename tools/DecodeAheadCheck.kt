import dev.localaudio.player.audio.DecodeAhead
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

fun main() {
    var cases = 0
    // PCM/DSD byte frames including short last blocks, irregular returns and transient stalls.
    for (stride in listOf(1, 2, 3, 4, 6, 8)) {
        val total = 32771 * stride
        var pos = 0
        var calls = 0
        val closed = CountDownLatch(1)
        val pipe = DecodeAhead(Closeable { closed.countDown() }, stride, 137, 192000) { block ->
            when {
                pos == total -> -1
                ++calls % 79 == 0 -> 0
                else -> {
                    val n = minOf(total - pos, stride * (calls % 137 + 1))
                    repeat(n) { block.put((pos++ * 29).toByte()) }
                    n
                }
            }
        }
        check(pipe.awaitFirst { false })
        val result = ByteBuffer.allocate(total)
        val deadline = System.nanoTime() + 5_000_000_000L
        while (pipe.read(result) >= 0) check(System.nanoTime() < deadline)
        check(result.position() == total)
        for (i in 0 until total) check(result[i] == (i * 29).toByte())
        pipe.close()
        check(closed.await(2, TimeUnit.SECONDS))
        cases++
    }
    for (bad in listOf(-2, 1, 4)) {
        val pipe = DecodeAhead(Closeable {}, 2, 32, 44100) { it.put(1.toByte()); bad }
        val failure = runCatching { while (pipe.read(ByteBuffer.allocate(64)) >= 0) Unit }.exceptionOrNull()
        check(failure is IllegalStateException)
        pipe.close()
        cases++
    }
    val empty = DecodeAhead(Closeable {}, 2, 64, 44100) { -1 }
    check(runCatching { empty.awaitFirst { false } }.isFailure)
    empty.close()
    cases++
    val entered = CountDownLatch(1)
    val resume = CountDownLatch(1)
    val closed = CountDownLatch(1)
    val count = AtomicInteger()
    val pipe = DecodeAhead(Closeable { count.incrementAndGet(); closed.countDown() }, 2, 32, 48000) {
        entered.countDown()
        check(resume.await(2, TimeUnit.SECONDS))
        it.putShort(42)
        2
    }
    check(entered.await(2, TimeUnit.SECONDS))
    pipe.close()
    pipe.close()
    check(count.get() == 0)
    resume.countDown()
    check(closed.await(2, TimeUnit.SECONDS) && count.get() == 1)
    check(pipe.read(ByteBuffer.allocate(64)) == -1)
    val busy = CountDownLatch(4)
    val unblock = CountDownLatch(1)
    val finished = CountDownLatch(5)
    val group = List(4) {
        DecodeAhead(Closeable { finished.countDown() }, 2, 32, 48000) {
            busy.countDown()
            unblock.await(3, TimeUnit.SECONDS)
            -1
        }
    }
    check(busy.await(2, TimeUnit.SECONDS))
    var first = true
    val fifth = DecodeAhead(Closeable { finished.countDown() }, 2, 32, 48000) {
        if (first) { first = false; it.putShort(1); 2 } else -1
    }
    group.forEach { it.close() }
    unblock.countDown()
    check(fifth.awaitFirst { false })
    fifth.close()
    check(finished.await(2, TimeUnit.SECONDS))
    cases++
    println("DecodeAhead PASS: ${cases + 1} ordering, alignment, error and close cases")
}
