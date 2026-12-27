import dev.localaudio.player.data.*

fun main() {
    val first = TrackEntity(34,"青空","A","夏日",90000,"audio/flac",1,"a",trackNumber=99,year=2024)
    val second = first.copy(id=22,title="夜",trackNumber=1)
    val local = listOf(second,first)
    val edition = AlbumEdition(78,"夏日","A",2024,2)
    val one = AlbumSong("青空","A",91000,1,1)
    val two = AlbumSong("夜","A",90000,2,1)
    val online = listOf(two,one)
    check(AlbumRules.verify(local,edition,online)?.ids == listOf(34L,22L))
    for (bad in listOf(edition.copy(artist="B"),edition.copy(album="夏日 Live"),
        edition.copy(year=2023),edition.copy(count=3),edition.copy(id=0))) {
        check(AlbumRules.verify(local,bad,online)==null)
    }
    for (bad in listOf(two.copy(title="夜 remix"),two.copy(ms=92001),two.copy(artist="B"),
        two.copy(disc=3),two.copy(number=2),two.copy(disc=1),two.copy(number=0),one.copy(disc=2))) {
        check(AlbumRules.verify(local,edition,listOf(one,bad))==null)
    }
    check(AlbumRules.verify(local,edition,listOf(one))==null)
    check(AlbumRules.verify(listOf(first,first.copy(id=3)),edition,online)==null)
    check(AlbumRules.fingerprint(local)==AlbumRules.fingerprint(local.reversed()))
    check(AlbumRules.fingerprint(local)!=AlbumRules.fingerprint(listOf(second,first.copy(artist="B"))))
    check(!AlbumRules.eligible(emptyList()))
    check(AlbumRules.orderedMembers(local, listOf(34L,22L)) == listOf(first,second))
    for (bad in listOf(null, listOf(22L), listOf(34L,34L), listOf(34L,91L))) {
        check(AlbumRules.orderedMembers(local, bad) === local)
    }
    println("Album PASS: full multidisc + conflicting tags, mismatch, ambiguity, missing, invalidation")
}
