package io.github.soclear.songcue.service

internal object AnnounceContract {
    const val SERVICE_CLASS = "io.github.soclear.songcue.service.AnnounceService"
    const val SYSTEM_UI_PACKAGE = "com.android.systemui"

    // Messenger message types
    const val MSG_PREWARM = 1
    const val MSG_SPEAK = 2
    const val MSG_CANCEL = 3
    const val MSG_DONE = 4
    const val MSG_RELEASE_TTS = 5
    const val MSG_IMPORT_FAVORITE_SETTINGS = 6

    // Bundle keys for IPC
    const val KEY_SERIAL = "serial"
    const val KEY_TEXT = "text"
    const val KEY_FAVORITE_EVENT = "favorite_event"
    const val KEY_SEGMENTS = "segments"
    const val KEY_SEGMENT_IS_ENTITY = "segment_is_entity"
    const val KEY_ENGINE = "engine"
    const val KEY_VOICE = "voice"
    const val KEY_RATE = "rate"
    const val KEY_ENTITY_RATE = "entity_rate"
    const val KEY_PITCH = "pitch"
    const val KEY_VOLUME = "volume"
    const val KEY_DUCK = "duck"
    const val KEY_USE_SAVED_VOICE = "use_saved_voice"
    const val LOCAL_VOICE_PREFS = "voice_defaults"

    // Shared remote preference keys ("settings")
    const val PREF_NAME = "settings"
    const val PREF_ENABLED = "enabled"
    const val PREF_ANNOUNCE_MODE = "announce_mode"
    const val PREF_SINGER_POSITION = "singer_position"
    const val PREF_ANNOUNCE_ALBUM = "announce_album"
    const val PREF_TEMPLATE_FULL = "template_full"
    const val PREF_TEMPLATE_SHORT = "template_short"
    const val PREF_ALLOWED_PACKAGES = "allowed_packages"
    const val PREF_ALLOWED_CONFIGURED = "allowed_configured"
    const val PREF_REQUIRE_ARTIST = "require_artist"
    const val PREF_TTS_ENGINE = "tts_engine"
    const val PREF_TTS_VOICE = "tts_voice"
    const val PREF_TTS_RATE = "tts_rate"
    const val PREF_TTS_ENTITY_RATE = "tts_entity_rate"
    const val PREF_TTS_PITCH = "tts_pitch"

    // Default announcement templates
    const val DEFAULT_TEMPLATE_FULL = "这首歌是 {歌手} 专辑 {专辑} 中的 {歌名}"
    const val DEFAULT_TEMPLATE_SHORT = "这首歌是 {歌手} 的 {歌名}"

    // Announce modes
    const val MODE_PAUSE_RESUME = 0
    const val MODE_DUCKING = 1

    val DEFAULT_MUSIC_PACKAGES: Set<String> = setOf(
        "com.apple.android.music",
        "com.neutroncode.mp",
        "com.tencent.qqmusic",
        "com.netease.cloudmusic",
        "com.kugou.android",
        "com.luna.music",
        "cn.kuwo.player",
        "com.spotify.music",
        "com.google.android.apps.youtube.music",
        "com.meizu.media.music",
        "com.oppo.music",
        "com.heytap.music",
        "com.miui.player",
        "com.sonyericsson.music",
        "com.maxmpz.audioplayer",
        "in.krosbits.musicolet",
        "org.foobar2000.foobar2000",
        "com.salt.music",
        "yos.music.player",
        "com.ella.music",
        "com.hiby.music",
        "com.fiio.music",
    )

    fun parsePackageSet(raw: String?): Set<String> =
        raw.orEmpty()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun encodePackageSet(packages: Set<String>): String =
        packages.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .sorted()
            .joinToString("\n")
}
