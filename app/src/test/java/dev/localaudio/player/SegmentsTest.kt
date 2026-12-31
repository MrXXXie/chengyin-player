package dev.localaudio.player

import dev.localaudio.player.data.CueSheetParser
import org.junit.Test

class SegmentsTest {
    @Test fun gainAndFallback() {
        check(dev.localaudio.player.data.LocalTagReader.gain("-6.00 dB") == -6f)
        check(dev.localaudio.player.data.LocalTagReader.gain("NaN") == null)
        check(dev.localaudio.player.playback.trackVolume(null,-6) in 0.501f..0.502f)
        check(dev.localaudio.player.playback.trackVolume(6f,-6) == 1f)
        check(dev.localaudio.player.playback.trackVolume(-3f,-6) in 0.707f..0.709f)
    }
    @Test fun lrc() {
        val lines = dev.localaudio.player.ui.parseEnhancedLyrics("[offset:+250]\n[00:01.25][00:03.500]abc")
        check(lines.map { it.timeMs } == listOf(1500L,3750L))
    }
    @Test fun multiFile() {
        val sheet = CueSheetParser.parse("""
            TITLE "专辑"
            FILE "one disc.flac" WAVE
              TRACK 01 AUDIO
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                INDEX 00 01:00:00
                INDEX 01 01:02:15
                INDEX 02 01:04:20
            FILE two.wav WAVE
              TRACK 03 AUDIO
                INDEX 01 00:00:75
        """.trimIndent())
        check(sheet.title == "专辑")
        check(sheet.tracks.map { it.file } == listOf("one disc.flac","one disc.flac","two.wav"))
        check(sheet.tracks[1].index00Ms == 60000L)
        check(sheet.tracks.map { it.index01Ms } == listOf(0L,62200L,-1L))
    }
}
