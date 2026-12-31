import dev.localaudio.player.data.*
import java.util.Locale
import kotlin.system.measureTimeMillis

fun main() {
    fun song(id:Int, title:String, disc:Int=0, track:Int=0) =
        TrackEntity(id.toLong(),title,"","",0,"audio/flac",123,"$title.flac",discNumber=disc,trackNumber=track)
    val rows=listOf(song(10,"Track 10",1,10),song(2,"Track 2",1,2),song(4,"Track 2",2,1),
        song(6,"Track 20",1),song(9,"",0,1))
    fun ids(field:SortField,desc:Boolean=false,items:List<TrackEntity> = rows): List<Int> {
        val order=BrowseOrder(field,desc)
        check(BrowseOrder.read(order.encode(),SortField.TITLE)==order)
        return items.sortedWith(LibraryOrdering(order,Locale.CHINA).songs).map { it.id.toInt() }
    }
    check(ids(SortField.TITLE)==listOf(2,4,10,6,9))
    check(ids(SortField.TITLE,true)==listOf(6,10,2,4,9))
    check(ids(SortField.NUMBER)==listOf(2,10,6,4,9))
    check(ids(SortField.NUMBER,true)==listOf(4,10,2,6,9))
    val before=listOf(10L,99L,6L,4L,2L)
    check(orderedIds(before,rows,BrowseOrder(SortField.TITLE))==listOf(2L,99L,4L,10L,6L))
    check(orderedIds(before,rows,BrowseOrder(SortField.NUMBER,true))==listOf(4L,99L,10L,2L,6L))
    check(orderedIds(emptyList(),rows,BrowseOrder(SortField.FILE)).isEmpty())
    val entry=song(6,"新曲\n#EXTINF:fake").copy(artist="歌手",durationMs=41000)
    val text=playlistText(listOf(entry to "content://media/6"))
    check(text=="#EXTM3U\n#EXTINF:41,歌手 - 新曲 #EXTINF:fake\ncontent://media/6\n")
    check(runCatching { playlistText(listOf(entry to "content://media/6\nother")) }.isFailure)
    println("Playlist reference slots, explicit sorting and M3U8 escaping passed")
    val names=listOf(song(1,"张"),song(2,"安"),song(3,"林"))
    check(ids(SortField.TITLE,items=names)==listOf(2,3,1))
    for(desc in listOf(true,false)) {
        for(field in listOf(SortField.ARTIST,SortField.ALBUM,SortField.LENGTH,SortField.YEAR)){
            val filled=rows.last().copy(artist="歌手",album="夜",durationMs=77,year=2025)
            check(ids(field,desc,rows.take(2)+filled).first()==9)
        }
    }
    check(ids(SortField.FILE,items=emptyList()).isEmpty())
    val natural = NaturalText(Locale.CHINA)
    check(natural.compare("  Ｔｒａｃｋ　０２  ", "Track 2") == 0)
    check(natural.compare("曲目000.０９", "曲目0.10") < 0)
    check(natural.compare("000", "0") == 0 && natural.compare("0", "A") < 0)
    check(natural.compare("cd 99 track 1", "cd 100 track 0") < 0)
    check(natural.compare("A" + "9".repeat(80), "A1" + "0".repeat(80)) < 0)
    check(natural.compare("x-12-004", "x-12-4") == 0)
    check(natural.compare("第９辑 Track 099", "第９辑 Track 100") < 0)
    check(natural.compare("曲 ０001", "曲 ０1") == 0)
    check(natural.compare("title9", "title1z") > 0)
    check(natural.compare("title9", "title9z") < 0)
    check(natural.compare("", "1") < 0)
    // Equal-width decimal suffixes can use code-unit order, but earlier
    // numeric runs, compatibility forms and unequal widths still need natural order.
    check(natural.compare("Disc 02 - 009", "Disc 02 - 010") < 0)
    check(natural.compare("Disc 10 - 001", "Disc 2 - 099") > 0)
    check(natural.compare("Track ０1", "Track 01") == 0)
    check(natural.compare("星河 末 09", "星河 末 9") == 0)
    val added = listOf(Long.MAX_VALUE, 2L, Long.MIN_VALUE, 2L, 0L).mapIndexed { i, order ->
        song(5 - i, "t$i").copy(addedOrder = order)
    }
    check(added.sortedWith(catalogueOrder).map { it.id } == listOf(3L, 1L, 2L, 4L, 5L))
    val mixed=List(10000) { song(it,listOf("曲目","東京","Song","夜")[it%4]+" "+it) }.shuffled()
    val ms=measureTimeMillis {
        val sorted=ids(SortField.TITLE,items=mixed)
        check(sorted.indexOf(2)<sorted.indexOf(10))
        check(sorted.indexOf(1)<sorted.indexOf(101))
        check(sorted.toSet().size==10000)
    }
    println("Sorting natural, Chinese pinyin, mixed, missing, ties, changes, disc/track, empty, preference roundtrip passed. 10000 tracks: $ms ms")
}
