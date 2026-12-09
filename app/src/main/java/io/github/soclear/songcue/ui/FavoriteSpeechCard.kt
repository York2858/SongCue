package io.github.soclear.songcue.ui

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import io.github.soclear.songcue.R
import io.github.soclear.songcue.service.FavoriteSpeechSettings
import kotlin.math.roundToInt

@Composable
internal fun FavoriteSpeechCard() {
    val context = LocalContext.current
    val prefs = remember(context) { FavoriteSpeechSettings.preferences(context) }
    var settings by remember(prefs) { mutableStateOf(FavoriteSpeechSettings.read(prefs)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { updated, _ ->
            settings = FavoriteSpeechSettings.read(updated)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        settings = FavoriteSpeechSettings.read(prefs)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.favorite_speech_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = settings.enabled,
                    onCheckedChange = { prefs.edit { putBoolean(FavoriteSpeechSettings.ENABLED, it) } },
                )
            }
            OutlinedTextField(
                value = settings.addedText,
                onValueChange = { prefs.edit { putString(FavoriteSpeechSettings.ADDED_TEXT, it) } },
                label = { Text(stringResource(R.string.favorite_speech_added)) },
                enabled = settings.enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = settings.removedText,
                onValueChange = { prefs.edit { putString(FavoriteSpeechSettings.REMOVED_TEXT, it) } },
                label = { Text(stringResource(R.string.favorite_speech_removed)) },
                enabled = settings.enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(stringResource(R.string.favorite_speech_volume, settings.volumePercent))
            Slider(
                value = settings.volumePercent.toFloat(),
                onValueChange = {
                    val percent = it.roundToInt()
                    if (percent != settings.volumePercent) {
                        prefs.edit { putInt(FavoriteSpeechSettings.VOLUME_PERCENT, percent) }
                    }
                },
                valueRange = 0f..100f,
                enabled = settings.enabled,
            )
        }
    }
}
