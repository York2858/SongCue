package io.github.soclear.songcue.hook

import io.github.soclear.songcue.service.AnnounceContract

internal data class AnnouncementSegment(
    val text: String,
    val isEntity: Boolean,
)

internal data class SessionSong(
    val id: String?,
    val title: String,
    val singer: String?,
    val album: String? = null,
) {
    companion object {
        private val ANY_TOKEN = Regex("\\{(歌名|title|歌手|artist|专辑|album)\\}", RegexOption.IGNORE_CASE)
        private val TOKEN_TITLE = Regex("\\{(歌名|title)\\}", RegexOption.IGNORE_CASE)
        private val TOKEN_ARTIST = Regex("\\{(歌手|artist)\\}", RegexOption.IGNORE_CASE)
        private val TOKEN_ALBUM = Regex("\\{(专辑|album)\\}", RegexOption.IGNORE_CASE)
        private val MULTI_SPACE = Regex("\\s{2,}")
    }

    // 有媒体 ID 时只按 ID 去重，通知栏歌词可能不断改写歌名和歌手。
    val key get() = id?.takeIf { it.isNotBlank() }?.let { listOf(it) }
        ?: listOf(title, singer.orEmpty())

    fun normalized(packageName: String): SessionSong =
        if (packageName == "com.luna.music" && singer?.contains(" — ") == true)
            copy(title = singer.substringBeforeLast(" — "), singer = singer.substringAfterLast(" — "))
        else this

    fun text(
        singerPosition: Int = 1,
        announceAlbum: Boolean = true,
        lastAlbum: String? = null,
        templateFull: String? = null,
        templateShort: String? = null,
    ): String {
        val (chosen, values) = resolveTemplateAndValues(
            announceAlbum = announceAlbum,
            lastAlbum = lastAlbum,
            templateFull = templateFull,
            templateShort = templateShort,
        ) ?: return fallbackText(announceAlbum, lastAlbum)

        return chosen
            .replace(TOKEN_TITLE, values.title)
            .replace(TOKEN_ARTIST, values.singer.orEmpty())
            .replace(TOKEN_ALBUM, values.album.orEmpty())
            .replace(MULTI_SPACE, " ")
            .trim()
    }

    fun segments(
        announceAlbum: Boolean = true,
        lastAlbum: String? = null,
        templateFull: String? = null,
        templateShort: String? = null,
    ): List<AnnouncementSegment> {
        val (chosen, values) = resolveTemplateAndValues(
            announceAlbum = announceAlbum,
            lastAlbum = lastAlbum,
            templateFull = templateFull,
            templateShort = templateShort,
        ) ?: return fallbackSegments(announceAlbum, lastAlbum)

        val result = ArrayList<AnnouncementSegment>()
        var cursor = 0
        for (match in ANY_TOKEN.findAll(chosen)) {
            if (match.range.first > cursor) {
                val fixed = chosen.substring(cursor, match.range.first)
                    .replace(MULTI_SPACE, " ")
                    .trim()
                if (fixed.isNotEmpty()) {
                    result.add(AnnouncementSegment(fixed, isEntity = false))
                }
            }
            val token = match.groupValues[1].lowercase()
            val value = when (token) {
                "歌名", "title" -> values.title
                "歌手", "artist" -> values.singer.orEmpty()
                "专辑", "album" -> values.album.orEmpty()
                else -> ""
            }.trim()
            if (value.isNotEmpty()) {
                result.add(AnnouncementSegment(value, isEntity = true))
            }
            cursor = match.range.last + 1
        }
        if (cursor < chosen.length) {
            val tail = chosen.substring(cursor)
                .replace(MULTI_SPACE, " ")
                .trim()
            if (tail.isNotEmpty()) {
                result.add(AnnouncementSegment(tail, isEntity = false))
            }
        }
        return result
    }

    private data class ResolvedValues(
        val title: String,
        val singer: String?,
        val album: String?,
        val includeAlbum: Boolean,
    )

    private fun resolveTemplateAndValues(
        announceAlbum: Boolean,
        lastAlbum: String?,
        templateFull: String?,
        templateShort: String?,
    ): Pair<String, ResolvedValues>? {
        val cleanTitle = title.trim()
        val cleanSinger = singer?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAlbum = album?.trim()?.takeIf { it.isNotEmpty() }
        val cleanLastAlbum = lastAlbum?.trim()?.takeIf { it.isNotEmpty() }
        val albumChanged = cleanAlbum != null && !cleanAlbum.equals(cleanLastAlbum, ignoreCase = true)
        val includeAlbum = announceAlbum && albumChanged

        val resolvedFull = templateFull?.trim()?.takeIf { it.isNotEmpty() }
            ?: AnnounceContract.DEFAULT_TEMPLATE_FULL
        val resolvedShort = templateShort?.trim()?.takeIf { it.isNotEmpty() }
            ?: AnnounceContract.DEFAULT_TEMPLATE_SHORT

        var chosen = if (includeAlbum) resolvedFull else resolvedShort

        if (TOKEN_ALBUM.containsMatchIn(chosen) && !includeAlbum) {
            chosen = resolvedShort
        }

        if (TOKEN_ARTIST.containsMatchIn(chosen) && cleanSinger == null) {
            return null
        }

        if (TOKEN_ALBUM.containsMatchIn(chosen) && cleanAlbum == null) {
            return null
        }

        return chosen to ResolvedValues(cleanTitle, cleanSinger, cleanAlbum, includeAlbum)
    }

    private fun fallbackText(announceAlbum: Boolean, lastAlbum: String?): String {
        val cleanTitle = title.trim()
        val cleanSinger = singer?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAlbum = album?.trim()?.takeIf { it.isNotEmpty() }
        val cleanLastAlbum = lastAlbum?.trim()?.takeIf { it.isNotEmpty() }
        val includeAlbum = announceAlbum && cleanAlbum != null && !cleanAlbum.equals(cleanLastAlbum, ignoreCase = true)

        return when {
            cleanSinger != null -> "$cleanSinger，$cleanTitle"
            includeAlbum -> "专辑 $cleanAlbum，$cleanTitle"
            else -> cleanTitle
        }
    }

    private fun fallbackSegments(announceAlbum: Boolean, lastAlbum: String?): List<AnnouncementSegment> {
        val cleanTitle = title.trim()
        val cleanSinger = singer?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAlbum = album?.trim()?.takeIf { it.isNotEmpty() }
        val cleanLastAlbum = lastAlbum?.trim()?.takeIf { it.isNotEmpty() }
        val includeAlbum = announceAlbum && cleanAlbum != null && !cleanAlbum.equals(cleanLastAlbum, ignoreCase = true)

        return when {
            cleanSinger != null -> listOf(
                AnnouncementSegment(cleanSinger, isEntity = true),
                AnnouncementSegment(cleanTitle, isEntity = true),
            )
            includeAlbum && cleanAlbum != null -> listOf(
                AnnouncementSegment("专辑", isEntity = false),
                AnnouncementSegment(cleanAlbum, isEntity = true),
                AnnouncementSegment(cleanTitle, isEntity = true),
            )
            else -> listOf(AnnouncementSegment(cleanTitle, isEntity = true))
        }
    }
}

/** 仅处理切歌去重和待播报状态，不依赖 Android，便于回归测试。 */
internal class SessionCue {
    enum class Phase { WAITING, SPEAKING, PAUSED }

    @Volatile var pending: SessionSong? = null
        private set
    var phase: Phase? = null
        private set
    private var lastKey: List<String>? = null
    var lastAlbum: String? = null
        private set

    fun select(song: SessionSong, playing: Boolean): Boolean {
        if (song.key == lastKey) return false
        if (!playing && (pending == null || phase == Phase.PAUSED)) return false
        lastKey = song.key
        pending = song
        phase = Phase.WAITING
        return true
    }

    fun speak(): SessionSong? {
        if (phase != Phase.WAITING) return null
        phase = Phase.SPEAKING
        return pending
    }

    fun markAnnounced(song: SessionSong) {
        val clean = song.album?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            lastAlbum = clean
        }
    }

    fun pause() {
        if (pending != null) phase = Phase.PAUSED
    }

    fun resume() {
        if (phase == Phase.PAUSED) phase = Phase.WAITING
    }

    fun cancel(reset: Boolean = false) {
        pending = null
        phase = null
        if (reset) {
            lastKey = null
            lastAlbum = null
        }
    }
}
