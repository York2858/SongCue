package io.github.soclear.songcue.service

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.util.Log
import androidx.core.content.edit

internal data class FavoriteSpeechSettings(
    val enabled: Boolean,
    val addedText: String,
    val removedText: String,
    val volumePercent: Int,
) {
    fun textFor(favorite: Boolean): String =
        if (favorite) addedText.trim().ifEmpty { DEFAULT_ADDED }
        else removedText.trim().ifEmpty { DEFAULT_REMOVED }

    companion object {
        const val ENABLED = "favorite_enabled"
        const val ADDED_TEXT = "favorite_added_text"
        const val REMOVED_TEXT = "favorite_removed_text"
        const val VOLUME_PERCENT = "favorite_volume_percent"
        private const val IMPORTED = "imported_from_lyricon"
        private const val DEFAULT_ADDED = "已收藏"
        private const val DEFAULT_REMOVED = "已取消收藏"

        fun preferences(context: Context): SharedPreferences =
            context.getSharedPreferences("favorite_speech", Context.MODE_PRIVATE)

        fun read(prefs: SharedPreferences) = FavoriteSpeechSettings(
            enabled = prefs.getBoolean(ENABLED, true),
            addedText = prefs.getString(ADDED_TEXT, DEFAULT_ADDED) ?: DEFAULT_ADDED,
            removedText = prefs.getString(REMOVED_TEXT, DEFAULT_REMOVED) ?: DEFAULT_REMOVED,
            volumePercent = prefs.getInt(VOLUME_PERCENT, 100).coerceIn(0, 100),
        )

        fun importLegacy(prefs: SharedPreferences, data: Bundle) {
            if (!data.containsKey(ENABLED) || prefs.getBoolean(IMPORTED, false)) return
            prefs.edit {
                if (!prefs.contains(ENABLED)) putBoolean(ENABLED, data.getBoolean(ENABLED, true))
                if (!prefs.contains(ADDED_TEXT)) putString(ADDED_TEXT, data.getString(ADDED_TEXT, DEFAULT_ADDED))
                if (!prefs.contains(REMOVED_TEXT)) putString(REMOVED_TEXT, data.getString(REMOVED_TEXT, DEFAULT_REMOVED))
                if (!prefs.contains(VOLUME_PERCENT)) putInt(VOLUME_PERCENT, data.getInt(VOLUME_PERCENT, 100).coerceIn(0, 100))
                putBoolean(IMPORTED, true)
            }
            Log.i("SongCue", "Imported favorite announcement settings from Lyricon")
        }
    }
}
