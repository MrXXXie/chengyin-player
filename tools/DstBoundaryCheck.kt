import dev.localaudio.player.audio.SacdImage
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files

/**
 * Synthetic DST track whose first sector contains a pre-track frame-start entry
 * (time 8 < track.startFrame=10) followed by the two frames of the selected track.
 * Verifies that DstPackets skips the pre-start frame and returns frames 10 and 11
 * with only their own payload bytes (no carry-over, no double assignment).
 */
fun main() {
    val data = ByteBuffer.allocate(560 * 2048)
    fun tag(sector: Int, text: String) {
        data.position(sector * 2048)
        data.put(text.toByteArray(Charsets.US_ASCII))
    }
    fun putShort(sector: Int, off: Int, v: Int) { data.putShort(sector * 2048 + off, v.toShort()) }
    fun putInt(sector: Int, off: Int, v: Int) { data.putInt(sector * 2048 + off, v) }

    tag(510, "SACDMTOC")
    putInt(510, 64, 520)       // TWOCHTOC at 520
    putInt(510, 72, 0)         // no multi-channel area
    putShort(510, 16, 1)
    putShort(510, 18, 1)

    val area = 520
    tag(area, "TWOCHTOC")
    putShort(area, 10, 3)      // area TOC size = 3 sectors (TWOCHTOC/TRL1/TRL2)
    data.put(area * 2048 + 21, 0)  // frame format DST
    data.put(area * 2048 + 32, 2)  // stereo
    data.put(area * 2048 + 69, 1)  // one track
    putInt(area, 72, 530)      // audio start LSN
    putInt(area, 76, 530)      // audio end LSN (single sector track)

    tag(521, "SACDTRL1")
    putInt(521, 8, 530)        // track start LSN
    putInt(521, 1028, 1)       // track sector count
    tag(522, "SACDTRL2")
    data.put(522 * 2048 + 8, 0); data.put(522 * 2048 + 9, 0); data.put(522 * 2048 + 10, 10)      // start frame 10
    data.put(522 * 2048 + 1028, 0); data.put(522 * 2048 + 1029, 0); data.put(522 * 2048 + 1030, 2) // length 2

    // DST audio sector: 3 frame starts (8 pre-track, 10, 11), each frame 1 packet of 2 bytes.
    val audio = 530 * 2048
    data.put(audio, 0x6D.toByte()) // dst_encoded=1, frame_info_count=3, packet_info_count=3
    val desc = 0x9000 or 2 // frame_start=1, data_type=2 (audio), packet_length=2
    for (i in 0 until 3) putShort(530, 1 + 2 * i, desc)
    val info = 1 + 2 * 3
    for ((i, frame) in listOf(8, 10, 11).withIndex()) {
        val at = audio + info + i * 4
        data.put(at, 0); data.put(at + 1, 0); data.put(at + 2, frame.toByte()); data.put(at + 3, 0x04)
    }
    val payload = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0x10, 0x11, 0x20, 0x21)
    val dataAt = info + 4 * 3
    payload.copyInto(data.array(), audio + dataAt)

    val file = Files.createTempFile("dst-boundary", ".iso")
    try {
        Files.write(file, data.array())
        RandomAccessFile(file.toFile(), "rw").use { raf ->
            val image = SacdImage(raf.channel, 0, raf.length())
            val tracks = image.stereo()
            check(tracks.size == 1)
            val track = tracks[0]
            check(track.dst && track.startFrame == 10 && track.lengthFrames == 2)

            val reader = image.DstPackets(track)
            val first = ByteArray(8)
            check(reader.next(first) == 2 && first.take(2) == listOf(0x10.toByte(), 0x11.toByte())) {
                "pre-start frame leaked or wrong first frame: ${first.take(2)}"
            }
            check(reader.next(first) == 2 && first.take(2) == listOf(0x20.toByte(), 0x21.toByte())) {
                "wrong second frame: ${first.take(2)}"
            }
            check(runCatching { reader.next(first) }.isFailure) { "third frame must not exist" }

            check(reader.position(1) { false })
            check(reader.next(first) == 2 && first.take(2) == listOf(0x20.toByte(), 0x21.toByte())) {
                "position(1) did not consume pre-start+frame10 correctly"
            }
            check(!reader.position(2) { true }) { "cancelled position must return false" }

            println("DST pre-start skip, frame payload boundaries, position() and cancellation passed")
        }
    } finally {
        Files.deleteIfExists(file)
    }
}
