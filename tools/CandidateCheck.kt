import dev.localaudio.player.audio.SacdImage
import dev.localaudio.player.data.MatchRules
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.zip.CRC32

fun main(args:Array<String>) {
    fun match(title:String="Probe",album:String="Album",ms:Long=120200L) =
        MatchRules.confident("Probe","Test","Album",120000,"  $title ", "TEST",album,ms)
    check(match())
    check(!match("Probe Live") && !match("Probe (Remastered)") && !match("Probe Studio"))
    check(!match(ms=131000) && !match(album="Other") && !MatchRules.artwork("", "Other"))
    check(!MatchRules.safe("content://track") && !MatchRules.safe("/sdcard/Music"))
    val data=ByteBuffer.allocate(540*2048)
    fun tag(i:Int,id:String){ data.position(i*2048); data.put(id.toByteArray()) }
    tag(510,"SACDMTOC")
    data.putInt(510*2048+64,520)
    tag(520,"TWOCHTOC")
    val area=520*2048
    data.putShort(area+10,2)
    data.put(area+20,4).put(area+21,2).put(area+32,2).put(area+69,2)
    data.putInt(area+72,530).putInt(area+76,539)
    tag(521,"SACDTRL1")
    val expected=ByteArray(9408) { if(it%2==0) 0x69 else 0x66 }
    for(track in 0..1) {
        val first=530+track*5
        data.putInt(521*2048+8+track*4,first)
        data.putInt(521*2048+1028+track*4,5)
        for(k in 0..4) {
            val n=if(k==4) 1408 else 2000
            data.position((first+k)*2048)
            data.put(if(k==0) 36 else 32)
            data.putShort(((if(k==0) 0x9000 else 0x1000)+n).toShort())
            if(k==0) data.position(data.position()+3)
            data.put(expected,k*2000,n)
        }
    }
    val file=Files.createTempFile("LocalAudioProbe",".iso")
    try {
        Files.write(file,data.array())
        RandomAccessFile(file.toFile(),"rw").use { f ->
            val image=SacdImage(f.channel,0,f.length())
            val tracks=image.stereo()
            check(tracks.size==2)
            for(track in tracks) {
                val audio=image.Audio(track)
                check(audio.frames==4704L)
                val out=ByteBuffer.allocate(expected.size)
                while(audio.read(out,137)>0) if(!out.hasRemaining()) break
                check(out.array().contentEquals(expected))
                check(audio.seek(999) && !audio.seek(4705))
                out.clear()
                check(audio.read(out,4)==4 && out.array().take(8)==expected.drop(1998).take(8))
            }
            f.seek(530L*2048)
            f.writeByte(37)
            check(runCatching { image.Audio(tracks.first()) }.isFailure)
            f.seek((area+21).toLong()); f.writeByte(0)
            check(runCatching { image.stereo() }.isFailure)
            f.setLength(520L*2048)
            check(runCatching { image.stereo() }.isFailure)
        }
        if(args.isNotEmpty()) Files.write(java.nio.file.Path.of(args[0]),data.array())
        println("Metadata variants, release cover, privacy, SACD subset x2, seek, truncation, DST checks passed. CRC=%08X".format(CRC32().apply{update(expected)}.value))
    } finally { Files.deleteIfExists(file) }
}
