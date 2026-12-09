package io.github.soclear.songcue.service

import android.os.Bundle
import android.speech.tts.TextToSpeech
import io.github.soclear.songcue.hook.AnnouncementSegment
import kotlin.math.abs

internal object TtsSpeakHelper {
    internal fun clampOptionalVolume(volume: Float): Float? {
        val clamped = volume.coerceIn(0.0f, 1.0f)
        return if (clamped >= 0.999f) null else clamped
    }

    internal fun buildSpeakParams(volume: Float): Bundle? {
        val clamped = clampOptionalVolume(volume) ?: return null
        return Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, clamped)
        }
    }

    /**
     * Speaks either as a single utterance (when rates match or only 1 segment exists)
     * or as queued segments so fixed wrapper text and track entities can use distinct speech rates.
     *
     * @return the final utteranceId whose `onDone` marks completion, or `null` if `speak()` failed.
     */
    fun speakSegments(
        tts: TextToSpeech,
        fullText: String,
        segments: List<AnnouncementSegment>,
        baseRate: Float,
        entityRate: Float,
        pitch: Float,
        utterancePrefix: String,
        volume: Float = 1.0f,
    ): String? {
        tts.setPitch(pitch)
        val params = buildSpeakParams(volume)
        if (segments.size <= 1 || abs(baseRate - entityRate) < 0.01f) {
            val singleRate = if (segments.size == 1 && segments[0].isEntity) entityRate else baseRate
            tts.setSpeechRate(singleRate)
            val id = "${utterancePrefix}_0"
            val result = tts.speak(fullText, TextToSpeech.QUEUE_FLUSH, params, id)
            return if (result == TextToSpeech.ERROR) null else id
        }

        var lastId = ""
        segments.forEachIndexed { index, segment ->
            val segRate = if (segment.isEntity) entityRate else baseRate
            tts.setSpeechRate(segRate)
            val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val id = "${utterancePrefix}_$index"
            val result = tts.speak(segment.text, queueMode, params, id)
            if (result == TextToSpeech.ERROR) {
                return null
            }
            lastId = id
        }
        return lastId.takeIf { it.isNotEmpty() }
    }
}
