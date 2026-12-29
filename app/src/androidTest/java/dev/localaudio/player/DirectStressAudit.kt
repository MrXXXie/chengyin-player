package dev.localaudio.player

import android.os.Debug
import android.system.Os
import dev.usbdac.StreamEncoding
import dev.usbdac.StreamFormat
import java.io.File
import java.nio.ByteBuffer

/** Bounded fake-bus accounting. Never retains submitted audio or a history of sessions. */
internal class DirectStressAudit {
    data class Expected(val encoding: StreamEncoding, val rate: Int, val bits: Int,
                        val slot: Int, val bytes: ByteArray)

    private var expected: List<Expected>? = null
    private var item = 0
    private var offset = 0
    private var sessionsOpen = 0L
    private var sessionsClosed = 0L
    private var streamsOpen = 0L
    private var streamsClosed = 0L
    private var invalidCloses = 0L
    private var bytesWritten = 0L
    private var verifiedTracks = 0L

    @Synchronized fun expect(items: List<Expected>) {
        check(expected == null && sessionsOpen == sessionsClosed && streamsOpen == streamsClosed)
        check(items.isNotEmpty() && items.all { it.bytes.isNotEmpty() })
        expected = items
        item = 0
        offset = 0
    }

    @Synchronized fun verify() {
        val items = checkNotNull(expected)
        check(item == items.size && offset == 0) {
            "output incomplete: track=$item/${items.size} offset=$offset"
        }
        expected = null
    }

    @Synchronized fun sessionOpened() {
        check(sessionsOpen == sessionsClosed) { "overlapping fake USB sessions" }
        sessionsOpen++
    }

    @Synchronized fun sessionClosed() { sessionsClosed++ }
    @Synchronized fun streamOpened() { streamsOpen++ }
    @Synchronized fun streamClosed(drained: Boolean, flushed: Boolean) {
        streamsClosed++
        if (drained == flushed) invalidCloses++
    }

    /** Compare the actual wire bytes against the fixture, across arbitrary write boundaries. */
    @Synchronized fun write(format: StreamFormat, buffer: ByteBuffer, count: Int) {
        check(count > 0 && count <= buffer.remaining() && count % format.bytesPerFrame == 0)
        val items = expected
        if (items != null) {
            var cursor = 0
            val start = buffer.position()
            while (cursor < count) {
                check(item < items.size) { "unexpected output after track ${items.size}" }
                val e = items[item]
                check(format.encoding == e.encoding && format.sampleRate == e.rate &&
                    format.validBits == e.bits && format.subslotBytes == e.slot && format.channels == 2) {
                    "wire format at track $item: ${format.encoding}/${format.sampleRate}/${format.validBits}/${format.subslotBytes}"
                }
                val n = minOf(count - cursor, e.bytes.size - offset)
                for (i in 0 until n) check(buffer.get(start + cursor + i) == e.bytes[offset + i]) {
                    "wire mismatch at track=$item offset=${offset + i}"
                }
                cursor += n
                offset += n
                if (offset == e.bytes.size) {
                    item++
                    offset = 0
                    verifiedTracks++
                }
            }
        }
        bytesWritten += count
    }

    @Synchronized fun assertReleased() {
        check(sessionsOpen == sessionsClosed && streamsOpen == streamsClosed && invalidCloses == 0L) {
            "fake USB resources: sessions=$sessionsOpen/$sessionsClosed streams=$streamsOpen/$streamsClosed invalid=$invalidCloses"
        }
    }

    @Synchronized fun counters() =
        """"verified_tracks":$verifiedTracks,"sessions_open":$sessionsOpen,"sessions_closed":$sessionsClosed,""" +
        """"streams_open":$streamsOpen,"streams_closed":$streamsClosed,"invalid_closes":$invalidCloses,""" +
        """"bytes_written":$bytesWritten"""
}

internal data class DirectStressMemory(
    val fd: Int, val fixtureFd: Int, val threads: Int, val javaBytes: Long,
    val nativeBytes: Long, val pssKiB: Int
) {
    fun json() = """"fd":$fd,"fixture_fd":$fixtureFd,"threads":$threads,"java_bytes":$javaBytes,""" +
        """"native_bytes":$nativeBytes,"pss_kib":$pssKiB"""

    companion object {
        fun read(dir: File): DirectStressMemory {
            val descriptors = checkNotNull(File("/proc/self/fd").list())
            val prefix = dir.canonicalPath + "/"
            val fixtureFd = descriptors.count { fd ->
                // The /proc listing's own descriptor can disappear before readlink.
                runCatching { Os.readlink("/proc/self/fd/$fd").startsWith(prefix) }.getOrDefault(false)
            }
            val threads = checkNotNull(File("/proc/self/task").list()).size
            val runtime = Runtime.getRuntime()
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            return DirectStressMemory(descriptors.size, fixtureFd, threads, runtime.totalMemory() - runtime.freeMemory(),
                Debug.getNativeHeapAllocatedSize(), info.totalPss)
        }
    }
}
