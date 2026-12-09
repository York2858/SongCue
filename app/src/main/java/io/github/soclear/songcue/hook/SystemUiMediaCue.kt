package io.github.soclear.songcue.hook

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.soclear.songcue.service.AnnounceContract

/**
 * 运行在 SystemUI 主进程内的全局媒体监听与播报调度器。
 *
 * 省电与防杀平衡策略：
 * 1. 无任何本地播放且空闲超过 2 分钟后，自动通知 AnnounceService 释放 TTS 引擎并解绑服务，待机功耗归零。
 * 2. 只要有本地音乐开始播放或处于播报窗口内，立即以 BIND_AUTO_CREATE | BIND_IMPORTANT 绑定 AnnounceService，
 *    将播报进程维持在系统常驻级（oom_adj = -700）并预热 TTS，保证切歌防杀与低延迟。
 * 3. 过滤播放器每秒上报的进度心跳回调（state 与 playbackType 未变化时零唤醒），避免不必要的 Binder 与 CPU 开销。
 */
object SystemUiMediaCue {
    private const val TAG = "SongCue"
    private const val NEUTRON_PACKAGE = "com.neutroncode.mp"
    private const val NEUTRON_FAVORITE_CHANGED_EVENT = "io.github.neutronlyrichook.event.FAVORITE_CHANGED"
    private const val METADATA_SETTLE_DELAY_MS = 220L
    private const val PAUSE_TIMEOUT_MS = 1_500L
    private const val SERVICE_CONNECT_TIMEOUT_MS = 3_000L
    private const val IDLE_UNBIND_DELAY_MS = 120_000L

    private var installed = false

    context(xposedModule: XposedModule, context: Context)
    fun install() {
        if (installed) return
        installed = true

        val appContext = context.applicationContext ?: context
        val preferences = xposedModule.getRemotePreferences(AnnounceContract.PREF_NAME)
        val modulePkg = runCatching { xposedModule.moduleApplicationInfo.packageName }
            .getOrDefault("io.github.soclear.songcue")
        val logError: (String, Throwable?) -> Unit = { msg, err ->
            if (err != null) xposedModule.log(Log.ERROR, TAG, msg, err)
            else xposedModule.log(Log.ERROR, TAG, msg)
        }

        val coordinator = Coordinator(appContext, modulePkg, preferences, logError)
        coordinator.start()
        xposedModule.log(Log.INFO, TAG, "SystemUI MediaSession coordinator ready")
    }

    private class Coordinator(
        private val context: Context,
        private val modulePackage: String,
        private val preferences: SharedPreferences,
        private val logError: (String, Throwable?) -> Unit,
    ) {
        private val main = Handler(Looper.getMainLooper())
        private val watchers = LinkedHashMap<MediaSession.Token, SessionWatcher>()
        private val neutronWatchers = HashMap<MediaSession.Token, NeutronFavoriteWatcher>()
        private val inFlightCallbacks = HashMap<Int, (Int) -> Unit>()
        private var speechSerial = 0

        private var mediaSessionManager: MediaSessionManager? = null
        private var remoteMessenger: Messenger? = null
        private var serviceBound = false
        private var bindingInProgress = false
        private var reconnectDelayMs = 1_000L
        private var pendingSpeak: PendingSpeak? = null
        private var pendingFavorite: Boolean? = null

        private data class PendingSpeak(
            val serial: Int,
            val bundle: Bundle,
            val onDone: (Int) -> Unit,
        )

        private val replyMessenger = Messenger(
            Handler(Looper.getMainLooper()) { msg ->
                if (msg.what == AnnounceContract.MSG_DONE) {
                    val serial = msg.data?.getInt(AnnounceContract.KEY_SERIAL, -1) ?: -1
                    inFlightCallbacks.remove(serial)?.invoke(serial)
                    evaluateIdleState()
                }
                true
            }
        )

        private val reconnectRunnable = Runnable {
            if (hasAnyActiveSession()) ensureBound()
        }

        private val idleUnbindRunnable = Runnable {
            if (!hasAnyActiveSession()) {
                unbindAnnounceService()
            }
        }

        private val pendingConnectTimeout = Runnable {
            val queued = pendingSpeak ?: return@Runnable
            pendingSpeak = null
            Log.w(TAG, "AnnounceService bind timeout, resuming playback")
            inFlightCallbacks.remove(queued.serial)?.invoke(queued.serial)
            evaluateIdleState()
        }

        private val favoriteConnectTimeout = Runnable {
            pendingFavorite = null
            Log.w(TAG, "AnnounceService bind timed out for a Neutron favorite")
            evaluateIdleState()
        }

        private val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                main.post {
                    bindingInProgress = false
                    reconnectDelayMs = 1_000L
                    remoteMessenger = service?.let { Messenger(it) }
                    Log.d(TAG, "AnnounceService connected")
                    if (watchers.values.any { it.isActiveForBinding() }) prewarmTts()
                    flushPendingSpeak()
                    flushPendingFavorite()
                    evaluateIdleState()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                main.post {
                    bindingInProgress = false
                    remoteMessenger = null
                    Log.w(TAG, "AnnounceService disconnected")
                    if (hasAnyActiveSession()) scheduleReconnect()
                }
            }

            override fun onBindingDied(name: ComponentName?) {
                main.post {
                    bindingInProgress = false
                    remoteMessenger = null
                    Log.w(TAG, "AnnounceService binding died")
                    releaseBindingOnly()
                    if (hasAnyActiveSession()) scheduleReconnect()
                }
            }

            override fun onNullBinding(name: ComponentName?) {
                main.post {
                    bindingInProgress = false
                    remoteMessenger = null
                    Log.w(TAG, "AnnounceService returned null binding")
                    releaseBindingOnly()
                }
            }
        }

        private val activeSessionsListener =
            MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
                syncControllers(controllers)
            }

        private val prefsChangeListener =
            SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == AnnounceContract.PREF_ALLOWED_PACKAGES ||
                    key == AnnounceContract.PREF_ALLOWED_CONFIGURED ||
                    key == AnnounceContract.PREF_ENABLED
                ) {
                    main.post {
                        runCatching { syncControllers(mediaSessionManager?.getActiveSessions(null)) }
                    }
                }
            }

        fun start() {
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            if (manager == null) {
                logError("MediaSessionManager unavailable in SystemUI", null)
                return
            }
            mediaSessionManager = manager
            runCatching { preferences.registerOnSharedPreferenceChangeListener(prefsChangeListener) }
            try {
                manager.addOnActiveSessionsChangedListener(activeSessionsListener, null, main)
                syncControllers(manager.getActiveSessions(null))
            } catch (e: Exception) {
                logError("Failed to subscribe MediaSessionManager", e)
            }
        }

        private fun isPackageAllowed(packageName: String?): Boolean {
            if (packageName.isNullOrBlank()) return false
            if (packageName == "com.android.server.telecom" || packageName == modulePackage) return false
            val configured = preferences.getBoolean(AnnounceContract.PREF_ALLOWED_CONFIGURED, false)
            if (!configured) {
                return packageName in AnnounceContract.DEFAULT_MUSIC_PACKAGES
            }
            val allowed = AnnounceContract.parsePackageSet(
                preferences.getString(AnnounceContract.PREF_ALLOWED_PACKAGES, null)
            )
            return packageName in allowed
        }

        private fun syncControllers(controllers: List<MediaController>?) {
            val sessions = controllers.orEmpty()
            syncNeutronSessions(sessions)
            val enabled = preferences.getBoolean(AnnounceContract.PREF_ENABLED, true)
            val validControllers = if (enabled) sessions.filter { isPackageAllowed(it.packageName) } else emptyList()
            val activeTokens = validControllers.mapTo(HashSet()) { it.sessionToken }

            val iterator = watchers.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in activeTokens) {
                    entry.value.close()
                    iterator.remove()
                }
            }

            validControllers.forEach { controller ->
                if (!watchers.containsKey(controller.sessionToken)) {
                    val watcher = SessionWatcher(controller)
                    watchers[controller.sessionToken] = watcher
                    watcher.start()
                }
            }
            evaluateIdleState()
        }

        private fun syncNeutronSessions(controllers: List<MediaController>) {
            val neutronSessions = controllers.filter { it.packageName == NEUTRON_PACKAGE }
            val activeTokens = neutronSessions.mapTo(HashSet()) { it.sessionToken }
            neutronWatchers.keys.filterNot { it in activeTokens }.forEach { token ->
                neutronWatchers.remove(token)?.close()
            }
            neutronSessions.forEach { controller ->
                neutronWatchers.getOrPut(controller.sessionToken) {
                    NeutronFavoriteWatcher(controller).also { controller.registerCallback(it, main) }
                }
            }
        }

        private fun hasAnyActiveSession(): Boolean {
            if (inFlightCallbacks.isNotEmpty() || pendingSpeak != null || pendingFavorite != null) return true
            return watchers.values.any { it.isActiveForBinding() }
        }

        private fun notifyPlaybackActive() {
            main.removeCallbacks(idleUnbindRunnable)
            if (preferences.getBoolean(AnnounceContract.PREF_ENABLED, true)) {
                ensureBound()
            }
        }

        private fun evaluateIdleState() {
            if (hasAnyActiveSession()) {
                main.removeCallbacks(idleUnbindRunnable)
                return
            }
            if ((serviceBound || bindingInProgress || remoteMessenger != null) &&
                !main.hasCallbacks(idleUnbindRunnable)
            ) {
                main.postDelayed(idleUnbindRunnable, IDLE_UNBIND_DELAY_MS)
            }
        }

        private fun ensureBound() {
            if (remoteMessenger != null || bindingInProgress) return
            main.removeCallbacks(reconnectRunnable)
            main.removeCallbacks(idleUnbindRunnable)
            val intent = Intent().setComponent(
                ComponentName(modulePackage, AnnounceContract.SERVICE_CLASS)
            )
            bindingInProgress = true
            try {
                val ok = context.bindService(
                    intent,
                    serviceConnection,
                    Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
                )
                if (ok) {
                    serviceBound = true
                } else {
                    bindingInProgress = false
                    Log.w(TAG, "bindService to AnnounceService returned false")
                    if (hasAnyActiveSession()) scheduleReconnect()
                }
            } catch (e: Exception) {
                bindingInProgress = false
                logError("Failed to bind AnnounceService", e)
                if (hasAnyActiveSession()) scheduleReconnect()
            }
        }

        private fun unbindAnnounceService() {
            main.removeCallbacks(reconnectRunnable)
            main.removeCallbacks(idleUnbindRunnable)
            val remote = remoteMessenger
            if (remote != null) {
                runCatching {
                    remote.send(Message.obtain(null, AnnounceContract.MSG_RELEASE_TTS))
                }
            }
            remoteMessenger = null
            bindingInProgress = false
            reconnectDelayMs = 1_000L
            releaseBindingOnly()
            Log.d(TAG, "Idle timeout reached, unbound AnnounceService to save power")
        }

        private fun releaseBindingOnly() {
            if (serviceBound) {
                serviceBound = false
                runCatching { context.unbindService(serviceConnection) }
            }
        }

        private fun scheduleReconnect() {
            main.removeCallbacks(reconnectRunnable)
            main.postDelayed(reconnectRunnable, reconnectDelayMs)
            reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(15_000L)
        }

        private fun prewarmTts() {
            val engine = preferences.getString(AnnounceContract.PREF_TTS_ENGINE, "").orEmpty()
            val msg = Message.obtain(null, AnnounceContract.MSG_PREWARM).apply {
                data = Bundle().apply { putString(AnnounceContract.KEY_ENGINE, engine) }
            }
            runCatching { remoteMessenger?.send(msg) }
        }

        private fun flushPendingSpeak() {
            val queued = pendingSpeak ?: return
            val remote = remoteMessenger ?: return
            main.removeCallbacks(pendingConnectTimeout)
            pendingSpeak = null
            sendSpeakMessage(remote, queued.serial, queued.bundle, queued.onDone)
        }

        private fun announceFavorite(favorite: Boolean) {
            pendingFavorite = favorite
            main.removeCallbacks(idleUnbindRunnable)
            main.removeCallbacks(favoriteConnectTimeout)
            main.postDelayed(favoriteConnectTimeout, SERVICE_CONNECT_TIMEOUT_MS)
            flushPendingFavorite()
        }

        private fun flushPendingFavorite() {
            val favorite = pendingFavorite ?: return
            val remote = remoteMessenger
            if (remote == null) {
                ensureBound()
                return
            }
            val message = Message.obtain(null, AnnounceContract.MSG_SPEAK).apply {
                data = Bundle().apply {
                    putInt(AnnounceContract.KEY_SERIAL, ++speechSerial)
                    putBoolean(AnnounceContract.KEY_FAVORITE_EVENT, favorite)
                    putBoolean(AnnounceContract.KEY_USE_SAVED_VOICE, true)
                    putBoolean(AnnounceContract.KEY_DUCK, true)
                }
            }
            try {
                remote.send(message)
                pendingFavorite = null
                main.removeCallbacks(favoriteConnectTimeout)
                Log.i(TAG, "Accepted Neutron MediaSession favorite event: $favorite")
                evaluateIdleState()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to send Neutron favorite to AnnounceService", e)
                remoteMessenger = null
                releaseBindingOnly()
                ensureBound()
            }
        }

        private fun speak(
            text: String,
            segments: List<AnnouncementSegment>,
            duck: Boolean,
            onDone: (Int) -> Unit,
        ): Int {
            main.removeCallbacks(idleUnbindRunnable)
            val serial = ++speechSerial
            val baseRate = preferences.getFloat(AnnounceContract.PREF_TTS_RATE, 1.0f)
            val entityRate = preferences.getFloat(
                AnnounceContract.PREF_TTS_ENTITY_RATE,
                (baseRate * 0.75f).coerceAtLeast(0.35f),
            )
            val bundle = Bundle().apply {
                putInt(AnnounceContract.KEY_SERIAL, serial)
                putString(AnnounceContract.KEY_TEXT, text)
                putStringArrayList(AnnounceContract.KEY_SEGMENTS, ArrayList(segments.map { it.text }))
                putBooleanArray(
                    AnnounceContract.KEY_SEGMENT_IS_ENTITY,
                    BooleanArray(segments.size) { segments[it].isEntity },
                )
                putString(
                    AnnounceContract.KEY_ENGINE,
                    preferences.getString(AnnounceContract.PREF_TTS_ENGINE, "").orEmpty().trim(),
                )
                putString(
                    AnnounceContract.KEY_VOICE,
                    preferences.getString(AnnounceContract.PREF_TTS_VOICE, "").orEmpty().trim(),
                )
                putFloat(AnnounceContract.KEY_RATE, baseRate)
                putFloat(AnnounceContract.KEY_ENTITY_RATE, entityRate)
                putFloat(
                    AnnounceContract.KEY_PITCH,
                    preferences.getFloat(AnnounceContract.PREF_TTS_PITCH, 1.0f),
                )
                putBoolean(AnnounceContract.KEY_DUCK, duck)
            }

            inFlightCallbacks[serial] = onDone
            val remote = remoteMessenger
            if (remote != null) {
                sendSpeakMessage(remote, serial, bundle, onDone)
            } else {
                pendingSpeak = PendingSpeak(serial, bundle, onDone)
                main.removeCallbacks(pendingConnectTimeout)
                main.postDelayed(pendingConnectTimeout, SERVICE_CONNECT_TIMEOUT_MS)
                ensureBound()
            }
            return serial
        }

        private fun sendSpeakMessage(
            remote: Messenger,
            serial: Int,
            bundle: Bundle,
            onDone: (Int) -> Unit,
        ) {
            val msg = Message.obtain(null, AnnounceContract.MSG_SPEAK).apply {
                data = bundle
                replyTo = replyMessenger
            }
            try {
                remote.send(msg)
            } catch (e: Exception) {
                Log.w(TAG, "Remote AnnounceService send failed, rebinding", e)
                remoteMessenger = null
                if (hasAnyActiveSession()) ensureBound()
                inFlightCallbacks.remove(serial)
                onDone(serial)
            }
        }

        private fun cancelSpeech(serial: Int) {
            if (serial <= 0) return
            inFlightCallbacks.remove(serial)
            if (pendingSpeak?.serial == serial) {
                pendingSpeak = null
                main.removeCallbacks(pendingConnectTimeout)
            }
            val msg = Message.obtain(null, AnnounceContract.MSG_CANCEL).apply {
                data = Bundle().apply { putInt(AnnounceContract.KEY_SERIAL, serial) }
            }
            runCatching { remoteMessenger?.send(msg) }
            evaluateIdleState()
        }

        private inner class NeutronFavoriteWatcher(
            private val controller: MediaController,
        ) : MediaController.Callback() {
            override fun onSessionEvent(event: String, extras: Bundle?) {
                if (event != NEUTRON_FAVORITE_CHANGED_EVENT ||
                    neutronWatchers[controller.sessionToken] !== this
                ) return
                val favorite = when (extras?.getInt("rating", -1)) {
                    5 -> true
                    0 -> false
                    else -> return
                }
                announceFavorite(favorite)
            }

            override fun onSessionDestroyed() {
                if (neutronWatchers.remove(controller.sessionToken, this)) close()
            }

            fun close() {
                runCatching { controller.unregisterCallback(this) }
            }
        }

        private inner class SessionWatcher(
            private val controller: MediaController,
        ) : MediaController.Callback() {
            private val cue = SessionCue()
            private var closed = false
            private var pausing = false
            private var activeSpeechSerial = 0
            private var activeTrack: SessionSong? = null
            private var activeDuckMode = false

            private var cachedMetadata: MediaMetadata? = controller.metadata
            private var lastObservedState: Int = controller.playbackState?.state ?: PlaybackState.STATE_NONE
            private var lastObservedPlaybackType: Int = controller.playbackInfo.playbackType

            private val updateRunnable = Runnable { update() }
            private val pauseTimeoutRunnable = Runnable {
                pausing = false
                if (controller.playbackState?.state == PlaybackState.STATE_PAUSED) {
                    startSpeak(duck = false)
                } else {
                    cancel(reset = false)
                }
            }

            fun isActiveForBinding(): Boolean {
                if (closed) return false
                if (cue.pending != null || pausing) return true
                if (lastObservedPlaybackType != MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL) return false
                return lastObservedState == PlaybackState.STATE_PLAYING ||
                    lastObservedState == PlaybackState.STATE_BUFFERING
            }

            fun start() {
                Log.d(TAG, "${controller.packageName}: session attached")
                controller.registerCallback(this, main)
                if (isActiveForBinding()) {
                    notifyPlaybackActive()
                    scheduleUpdate()
                }
            }

            private fun scheduleUpdate() {
                if (!closed && !main.hasCallbacks(updateRunnable)) {
                    main.postDelayed(updateRunnable, METADATA_SETTLE_DELAY_MS)
                }
            }

            override fun onMetadataChanged(metadata: MediaMetadata?) {
                cachedMetadata = metadata
                scheduleUpdate()
            }

            override fun onPlaybackStateChanged(state: PlaybackState?) {
                val newState = state?.state ?: PlaybackState.STATE_NONE
                val stateChanged = newState != lastObservedState
                lastObservedState = newState

                if (newState == PlaybackState.STATE_PLAYING || newState == PlaybackState.STATE_BUFFERING) {
                    if (lastObservedPlaybackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL) {
                        notifyPlaybackActive()
                    }
                } else if (stateChanged) {
                    evaluateIdleState()
                }

                // 忽略仅更新播放进度的同态心跳回调，避免每秒唤醒 SystemUI 主线程。
                if (!stateChanged && cue.pending == null && !pausing) return
                scheduleUpdate()
            }

            override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) {
                if (info.playbackType == lastObservedPlaybackType) return
                lastObservedPlaybackType = info.playbackType
                evaluateIdleState()
                scheduleUpdate()
            }

            override fun onSessionDestroyed() {
                close()
                watchers.remove(controller.sessionToken)
                evaluateIdleState()
            }

            private fun song(): SessionSong? {
                val metadata = cachedMetadata ?: controller.metadata ?: return null
                val id = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
                if (metadata.getLong("android.media.metadata.ADVERTISEMENT") != 0L ||
                    id?.startsWith("spotify:ad:") == true
                ) return null

                val meizu = controller.packageName == "com.meizu.media.music"
                val title = metadata.getString(
                    if (meizu) "android.media.metadata.CUSTOM_FIELD_TITLE" else MediaMetadata.METADATA_KEY_TITLE,
                )?.takeIf { it.isNotBlank() }
                    ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                        ?.takeIf { it.isNotBlank() }
                    ?: return null

                val singer = metadata.getString(
                    if (meizu) MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE else MediaMetadata.METADATA_KEY_ARTIST,
                )?.takeIf { it.isNotBlank() }
                    ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                        ?.takeIf { it.isNotBlank() }

                val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM)
                    ?.takeIf { it.isNotBlank() }

                return SessionSong(id, title, singer, album).normalized(controller.packageName)
            }

            private fun update() {
                if (closed) return
                if (!preferences.getBoolean(AnnounceContract.PREF_ENABLED, true)) {
                    cancel(reset = true)
                    evaluateIdleState()
                    return
                }
                val state = controller.playbackState ?: return
                lastObservedState = state.state
                if (state.state in setOf(
                        PlaybackState.STATE_NONE,
                        PlaybackState.STATE_STOPPED,
                        PlaybackState.STATE_ERROR,
                    )
                ) {
                    cancel(reset = true)
                    evaluateIdleState()
                    return
                }
                if (controller.playbackInfo.playbackType != MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL) {
                    cancel(reset = false)
                    evaluateIdleState()
                    return
                }

                val song = song()
                val requireArtist = preferences.getBoolean(AnnounceContract.PREF_REQUIRE_ARTIST, false)
                if (song == null || (requireArtist && song.singer.isNullOrBlank())) {
                    val shouldResume = !activeDuckMode && cue.pending != null &&
                        cue.phase != SessionCue.Phase.PAUSED
                    cancel(reset = false)
                    if (shouldResume) {
                        runCatching { controller.transportControls.play() }
                    }
                    evaluateIdleState()
                    return
                }

                val playing = state.state == PlaybackState.STATE_PLAYING
                if (cue.phase == SessionCue.Phase.PAUSED && cue.pending?.key != song.key) {
                    cancel(reset = false)
                }

                if (cue.select(song, playing)) {
                    pausing = false
                    main.removeCallbacks(pauseTimeoutRunnable)
                    cancelCurrentSpeechOnly()
                }

                if (cue.pending == null || cue.phase == SessionCue.Phase.PAUSED) {
                    evaluateIdleState()
                    return
                }

                val mode = preferences.getInt(
                    AnnounceContract.PREF_ANNOUNCE_MODE,
                    AnnounceContract.MODE_PAUSE_RESUME,
                )

                if (mode == AnnounceContract.MODE_DUCKING) {
                    if (cue.phase == SessionCue.Phase.WAITING && playing) {
                        notifyPlaybackActive()
                        startSpeak(duck = true)
                    }
                    return
                }

                // Pause-then-Resume mode
                if (playing) {
                    if (cue.phase == SessionCue.Phase.SPEAKING) {
                        Log.d(TAG, "${controller.packageName}: user resumed during speech, cancelling TTS")
                        cancel(reset = false)
                        return
                    }
                    if (!pausing) {
                        notifyPlaybackActive()
                        pausing = true
                        Log.d(TAG, "${controller.packageName}: pause requested")
                        runCatching { controller.transportControls.pause() }
                        main.removeCallbacks(pauseTimeoutRunnable)
                        main.postDelayed(pauseTimeoutRunnable, PAUSE_TIMEOUT_MS)
                    }
                } else if (state.state == PlaybackState.STATE_PAUSED) {
                    pausing = false
                    main.removeCallbacks(pauseTimeoutRunnable)
                    startSpeak(duck = false)
                }
            }

            private fun startSpeak(duck: Boolean) {
                val track = cue.speak() ?: return
                val singerPos = preferences.getInt(AnnounceContract.PREF_SINGER_POSITION, 1)
                val announceAlbum = preferences.getBoolean(AnnounceContract.PREF_ANNOUNCE_ALBUM, true)
                val templateFull = preferences.getString(
                    AnnounceContract.PREF_TEMPLATE_FULL,
                    AnnounceContract.DEFAULT_TEMPLATE_FULL,
                )
                val templateShort = preferences.getString(
                    AnnounceContract.PREF_TEMPLATE_SHORT,
                    AnnounceContract.DEFAULT_TEMPLATE_SHORT,
                )
                val text = track.text(
                    singerPosition = singerPos,
                    announceAlbum = announceAlbum,
                    lastAlbum = cue.lastAlbum,
                    templateFull = templateFull,
                    templateShort = templateShort,
                )
                val segments = track.segments(
                    announceAlbum = announceAlbum,
                    lastAlbum = cue.lastAlbum,
                    templateFull = templateFull,
                    templateShort = templateShort,
                )
                activeTrack = track
                activeDuckMode = duck
                Log.d(TAG, "${controller.packageName}: announcing [$text] (duck=$duck)")

                val serial = speak(text, segments, duck) { doneSerial ->
                    if (closed || doneSerial != activeSpeechSerial) return@speak
                    if (cue.pending === track && cue.phase == SessionCue.Phase.SPEAKING &&
                        song()?.key == track.key
                    ) {
                        cue.markAnnounced(track)
                        cue.cancel(reset = false)
                        activeTrack = null
                        activeSpeechSerial = 0
                        if (!duck) {
                            Log.d(TAG, "${controller.packageName}: resuming")
                            runCatching { controller.transportControls.play() }
                        }
                    }
                }
                activeSpeechSerial = serial
            }

            private fun cancelCurrentSpeechOnly() {
                if (activeSpeechSerial > 0) {
                    cancelSpeech(activeSpeechSerial)
                    activeSpeechSerial = 0
                }
                activeTrack = null
            }

            private fun cancel(reset: Boolean) {
                pausing = false
                main.removeCallbacks(pauseTimeoutRunnable)
                cancelCurrentSpeechOnly()
                cue.cancel(reset)
            }

            fun close() {
                if (closed) return
                closed = true
                main.removeCallbacks(updateRunnable)
                cancel(reset = true)
                runCatching { controller.unregisterCallback(this) }
            }
        }
    }
}
