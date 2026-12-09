package io.github.soclear.songcue.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.edit
import io.github.soclear.songcue.hook.AnnouncementSegment
import java.util.Locale

class AnnounceService : Service() {
    companion object {
        private const val TAG = "SongCueService"
        private const val SPEECH_TIMEOUT_MS = 20_000L
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var currentEngine: String? = null
    private var ttsReady = false
    private var initializing = false
    private var destroyed = false

    private var activeSerial = 0
    private var activeFinalUtteranceId: String? = null
    private var pendingRequest: SpeakRequest? = null
    private var audioManager: AudioManager? = null
    private var duckFocusRequest: AudioFocusRequest? = null

    private data class SpeakRequest(
        val serial: Int,
        val text: String,
        val segments: List<AnnouncementSegment>,
        val engine: String,
        val voice: String,
        val rate: Float,
        val entityRate: Float,
        val pitch: Float,
        val volume: Float,
        val duck: Boolean,
        val replyTo: Messenger?,
    )

    private val timeoutRunnable = Runnable {
        Log.w(TAG, "Speech timed out for serial=$activeSerial")
        finishActiveSpeech()
    }

    private val incomingHandler = Handler(Looper.getMainLooper()) { msg ->
        if (!isAllowedCaller(msg.sendingUid)) {
            Log.w(TAG, "Rejected IPC from unauthorized uid=${msg.sendingUid}")
            return@Handler true
        }
        val data = msg.data ?: Bundle.EMPTY
        when (msg.what) {
            AnnounceContract.MSG_PREWARM -> {
                val engine = data.getString(AnnounceContract.KEY_ENGINE).orEmpty().trim()
                ensureTtsInitialized(engine)
            }
            AnnounceContract.MSG_IMPORT_FAVORITE_SETTINGS -> {
                FavoriteSpeechSettings.importLegacy(FavoriteSpeechSettings.preferences(this), data)
            }
            AnnounceContract.MSG_SPEAK -> {
                val serial = data.getInt(AnnounceContract.KEY_SERIAL, -1)
                val favorite = if (data.containsKey(AnnounceContract.KEY_FAVORITE_EVENT)) {
                    val prefs = FavoriteSpeechSettings.preferences(this)
                    FavoriteSpeechSettings.importLegacy(prefs, data)
                    FavoriteSpeechSettings.read(prefs)
                } else null
                if (favorite != null && (!favorite.enabled || favorite.volumePercent == 0)) {
                    sendDone(msg.replyTo, serial)
                    return@Handler true
                }
                val text = favorite?.textFor(data.getBoolean(AnnounceContract.KEY_FAVORITE_EVENT))
                    ?: data.getString(AnnounceContract.KEY_TEXT).orEmpty()
                if (serial < 0 || text.isBlank()) {
                    sendDone(msg.replyTo, serial)
                    return@Handler true
                }
                val segTexts = data.getStringArrayList(AnnounceContract.KEY_SEGMENTS).orEmpty()
                val segFlags = data.getBooleanArray(AnnounceContract.KEY_SEGMENT_IS_ENTITY)
                val segments = if (segTexts.isNotEmpty() && segFlags != null && segTexts.size == segFlags.size) {
                    segTexts.mapIndexed { idx, segText ->
                        AnnouncementSegment(segText, segFlags[idx])
                    }
                } else {
                    listOf(AnnouncementSegment(text, isEntity = false))
                }
                val useSavedVoice = data.getBoolean(AnnounceContract.KEY_USE_SAVED_VOICE, false)
                val saved = resolveSavedVoiceConfig()
                val engine = if (useSavedVoice) saved.engine
                else data.getString(AnnounceContract.KEY_ENGINE).orEmpty().trim()
                val voice = if (useSavedVoice) saved.voice
                else data.getString(AnnounceContract.KEY_VOICE).orEmpty().trim()
                val baseRate = (if (useSavedVoice) saved.rate else data.getFloat(AnnounceContract.KEY_RATE, 1.0f))
                    .coerceIn(0.35f, 2.5f)
                val entityRate = (if (useSavedVoice) baseRate else data.getFloat(AnnounceContract.KEY_ENTITY_RATE, baseRate))
                    .coerceIn(0.35f, 2.5f)
                val pitch = (if (useSavedVoice) saved.pitch else data.getFloat(AnnounceContract.KEY_PITCH, 1.0f))
                    .coerceIn(0.5f, 2.0f)
                val volume = favorite?.let { it.volumePercent / 100f }
                    ?: data.getFloat(AnnounceContract.KEY_VOLUME, 1.0f).coerceIn(0.0f, 1.0f)

                if (!useSavedVoice) {
                    mirrorSavedVoiceConfig(engine, voice, baseRate, pitch)
                }

                val request = SpeakRequest(
                    serial = serial,
                    text = text,
                    segments = segments,
                    engine = engine,
                    voice = voice,
                    rate = baseRate,
                    entityRate = entityRate,
                    pitch = pitch,
                    volume = volume,
                    duck = data.getBoolean(AnnounceContract.KEY_DUCK, false),
                    replyTo = msg.replyTo,
                )
                handleSpeak(request)
            }
            AnnounceContract.MSG_CANCEL -> {
                val serial = data.getInt(AnnounceContract.KEY_SERIAL, -1)
                if (serial == -1 || serial == activeSerial) {
                    cancelActiveSpeech(notifyCaller = false)
                }
            }
            AnnounceContract.MSG_RELEASE_TTS -> {
                if (pendingRequest == null) {
                    Log.d(TAG, "Releasing idle TTS engine to save power")
                    releaseTts()
                }
            }
        }
        true
    }

    private val messenger = Messenger(incomingHandler)

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
    }

    override fun onBind(intent: Intent?): IBinder? {
        val uid = Binder.getCallingUid()
        if (!isAllowedCaller(uid)) {
            Log.w(TAG, "Rejected bind from unauthorized uid=$uid")
            return null
        }
        return messenger.binder
    }

    override fun onDestroy() {
        destroyed = true
        cancelActiveSpeech(notifyCaller = false)
        releaseTts()
        super.onDestroy()
    }

    private data class SavedVoiceConfig(
        val engine: String,
        val voice: String,
        val rate: Float,
        val pitch: Float,
    )

    private fun resolveSavedVoiceConfig(): SavedVoiceConfig {
        val prefs = SongCueXposedConnection.preferences()
            ?: getSharedPreferences(AnnounceContract.LOCAL_VOICE_PREFS, Context.MODE_PRIVATE)
        return SavedVoiceConfig(
            engine = prefs.getString(AnnounceContract.PREF_TTS_ENGINE, "").orEmpty().trim(),
            voice = prefs.getString(AnnounceContract.PREF_TTS_VOICE, "").orEmpty().trim(),
            rate = prefs.getFloat(AnnounceContract.PREF_TTS_RATE, 1.0f),
            pitch = prefs.getFloat(AnnounceContract.PREF_TTS_PITCH, 1.0f),
        )
    }

    private fun mirrorSavedVoiceConfig(engine: String, voice: String, rate: Float, pitch: Float) {
        getSharedPreferences(AnnounceContract.LOCAL_VOICE_PREFS, Context.MODE_PRIVATE).edit {
            putString(AnnounceContract.PREF_TTS_ENGINE, engine)
            putString(AnnounceContract.PREF_TTS_VOICE, voice)
            putFloat(AnnounceContract.PREF_TTS_RATE, rate)
            putFloat(AnnounceContract.PREF_TTS_PITCH, pitch)
        }
    }

    private fun isAllowedCaller(uid: Int): Boolean {
        if (uid == Process.myUid() || uid == Process.SYSTEM_UID) return true
        val packages = packageManager.getPackagesForUid(uid) ?: return false
        return AnnounceContract.SYSTEM_UI_PACKAGE in packages
    }

    private fun handleSpeak(request: SpeakRequest) {
        cancelActiveSpeech(notifyCaller = true)
        activeSerial = request.serial
        pendingRequest = request
        main.postDelayed(timeoutRunnable, SPEECH_TIMEOUT_MS)

        if (tts != null && ttsReady && currentEngine.orEmpty() == request.engine) {
            speakNow(request)
        } else {
            ensureTtsInitialized(request.engine)
        }
    }

    private fun ensureTtsInitialized(engine: String) {
        val normalized = engine.trim()
        if (tts != null && currentEngine.orEmpty() == normalized && (ttsReady || initializing)) {
            return
        }
        releaseTts()
        currentEngine = normalized
        initializing = true
        ttsReady = false

        val initListener = TextToSpeech.OnInitListener { status ->
            main.post {
                if (destroyed) return@post
                initializing = false
                if (status != TextToSpeech.SUCCESS) {
                    Log.e(TAG, "TTS initialization failed (engine=$normalized, status=$status)")
                    releaseTts()
                    finishActiveSpeech()
                    return@post
                }
                val instance = tts ?: return@post
                configureTtsInstance(instance)
                ttsReady = true
                pendingRequest?.let { req ->
                    if (req.engine == normalized) {
                        speakNow(req)
                    } else {
                        ensureTtsInitialized(req.engine)
                    }
                }
            }
        }

        try {
            tts = if (normalized.isNotEmpty()) {
                TextToSpeech(applicationContext, initListener, normalized)
            } else {
                TextToSpeech(applicationContext, initListener)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Cannot construct TextToSpeech (engine=$normalized)", e)
            initializing = false
            releaseTts()
            finishActiveSpeech()
        }
    }

    private fun configureTtsInstance(instance: TextToSpeech) {
        instance.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        instance.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) = handleUtteranceComplete(utteranceId, isError = false)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = handleUtteranceComplete(utteranceId, isError = true)
            override fun onError(utteranceId: String?, errorCode: Int) {
                Log.w(TAG, "TTS utterance error code=$errorCode id=$utteranceId")
                handleUtteranceComplete(utteranceId, isError = true)
            }
        })
    }

    private fun handleUtteranceComplete(utteranceId: String?, isError: Boolean) {
        main.post {
            if (pendingRequest == null || utteranceId == null) return@post
            val belongsToActive = utteranceId == activeFinalUtteranceId ||
                (isError && utteranceId.startsWith("${activeSerial}_"))
            if (belongsToActive) {
                finishActiveSpeech()
            }
        }
    }

    private fun speakNow(request: SpeakRequest) {
        val instance = tts ?: run {
            finishActiveSpeech()
            return
        }
        try {
            applyVoice(instance, request.voice)
            if (request.duck) {
                requestDuckFocus()
            }

            val finalId = TtsSpeakHelper.speakSegments(
                tts = instance,
                fullText = request.text,
                segments = request.segments,
                baseRate = request.rate,
                entityRate = request.entityRate,
                pitch = request.pitch,
                volume = request.volume,
                utterancePrefix = request.serial.toString(),
            )
            if (finalId == null) {
                Log.e(TAG, "tts.speak returned ERROR")
                finishActiveSpeech()
            } else {
                activeFinalUtteranceId = finalId
            }
        } catch (e: Exception) {
            Log.e(TAG, "tts.speak threw exception", e)
            finishActiveSpeech()
        }
    }

    private fun applyVoice(instance: TextToSpeech, voiceName: String) {
        if (voiceName.isBlank()) {
            val currentDefault = instance.defaultVoice
            if (currentDefault != null) {
                instance.voice = currentDefault
            }
            return
        }
        val voices = runCatching { instance.voices }.getOrNull() ?: return
        val matched = voices.firstOrNull { it.name == voiceName }
        if (matched != null) {
            instance.voice = matched
        } else {
            Log.w(TAG, "Requested voice '$voiceName' not found on engine '$currentEngine', using default")
            instance.defaultVoice?.let { instance.voice = it }
                ?: run { instance.language = Locale.getDefault() }
        }
    }

    private fun requestDuckFocus() {
        val manager = audioManager ?: return
        abandonDuckFocus()
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .build()
        duckFocusRequest = req
        manager.requestAudioFocus(req)
    }

    private fun abandonDuckFocus() {
        val req = duckFocusRequest ?: return
        duckFocusRequest = null
        runCatching { audioManager?.abandonAudioFocusRequest(req) }
    }

    private fun finishActiveSpeech() {
        main.removeCallbacks(timeoutRunnable)
        activeFinalUtteranceId = null
        abandonDuckFocus()
        val completed = pendingRequest
        pendingRequest = null
        if (completed != null) {
            sendDone(completed.replyTo, completed.serial)
        }
    }

    private fun cancelActiveSpeech(notifyCaller: Boolean) {
        main.removeCallbacks(timeoutRunnable)
        activeSerial++
        activeFinalUtteranceId = null
        runCatching { tts?.stop() }
        abandonDuckFocus()
        val previous = pendingRequest
        pendingRequest = null
        if (notifyCaller && previous != null) {
            sendDone(previous.replyTo, previous.serial)
        }
    }

    private fun sendDone(replyTo: Messenger?, serial: Int) {
        if (replyTo == null) return
        val msg = Message.obtain(null, AnnounceContract.MSG_DONE).apply {
            data = Bundle().apply { putInt(AnnounceContract.KEY_SERIAL, serial) }
        }
        runCatching { replyTo.send(msg) }
    }

    private fun releaseTts() {
        ttsReady = false
        initializing = false
        currentEngine = null
        activeFinalUtteranceId = null
        runCatching { tts?.shutdown() }
        tts = null
    }
}
