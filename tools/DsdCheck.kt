import dev.localaudio.player.audio.*
import dev.usbdac.*
import java.io.*
import java.nio.*
import java.nio.file.Files
import java.util.zip.CRC32
import kotlinx.coroutines.flow.StateFlow

private open class Sink: PcmOutput {
    val bytes=ByteArrayOutputStream()
    override fun write(buffer:ByteBuffer):Int {
        val n=buffer.remaining()
        val block = ByteArray(n)
        buffer.get(block)
        bytes.write(block)
        return n
    }
    override val writableBytes=32768
    override val playedFrames=0L
    override val latencyFrames=0L
    override val isDrained=true
    override val bitPerfect: StateFlow<BitPerfectState> get()=error("no hardware")
    override fun play() {}
    override fun pause() {}
    override fun flush() {}
    var drains = 0
    override fun drain() { drains++ }
    override fun close() {}
}

private fun nativePressure() {
    for (channels in listOf(1, 2, 3, 8)) for (word in listOf(1, 2, 4, 8)) {
        val frame = channels * word
        val sink = object : Sink() {
            var calls = 0
            var offset = false
            override fun write(buffer: ByteBuffer): Int {
                check(buffer.isDirect && buffer.remaining() % frame == 0)
                offset = offset || buffer.position() > 0
                if (++calls % 3 == 0) return 0
                buffer.limit(buffer.position() + minOf(buffer.remaining(), (1 + calls % 113) * frame))
                return super.write(buffer)
            }
        }
        val out = NativeDsdOutput(sink, channels, word)
        val input = ByteArray(200003 * channels) { (it * 17 + it / 251).toByte() }
        val buf = ByteBuffer.wrap(input)
        var steps = 0
        for (end in listOf(65431, 129933, 200003)) {
            buf.limit(end * channels)
            while (buf.hasRemaining()) {
                check(++steps < 100000)
                val pos = buf.position()
                val n = out.write(buf)
                check(n == buf.position() - pos && n % channels == 0 && buf.limit() == end * channels)
            }
            check(sink.drains == 0)
        }
        out.drain()
        while (!out.isDrained) check(++steps < 100000)
        val pad = (frame - input.size % frame) % frame
        check(sink.offset && sink.drains == 1)
        check(sink.bytes.toByteArray().contentEquals(input + ByteArray(pad) { 0x69 }))
        out.close()
    }
    // Exercise the same direct input and nonzero offsets used by the Android writer.
    val partial = object : Sink() {
        var calls = 0
        override fun write(buffer: ByteBuffer): Int {
            if (++calls == 1) buffer.limit(buffer.position() + 8)
            return super.write(buffer)
        }
    }
    val fast = NativeDsdOutput(partial, 2, 4)
    val direct = ByteBuffer.allocateDirect(40)
    val source = ByteArray(40) { (it * 13).toByte() }
    direct.put(source).flip()
    direct.position(8)
    check(fast.write(direct) == 32 && direct.position() == 40 && direct.limit() == 40)
    check(partial.bytes.size() == 8)
    fast.servicePending()
    check(partial.bytes.toByteArray().contentEquals(source.copyOfRange(8, 40)))
    fast.drain()
    check(fast.isDrained && partial.drains == 1)
    fast.close()
    val sink = object : Sink() {
        var blocked = true
        override fun write(buffer: ByteBuffer) = if (blocked) 0 else super.write(buffer)
    }
    val out = NativeDsdOutput(sink, 2, 4)
    out.write(ByteBuffer.wrap(ByteArray(65534)))
    out.drain()
    check(out.needsDrainWrite && !out.isDrained && sink.drains == 0)
    out.flush()
    check(!out.needsDrainWrite)
    sink.blocked = false
    out.write(ByteBuffer.wrap(ByteArray(8) { 42 }))
    out.drain()
    check(out.isDrained && sink.bytes.toByteArray().contentEquals(ByteArray(8) { 42 }))
    out.close()
    for (bad in 0..2) {
        var calls = 0
        val failing = NativeDsdOutput(object : Sink() {
            override fun write(buffer: ByteBuffer): Int {
                calls++
                if (bad == 0) throw DacException(DacErrorCode.INVALID_STATE, "detached")
                if (bad == 1) return 8
                buffer.get()
                return 1
            }
        }, 2, 4)
        val error = runCatching { failing.write(ByteBuffer.allocate(8)) }.exceptionOrNull()
        check(error != null && runCatching { failing.drain() }.exceptionOrNull() === error && calls == 1)
        failing.close()
    }
    println("Native pressure PASS: 16 layouts, flush, disconnect and malformed writes")
}

fun main() {
    nativePressure()
    fun chunk(tag:String, payload:ByteArray) =
        tag.toByteArray()+ByteBuffer.allocate(8).putLong(payload.size.toLong()).array()+payload
    val raw=ByteArray(16384) { i -> ((i*71+i/13) and 255).toByte() }
    val file=Files.createTempFile("LocalAudioProbe",".dsf")
    try {
        for(rate in listOf(2822400,5644800,11289600,22579200)) {
            val hz = rate / 8
            val clock = BoundaryClock(hz + 1L, 0L, hz)
            check(clock.poll(0, 0) == null)
            check(clock.poll(hz * 7L / 10, 700) == null)
            check(clock.poll(hz * 91L / 100, 910) == true)
            check(BoundaryClock(hz.toLong(), 0, hz).poll(0, 700) == false)
            val sink = Sink()
            val adapter = NativeDsdOutput(sink, 2, 4)
            val expected = ByteArrayOutputStream()
            for ((i, tail) in listOf(1,3,4).withIndex()) {
                val bytes = ByteArray((hz + tail) * 2) { 0x69 }
                if (rate == 2822400) {
                    val path = System.getenv("CY_IDLE_DIR")?.let { File(it, "idle-${i+1}.dsf") }
                    if (path != null) RandomAccessFile(path, "r").use { f ->
                        val src = parseDsf(f.channel, emptyList(), 0, f.length())
                        val out = ByteBuffer.wrap(bytes)
                        while(out.hasRemaining()) check(src.read(out,4096)>0)
                    }
                    check(CRC32().apply { update(bytes) }.value == listOf(0x458DE451L,0xF5FCDD8AL,0xF88630B9L)[i])
                }
                val part = ByteBuffer.wrap(bytes)
                while (part.hasRemaining()) check(adapter.write(part)>0)
                expected.write(bytes)
                check(sink.drains == 0 && sink.bytes.size() == expected.size() / 8 * 8)
            }
            adapter.drain()
            check(sink.drains == 1 && sink.bytes.toByteArray().contentEquals(expected.toByteArray()))
            println("SIMULATED native rate=$rate bytes=${expected.size()} drains=${sink.drains} crc=%08X".format(CRC32().apply { update(expected.toByteArray()) }.value))
            adapter.close()
            for (bitOrder in listOf(1, 8)) {
                val planar=ByteArray(raw.size) { i ->
                    val index=i/8192*8192 + i%4096*2 + (i/4096)%2
                    if (bitOrder == 8) raw[index] else (Integer.reverse(raw[index].toInt() and 255) ushr 24).toByte()
                }
                val dsf=ByteBuffer.allocate(92+raw.size).order(ByteOrder.LITTLE_ENDIAN)
                    .put("DSD ".toByteArray()).putLong(28).putLong(92L+raw.size).putLong(0)
                    .put("fmt ".toByteArray()).putLong(52).putInt(1).putInt(0).putInt(2).putInt(2)
                    .putInt(rate).putInt(bitOrder).putLong(65536).putInt(4096).putInt(0)
                    .put("data".toByteArray()).putLong(raw.size+12L).put(planar).array()
                val props="SND ".toByteArray()+chunk("FS  ",ByteBuffer.allocate(4).putInt(rate).array())+
                    chunk("CHNL",byteArrayOf(0,2)+"SLFTSRGT".toByteArray())+
                    chunk("CMPR","DSD ".toByteArray()+byteArrayOf(0,0))
                val dff=chunk("FRM8","DSD ".toByteArray()+chunk("PROP",props)+chunk("DSD ",raw))
                for ((index,data) in listOf(dsf,dff).withIndex()) {
                    Files.write(file,data)
                    RandomAccessFile(file.toFile(),"rw").use { f ->
                        fun parse(): DsdSource = if(index==0) parseDsf(f.channel,emptyList(),0,f.length())
                            else parseDff(f.channel,emptyList(),0,f.length())
                        val src=parse()
                        val out=ByteBuffer.allocate(raw.size)
                        check(src.channels==2 && src.dsdRate==rate)
                        while(out.hasRemaining()) check(src.read(out,173)>0)
                        check(out.array().contentEquals(raw))
                        check(src.seekToByteFrame(4095))
                        out.clear()
                        check(src.read(out,4)==8 && out.array().take(8)==raw.drop(8190).take(8))
                        check(!src.seekToByteFrame(8193))
                        if (index == 0) {
                            val odd = data.clone()
                            ByteBuffer.wrap(odd).order(ByteOrder.LITTLE_ENDIAN).putLong(64, 65528)
                            f.seek(0)
                            f.write(odd)
                            val tail = parse()
                            check(tail.totalByteFrames == 8191L && tail.seekToByteFrame(8190))
                            out.clear()
                            check(tail.read(out, 4) == 2 && out.get(0) == raw[16380] && out.get(1) == raw[16381])
                        }
                        f.setLength(f.length()-1)
                        check(runCatching { parse() }.isFailure)
                    }
                }
            }
        }
        for (word in listOf(1, 2, 4, 8)) {
            val sink = Sink()
            val native = NativeDsdOutput(sink, 2, word)
            val input = ByteBuffer.wrap(raw, 0, raw.size - 2)
            while (input.hasRemaining()) {
                val end = input.limit()
                input.limit(minOf(end, input.position() + 346))
                check(native.write(input) > 0)
                check(sink.bytes.size() % (2 * word) == 0)
                input.limit(end)
            }
            native.drain()
            val expected = raw.copyOf(raw.size - 2) + ByteArray(if (word == 1) 0 else 2) { 0x69 }
            check(native.isDrained && sink.bytes.toByteArray().contentEquals(expected))
            native.close()
        }
        for(slot in listOf(3,4)) {
            val sink=Sink()
            val dop=DsdDopOutput(sink,2,slot,true)
            // Deliberately end A and B on incomplete DoP words. Only C drains.
            var start = 0
            for (end in listOf(2, 8200, raw.size)) {
                val input = ByteBuffer.wrap(raw, start, end - start).slice()
                while(input.hasRemaining()) check(dop.write(input)>0)
                start = end
            }
            dop.drain()
            val output=sink.bytes.toByteArray()
            check(output.size==raw.size/2*slot)
            for(i in 0 until raw.size/4) for(c in 0..1) {
                val k=(2*i+c+1)*slot-1
                check(output[k].toInt() and 255 == if(i%2==0) 5 else 250)
                check(output[k-1]==raw[4*i+c] && output[k-2]==raw[4*i+2+c])
                if(slot==4) check(output[k-3].toInt()==0)
            }
            dop.close()
        }
        println("DSF+DFF 64/128/256/512, DSF bit orders, native adapter, seek, truncation, DoP 3/4 byte slots passed CRC=%08X".format(CRC32().apply {update(raw)}.value))
    } finally { Files.deleteIfExists(file) }
}
