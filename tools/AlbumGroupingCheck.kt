import dev.localaudio.player.data.*

fun main() {
    fun song(id: Long, name: String, credit: String) =
        TrackEntity(id, name, credit, "合辑", 100000L, "audio/flac", 1, "test", trackNumber=id.toInt())
    val input = listOf(song(4,"Z","甲"), song(2,"C","乙/丙"), song(1,"A","丙"), song(3,"B","甲"))
    val grid = AlbumGrouping.index(input)
    check(grid.size == 1 && grid.members(grid.keys.single()) == input)
    check(AlbumRules.eligible(input) && AlbumRules.albumArtist(input).isEmpty())
    check(AlbumGrouping.artistLabel(input) == "多位歌手")
    val missing = input.map { it.copy(album = "",albumArtist = it.artist) }
    check(AlbumGrouping.index(missing).members(AlbumKey.UNKNOWN) == missing)
    check(!AlbumRules.eligible(missing))
    val tagged = input.map { it.copy(albumArtist="乐团") }
    check(!AlbumRules.matches(tagged, AlbumEdition(1,"合辑","甲",0,4)))
    check(AlbumRules.matches(tagged, AlbumEdition(1,"合辑","乐团",0,4)))
    val versions = tagged + tagged.map { it.copy(id=it.id+10,albumArtist="其他乐团") }
    check(AlbumGrouping.index(versions).size == 2)
    println("PASS: compilation, credits, original sequence, unknown album, conflicting owners")
}
