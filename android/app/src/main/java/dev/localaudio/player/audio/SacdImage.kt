package dev.localaudio.player.audio

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.io.EOFException

/** Narrow, fail-closed subset: clear 2048-byte sectors, stereo DSD64, complete track frames. */
internal class SacdImage(private val channel: FileChannel, private val base:Long, length:Long) {
    data class Track(val start:Int, val sectors:Int)
    private val block = ByteBuffer.allocate(2048)
    private val limit = length / 2048
    init {
        require(base >= 0 && length > 0 && length % 2048 == 0L && length <= channel.size()-base)
    }
    private fun sector(number:Int): ByteBuffer {
        require(number >= 0 && number < limit) { "SACD 扇区越界" }
        block.clear()
        while(block.hasRemaining()) {
            if(Thread.currentThread().isInterrupted) throw InterruptedException()
            if(channel.read(block,base+number*2048L+block.position())<=0) throw EOFException()
        }
        block.flip()
        return block
    }
    private fun tag(value:String) = value.indices.all { block.get(it).toInt()==value[it].code }
    private fun u(i:Int) = block.get(i).toInt() and 255
    fun stereo():List<Track> {
        sector(510)
        require(tag("SACDMTOC")) { "非 SACD ISO" }
        val area=block.getInt(64)
        require(area>=520)
        sector(area)
        require(tag("TWOCHTOC") && u(32)==2 && u(20)==4) { "仅支持双声道 SACD DSD64" }
        val format=u(21) and 15
        require(format==2 || format==3) { "DST 压缩或未知区域格式，不支持" }
        val count=u(69)
        val start=block.getInt(72)
        val end=block.getInt(76)
        val size=block.getShort(10).toInt() and 65535
        require(count>0 && size in 2..256 && area.toLong()+size<=start && end>=start && end<limit)
        for(i in 1 until size) {
            sector(area+i)
            if(!tag("SACDTRL1")) continue
            var previous=start.toLong()
            return List(count) { index ->
                val lsn=block.getInt(8+4*index)
                val sectors=block.getInt(1028+4*index)
                require(lsn>=previous && sectors in 1..2100000 && lsn.toLong()+sectors<=end+1L)
                previous=lsn.toLong()+sectors
                Track(lsn,sectors)
            }
        }
        error("SACD 缺少分曲表")
    }

    // The cursor validates packet bounds and frame boundaries before exposing any bytes.
    inner class Audio(val track:Track) {
        private val offsets=LongArray(track.sectors+1)
        private val payload=ByteArray(2048)
        private var pos=0L
        private var loaded=-1
        private var frame=0
        init {
            for(i in 0 until track.sectors) offsets[i+1]=offsets[i]+unpack(i,true)
            require(frame==9408 && offsets.last()>0 && offsets.last()%9408==0L) { "SACD 轨道帧不完整" }
        }
        val frames get()=offsets.last()/2
        private fun unpack(index:Int, checkFrames:Boolean):Int {
            sector(track.start+index)
            require(u(0) and 3 == 0) { "DST 或未知扇区，拒绝直通" }
            val packets=u(0) ushr 5
            val times=(u(0) ushr 2) and 7
            var at=1+packets*2+times*3
            var bytes=0
            for(p in 0 until packets) {
                val descriptor=block.getShort(1+p*2).toInt() and 65535
                val length=descriptor and 2047
                require(at+length<=2048 && length>0)
                when((descriptor ushr 11) and 7) {
                    2 -> {
                        if(checkFrames) {
                            if(descriptor and 32768!=0) {
                                require(offsets[index]+bytes==0L || frame==9408)
                                frame=0
                            } else require(frame>0)
                            frame+=length
                            require(frame<=9408)
                        } else block.array().copyInto(payload,bytes,at,at+length)
                        bytes+=length
                    }
                    3,7 -> Unit
                    else -> error("不支持的 SACD 数据包")
                }
                at+=length
            }
            require(bytes>0)
            return bytes
        }
        fun seek(byteFrame:Long):Boolean {
            if(byteFrame !in 0..frames) return false
            pos=byteFrame*2
            return true
        }
        fun read(out:ByteBuffer,n:Int):Int {
            if(pos==offsets.last()) return -1
            val wanted=minOf(n.toLong(),out.remaining()/2L,frames-pos/2).toInt()
            var left=wanted*2
            while(left>0) {
                val r=offsets.binarySearch(pos)
                val i=if(r<0) -r-2 else r
                if(loaded!=i) {
                    require(unpack(i,false).toLong()==offsets[i+1]-offsets[i])
                    loaded=i
                }
                val take=minOf(left.toLong(),offsets[i+1]-pos).toInt()
                out.put(payload,(pos-offsets[i]).toInt(),take)
                pos+=take
                left-=take
            }
            return wanted
        }
    }
}
