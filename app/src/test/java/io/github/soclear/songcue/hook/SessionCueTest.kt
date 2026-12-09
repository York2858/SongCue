package io.github.soclear.songcue.hook

import io.github.soclear.songcue.service.AnnounceContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionCueTest {
    @Test
    fun text_formatsCustomTemplatesAndOmitsUnchangedAlbum() {
        val song = SessionSong("1", "模样", "张悬", "亲爱的...我还不知道")
        assertEquals(
            "这首歌是 张悬 专辑 亲爱的...我还不知道 中的 模样",
            song.text(announceAlbum = true, lastAlbum = null),
        )
        assertEquals(
            "这首歌是 张悬 的 模样",
            song.text(announceAlbum = true, lastAlbum = "亲爱的...我还不知道"),
        )
        assertEquals(
            "这首歌是 张悬 的 模样",
            song.text(announceAlbum = false, lastAlbum = null),
        )
        assertEquals(
            "这首歌是 张悬 的 模样",
            song.copy(album = null).text(announceAlbum = true, lastAlbum = "旧专辑"),
        )
    }

    @Test
    fun segments_splitFixedTextAndEntitiesCorrectly() {
        val song = SessionSong("1", "Twin Peaks Theme", "Angelo Badalamenti", "Twin Peaks (Soundtrack From)")
        val segs = song.segments(announceAlbum = true, lastAlbum = null)
        assertEquals(
            listOf(
                AnnouncementSegment("这首歌是", isEntity = false),
                AnnouncementSegment("Angelo Badalamenti", isEntity = true),
                AnnouncementSegment("专辑", isEntity = false),
                AnnouncementSegment("Twin Peaks (Soundtrack From)", isEntity = true),
                AnnouncementSegment("中的", isEntity = false),
                AnnouncementSegment("Twin Peaks Theme", isEntity = true),
            ),
            segs,
        )

        val shortSegs = song.segments(announceAlbum = true, lastAlbum = "Twin Peaks (Soundtrack From)")
        assertEquals(
            listOf(
                AnnouncementSegment("这首歌是", isEntity = false),
                AnnouncementSegment("Angelo Badalamenti", isEntity = true),
                AnnouncementSegment("的", isEntity = false),
                AnnouncementSegment("Twin Peaks Theme", isEntity = true),
            ),
            shortSegs,
        )
    }

    @Test
    fun text_supportsCustomEnglishAndChinesePlaceholdersAndMissingSingerFallback() {
        val song = SessionSong("1", "模样", "张悬", "亲爱的")
        assertEquals(
            "下面为您播放 张悬 的专辑《亲爱的》里的 模样",
            song.text(
                announceAlbum = true,
                lastAlbum = null,
                templateFull = "下面为您播放 {artist} 的专辑《{album}》里的 {title}",
                templateShort = "下面为您播放 {artist} 的 {title}",
            ),
        )
        assertEquals(
            "专辑 亲爱的，模样",
            song.copy(singer = null).text(
                announceAlbum = true,
                lastAlbum = null,
                templateFull = "这首歌是 {歌手} 的专辑 {专辑} 中的 {歌名}",
                templateShort = "这首歌是 {歌手} 的 {歌名}",
            ),
        )
        assertEquals(
            "正在播放 模样",
            song.copy(singer = null).text(
                announceAlbum = false,
                lastAlbum = null,
                templateFull = "正在播放 {歌名}",
                templateShort = "正在播放 {歌名}",
            ),
        )
    }

    @Test
    fun select_deduplicatesAndTracksAlbumOnlyWhenAnnounced() {
        val cue = SessionCue()
        val first = SessionSong("id1", "模样", "张悬", "Album A")
        assertTrue(cue.select(first, playing = true))
        assertFalse(cue.select(first, playing = true))

        val speaking = cue.speak()
        assertNotNull(speaking)
        cue.markAnnounced(speaking!!)
        cue.cancel(reset = false)
        assertEquals("Album A", cue.lastAlbum)

        val pausedTrack = SessionSong("id2", "宝贝", "张悬", "Album B")
        assertFalse(cue.select(pausedTrack, playing = false))
        assertNull(cue.pending)
        assertEquals("Album A", cue.lastAlbum)
    }

    @Test
    fun packageSet_roundTripsCleanly() {
        val raw = AnnounceContract.encodePackageSet(setOf(" com.apple.android.music ", "", "com.neutroncode.mp"))
        assertEquals(setOf("com.apple.android.music", "com.neutroncode.mp"), AnnounceContract.parsePackageSet(raw))
    }
}
