package io.github.soclear.songcue

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import io.github.soclear.songcue.hook.SessionSong
import io.github.soclear.songcue.service.AnnounceContract
import io.github.soclear.songcue.service.TtsSpeakHelper
import io.github.soclear.songcue.ui.theme.SongCueTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    companion object {
        private var xposedService by mutableStateOf<XposedService?>(null)
        private var preferences by mutableStateOf<SharedPreferences?>(null)

        init {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    xposedService = service
                    preferences = service.getRemotePreferences(AnnounceContract.PREF_NAME)
                }

                override fun onServiceDied(service: XposedService) {
                    xposedService = null
                    preferences = null
                }
            })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SongCueTheme {
                SongCueSettingsScreen(
                    service = xposedService,
                    prefs = preferences,
                    activityLifecycle = lifecycle,
                )
            }
        }
    }
}

private data class EngineOption(val packageName: String, val label: String)
private data class VoiceOption(val name: String, val displayLabel: String, val localeTag: String)
private data class AppOption(val packageName: String, val label: String, val isAudioApp: Boolean)
private data class TemplatePreset(val labelRes: Int, val full: String, val short: String)

private val TEMPLATE_PRESETS = listOf(
    TemplatePreset(
        labelRes = R.string.template_preset_radio,
        full = AnnounceContract.DEFAULT_TEMPLATE_FULL,
        short = AnnounceContract.DEFAULT_TEMPLATE_SHORT,
    ),
    TemplatePreset(
        labelRes = R.string.template_preset_concise,
        full = "{歌手}，专辑 {专辑}，{歌名}",
        short = "{歌手}，{歌名}",
    ),
    TemplatePreset(
        labelRes = R.string.template_preset_title_only,
        full = "{歌名}",
        short = "{歌名}",
    ),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SongCueSettingsScreen(
    service: XposedService?,
    prefs: SharedPreferences?,
    activityLifecycle: Lifecycle,
) {
    val context = LocalContext.current
    val scopeList = remember(service) {
        runCatching { service?.scope.orEmpty() }.getOrDefault(emptyList())
    }
    var systemUiScoped by remember(scopeList) {
        mutableStateOf(AnnounceContract.SYSTEM_UI_PACKAGE in scopeList)
    }
    var scopeFeedback by remember { mutableStateOf<String?>(null) }

    var enabled by remember(prefs) {
        mutableStateOf(prefs?.getBoolean(AnnounceContract.PREF_ENABLED, true) ?: true)
    }
    var announceMode by remember(prefs) {
        mutableIntStateOf(
            prefs?.getInt(AnnounceContract.PREF_ANNOUNCE_MODE, AnnounceContract.MODE_PAUSE_RESUME)
                ?: AnnounceContract.MODE_PAUSE_RESUME
        )
    }
    var announceAlbum by remember(prefs) {
        mutableStateOf(prefs?.getBoolean(AnnounceContract.PREF_ANNOUNCE_ALBUM, true) ?: true)
    }
    var templateFull by remember(prefs) {
        mutableStateOf(
            prefs?.getString(AnnounceContract.PREF_TEMPLATE_FULL, AnnounceContract.DEFAULT_TEMPLATE_FULL)
                ?: AnnounceContract.DEFAULT_TEMPLATE_FULL
        )
    }
    var templateShort by remember(prefs) {
        mutableStateOf(
            prefs?.getString(AnnounceContract.PREF_TEMPLATE_SHORT, AnnounceContract.DEFAULT_TEMPLATE_SHORT)
                ?: AnnounceContract.DEFAULT_TEMPLATE_SHORT
        )
    }
    var selectedEngine by remember(prefs) {
        mutableStateOf(prefs?.getString(AnnounceContract.PREF_TTS_ENGINE, "").orEmpty())
    }
    var selectedVoice by remember(prefs) {
        mutableStateOf(prefs?.getString(AnnounceContract.PREF_TTS_VOICE, "").orEmpty())
    }
    var speechRate by remember(prefs) {
        mutableFloatStateOf(prefs?.getFloat(AnnounceContract.PREF_TTS_RATE, 1.0f) ?: 1.0f)
    }
    var entityRate by remember(prefs) {
        mutableFloatStateOf(
            prefs?.getFloat(
                AnnounceContract.PREF_TTS_ENTITY_RATE,
                ((prefs.getFloat(AnnounceContract.PREF_TTS_RATE, 1.0f)) * 0.75f).coerceAtLeast(0.35f),
            ) ?: 0.75f
        )
    }
    var pitch by remember(prefs) {
        mutableFloatStateOf(prefs?.getFloat(AnnounceContract.PREF_TTS_PITCH, 1.0f) ?: 1.0f)
    }

    var engines by remember { mutableStateOf<List<EngineOption>>(emptyList()) }
    var voices by remember { mutableStateOf<List<VoiceOption>>(emptyList()) }
    var loadingVoices by remember { mutableStateOf(false) }
    var previewing by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var activePreviewEndId by remember { mutableStateOf<String?>(null) }

    var showEngineDialog by remember { mutableStateOf(false) }
    var showVoiceDialog by remember { mutableStateOf(false) }
    var showAllowlistDialog by remember { mutableStateOf(false) }

    var candidateApps by remember { mutableStateOf<List<AppOption>>(emptyList()) }
    var allowedPackages by remember(prefs) {
        val configured = prefs?.getBoolean(AnnounceContract.PREF_ALLOWED_CONFIGURED, false) ?: false
        val initial = if (configured) {
            AnnounceContract.parsePackageSet(prefs?.getString(AnnounceContract.PREF_ALLOWED_PACKAGES, null))
        } else {
            AnnounceContract.DEFAULT_MUSIC_PACKAGES
        }
        mutableStateOf(initial)
    }
    var requireArtist by remember(prefs) {
        mutableStateOf(prefs?.getBoolean(AnnounceContract.PREF_REQUIRE_ARTIST, false) ?: false)
    }

    LaunchedEffect(prefs) {
        val apps = withContext(Dispatchers.IO) { loadCandidateApps(context) }
        candidateApps = apps
        if (prefs != null && !prefs.getBoolean(AnnounceContract.PREF_ALLOWED_CONFIGURED, false)) {
            val defaults = defaultInstalledMusicPackages(apps)
            allowedPackages = defaults
            prefs.edit {
                putString(AnnounceContract.PREF_ALLOWED_PACKAGES, AnnounceContract.encodePackageSet(defaults))
                putBoolean(AnnounceContract.PREF_ALLOWED_CONFIGURED, true)
            }
        }
    }

    var ttsHolder by remember { mutableStateOf<TextToSpeech?>(null) }
    var isUiStarted by remember {
        mutableStateOf(activityLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }

    DisposableEffect(activityLifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> isUiStarted = true
                Lifecycle.Event.ON_STOP -> isUiStarted = false
                else -> Unit
            }
        }
        activityLifecycle.addObserver(observer)
        onDispose { activityLifecycle.removeObserver(observer) }
    }

    DisposableEffect(selectedEngine) {
        voices = emptyList()
        onDispose {}
    }

    DisposableEffect(selectedEngine, isUiStarted) {
        if (!isUiStarted) {
            ttsHolder = null
            loadingVoices = false
            return@DisposableEffect onDispose {}
        }
        loadingVoices = voices.isEmpty()
        var disposed = false
        var localTts: TextToSpeech? = null
        val listener = TextToSpeech.OnInitListener { status ->
            if (disposed) return@OnInitListener
            val instance = localTts
            if (status == TextToSpeech.SUCCESS && instance != null) {
                engines = runCatching {
                    instance.engines.map { EngineOption(it.name, it.label.ifBlank { it.name }) }
                }.getOrDefault(emptyList())
                val rawVoices = runCatching { instance.voices }.getOrNull().orEmpty()
                voices = sortVoices(rawVoices)
                instance.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                instance.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == activePreviewEndId) previewing = false
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { previewing = false }
                    override fun onError(utteranceId: String?, errorCode: Int) { previewing = false }
                })
                ttsHolder = instance
            } else {
                ttsHolder = null
            }
            loadingVoices = false
        }
        localTts = runCatching {
            if (selectedEngine.isNotBlank()) TextToSpeech(context.applicationContext, listener, selectedEngine)
            else TextToSpeech(context.applicationContext, listener)
        }.getOrNull()
        if (localTts == null) loadingVoices = false

        onDispose {
            disposed = true
            previewing = false
            ttsHolder = null
            runCatching { localTts?.shutdown() }
        }
    }

    val sampleTrack1 = remember { SessionSong("1", "模样", "张悬", "亲爱的我还不知道") }
    val sampleTrack2 = remember { SessionSong("2", "宝贝", "张悬", "亲爱的我还不知道") }
    val previewFullText = remember(announceAlbum, templateFull, templateShort) {
        sampleTrack1.text(
            announceAlbum = announceAlbum,
            lastAlbum = null,
            templateFull = templateFull,
            templateShort = templateShort,
        )
    }
    val previewShortText = remember(announceAlbum, templateFull, templateShort) {
        sampleTrack2.text(
            announceAlbum = announceAlbum,
            lastAlbum = sampleTrack1.album,
            templateFull = templateFull,
            templateShort = templateShort,
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.app_name)) })
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            StatusCard(
                service = service,
                systemUiScoped = systemUiScoped,
                feedback = scopeFeedback,
                onRequestScope = {
                    val s = service ?: return@StatusCard
                    s.requestScope(
                        listOf(AnnounceContract.SYSTEM_UI_PACKAGE),
                        object : XposedService.OnScopeEventListener {
                            override fun onScopeRequestApproved(approved: MutableList<String>) {
                                systemUiScoped = true
                                scopeFeedback = context.getString(R.string.msg_scope_granted)
                            }

                            override fun onScopeRequestFailed(message: String) {
                                scopeFeedback = context.getString(
                                    R.string.msg_scope_failed,
                                    message,
                                )
                            }
                        }
                    )
                },
            )

            if (prefs != null) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    stringResource(R.string.enable_announcement),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    stringResource(R.string.enable_announcement_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = enabled,
                                onCheckedChange = { checked ->
                                    enabled = checked
                                    prefs.edit { putBoolean(AnnounceContract.PREF_ENABLED, checked) }
                                },
                            )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                        Text(
                            stringResource(R.string.announce_mode_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(4.dp))
                        Column(modifier = Modifier.selectableGroup()) {
                            listOf(
                                AnnounceContract.MODE_PAUSE_RESUME to R.string.announce_mode_pause_resume,
                                AnnounceContract.MODE_DUCKING to R.string.announce_mode_ducking,
                            ).forEach { (modeValue, labelRes) ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .selectable(
                                            selected = announceMode == modeValue,
                                            role = Role.RadioButton,
                                            onClick = {
                                                announceMode = modeValue
                                                prefs.edit { putInt(AnnounceContract.PREF_ANNOUNCE_MODE, modeValue) }
                                            },
                                        )
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = announceMode == modeValue, onClick = null)
                                    Text(
                                        stringResource(labelRes),
                                        modifier = Modifier.padding(start = 12.dp),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    stringResource(R.string.announce_album),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    stringResource(R.string.announce_album_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = announceAlbum,
                                onCheckedChange = { checked ->
                                    announceAlbum = checked
                                    prefs.edit { putBoolean(AnnounceContract.PREF_ANNOUNCE_ALBUM, checked) }
                                },
                            )
                        }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            stringResource(R.string.allowlist_section_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        val allowedLabels = remember(allowedPackages, candidateApps) {
                            val labelMap = candidateApps.associate { it.packageName to it.label }
                            allowedPackages.map { labelMap[it] ?: it }.sorted()
                        }
                        Text(
                            text = if (allowedPackages.isEmpty()) {
                                stringResource(R.string.allowlist_summary_empty)
                            } else {
                                val preview = allowedLabels.take(4).joinToString("、") +
                                    if (allowedLabels.size > 4) "…" else ""
                                stringResource(R.string.allowlist_summary, allowedPackages.size, preview)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = { showAllowlistDialog = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.allowlist_manage_button))
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    stringResource(R.string.require_artist_title),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    stringResource(R.string.require_artist_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = requireArtist,
                                onCheckedChange = { checked ->
                                    requireArtist = checked
                                    prefs.edit { putBoolean(AnnounceContract.PREF_REQUIRE_ARTIST, checked) }
                                },
                            )
                        }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            stringResource(R.string.template_section_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.template_token_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TEMPLATE_PRESETS.forEach { preset ->
                                OutlinedButton(
                                    onClick = {
                                        templateFull = preset.full
                                        templateShort = preset.short
                                        prefs.edit {
                                            putString(AnnounceContract.PREF_TEMPLATE_FULL, preset.full)
                                            putString(AnnounceContract.PREF_TEMPLATE_SHORT, preset.short)
                                        }
                                    },
                                ) {
                                    Text(stringResource(preset.labelRes))
                                }
                            }
                        }

                        if (announceAlbum) {
                            OutlinedTextField(
                                value = templateFull,
                                onValueChange = { value ->
                                    templateFull = value
                                    prefs.edit { putString(AnnounceContract.PREF_TEMPLATE_FULL, value) }
                                },
                                label = { Text(stringResource(R.string.template_full_label)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("{歌手}", "{专辑}", "{歌名}").forEach { token ->
                                    AssistChip(
                                        onClick = {
                                            val updated = appendToken(templateFull, token)
                                            templateFull = updated
                                            prefs.edit { putString(AnnounceContract.PREF_TEMPLATE_FULL, updated) }
                                        },
                                        label = { Text("+$token") },
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = templateShort,
                            onValueChange = { value ->
                                templateShort = value
                                prefs.edit { putString(AnnounceContract.PREF_TEMPLATE_SHORT, value) }
                            },
                            label = { Text(stringResource(R.string.template_short_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("{歌手}", "{歌名}").forEach { token ->
                                AssistChip(
                                    onClick = {
                                        val updated = appendToken(templateShort, token)
                                        templateShort = updated
                                        prefs.edit { putString(AnnounceContract.PREF_TEMPLATE_SHORT, updated) }
                                    },
                                    label = { Text("+$token") },
                                )
                            }
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text(
                            stringResource(R.string.template_preview_full, previewFullText),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            stringResource(R.string.template_preview_short, previewShortText),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            stringResource(R.string.voice_section_title),
                            style = MaterialTheme.typography.titleMedium,
                        )

                        val engineDisplay = engines.firstOrNull { it.packageName == selectedEngine }?.label
                            ?: if (selectedEngine.isBlank()) stringResource(R.string.tts_engine_default) else selectedEngine

                        OutlinedButton(
                            onClick = { showEngineDialog = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("${stringResource(R.string.tts_engine_label)}: $engineDisplay")
                        }

                        val voiceDisplay = when {
                            loadingVoices -> stringResource(R.string.tts_voice_loading)
                            selectedVoice.isBlank() -> stringResource(R.string.tts_voice_default)
                            else -> voices.firstOrNull { it.name == selectedVoice }?.displayLabel ?: selectedVoice
                        }
                        OutlinedButton(
                            onClick = { showVoiceDialog = true },
                            enabled = !loadingVoices,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("${stringResource(R.string.tts_voice_label)}: $voiceDisplay")
                        }

                        Column {
                            Text(
                                stringResource(R.string.tts_rate_label, speechRate),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Slider(
                                value = speechRate,
                                onValueChange = { speechRate = (it * 20f).roundToInt() / 20f },
                                onValueChangeFinished = {
                                    prefs.edit { putFloat(AnnounceContract.PREF_TTS_RATE, speechRate) }
                                },
                                valueRange = 0.35f..2.0f,
                            )
                        }

                        Column {
                            Text(
                                stringResource(R.string.tts_entity_rate_label, entityRate),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                stringResource(R.string.tts_entity_rate_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Slider(
                                value = entityRate,
                                onValueChange = { entityRate = (it * 20f).roundToInt() / 20f },
                                onValueChangeFinished = {
                                    prefs.edit { putFloat(AnnounceContract.PREF_TTS_ENTITY_RATE, entityRate) }
                                },
                                valueRange = 0.35f..2.0f,
                            )
                        }

                        Column {
                            Text(
                                stringResource(R.string.tts_pitch_label, pitch),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Slider(
                                value = pitch,
                                onValueChange = { pitch = (it * 20f).roundToInt() / 20f },
                                onValueChangeFinished = {
                                    prefs.edit { putFloat(AnnounceContract.PREF_TTS_PITCH, pitch) }
                                },
                                valueRange = 0.5f..2.0f,
                            )
                        }

                        val failText = stringResource(R.string.tts_preview_failed)
                        FilledTonalButton(
                            onClick = {
                                val instance = ttsHolder
                                if (instance == null) {
                                    previewError = failText
                                    return@FilledTonalButton
                                }
                                if (previewing) {
                                    runCatching { instance.stop() }
                                    previewing = false
                                } else {
                                    previewError = null
                                    runCatching {
                                        if (selectedVoice.isNotBlank()) {
                                            instance.voices?.firstOrNull { it.name == selectedVoice }
                                                ?.let { instance.voice = it }
                                        } else {
                                            instance.defaultVoice?.let { instance.voice = it }
                                        }
                                        val previewSegments = sampleTrack1.segments(
                                            announceAlbum = announceAlbum,
                                            lastAlbum = null,
                                            templateFull = templateFull,
                                            templateShort = templateShort,
                                        )
                                        val endId = TtsSpeakHelper.speakSegments(
                                            tts = instance,
                                            fullText = previewFullText,
                                            segments = previewSegments,
                                            baseRate = speechRate,
                                            entityRate = entityRate,
                                            pitch = pitch,
                                            utterancePrefix = "preview_${System.currentTimeMillis()}",
                                        )
                                        if (endId == null) {
                                            previewError = failText
                                        } else {
                                            activePreviewEndId = endId
                                            previewing = true
                                        }
                                    }.onFailure {
                                        previewError = failText
                                        previewing = false
                                    }
                                }
                            },
                            enabled = !loadingVoices,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                stringResource(
                                    if (previewing) R.string.action_stop_preview else R.string.action_preview_voice
                                )
                            )
                        }

                        previewError?.let {
                            Text(
                                it,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (showEngineDialog && prefs != null) {
        EnginePickerDialog(
            engines = engines,
            selectedEngine = selectedEngine,
            onSelect = { enginePkg ->
                selectedEngine = enginePkg
                selectedVoice = ""
                prefs.edit {
                    putString(AnnounceContract.PREF_TTS_ENGINE, enginePkg)
                    putString(AnnounceContract.PREF_TTS_VOICE, "")
                }
                showEngineDialog = false
            },
            onDismiss = { showEngineDialog = false },
        )
    }

    if (showVoiceDialog && prefs != null) {
        VoicePickerDialog(
            voices = voices,
            selectedVoice = selectedVoice,
            onSelect = { voiceName ->
                selectedVoice = voiceName
                prefs.edit { putString(AnnounceContract.PREF_TTS_VOICE, voiceName) }
                showVoiceDialog = false
            },
            onDismiss = { showVoiceDialog = false },
        )
    }

    if (showAllowlistDialog && prefs != null) {
        AllowlistPickerDialog(
            apps = candidateApps,
            allowedPackages = allowedPackages,
            onToggle = { pkg, checked ->
                val updated = if (checked) allowedPackages + pkg else allowedPackages - pkg
                allowedPackages = updated
                prefs.edit {
                    putString(AnnounceContract.PREF_ALLOWED_PACKAGES, AnnounceContract.encodePackageSet(updated))
                    putBoolean(AnnounceContract.PREF_ALLOWED_CONFIGURED, true)
                }
            },
            onResetDefaults = {
                val defaults = defaultInstalledMusicPackages(candidateApps)
                allowedPackages = defaults
                prefs.edit {
                    putString(AnnounceContract.PREF_ALLOWED_PACKAGES, AnnounceContract.encodePackageSet(defaults))
                    putBoolean(AnnounceContract.PREF_ALLOWED_CONFIGURED, true)
                }
            },
            onDismiss = { showAllowlistDialog = false },
        )
    }
}

private fun appendToken(current: String, token: String): String {
    if (current.isBlank()) return token
    return if (current.endsWith(" ")) "$current$token" else "$current $token"
}

@Composable
private fun StatusCard(
    service: XposedService?,
    systemUiScoped: Boolean,
    feedback: String?,
    onRequestScope: () -> Unit,
) {
    val containerColor = when {
        service == null -> MaterialTheme.colorScheme.errorContainer
        !systemUiScoped -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                service == null -> {
                    Text(
                        stringResource(R.string.status_xposed_inactive),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(R.string.status_xposed_inactive_desc),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                !systemUiScoped -> {
                    Text(
                        stringResource(R.string.status_scope_missing),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(R.string.status_scope_missing_desc),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = onRequestScope) {
                        Text(stringResource(R.string.action_request_scope))
                    }
                }
                else -> {
                    Text(
                        stringResource(R.string.status_active_ready),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            feedback?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun EnginePickerDialog(
    engines: List<EngineOption>,
    selectedEngine: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tts_engine_label)) },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                item {
                    DialogRadioRow(
                        title = stringResource(R.string.tts_engine_default),
                        subtitle = null,
                        selected = selectedEngine.isBlank(),
                        onClick = { onSelect("") },
                    )
                }
                items(engines, key = { it.packageName }) { engine ->
                    DialogRadioRow(
                        title = engine.label,
                        subtitle = engine.packageName,
                        selected = selectedEngine == engine.packageName,
                        onClick = { onSelect(engine.packageName) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}

@Composable
private fun VoicePickerDialog(
    voices: List<VoiceOption>,
    selectedVoice: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(voices, query) {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) voices
        else voices.filter {
            it.displayLabel.lowercase(Locale.ROOT).contains(q) ||
                it.name.lowercase(Locale.ROOT).contains(q) ||
                it.localeTag.lowercase(Locale.ROOT).contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tts_voice_label)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.tts_voice_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (voices.isEmpty()) {
                    Text(
                        stringResource(R.string.tts_voice_empty),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 340.dp)) {
                        item {
                            DialogRadioRow(
                                title = stringResource(R.string.tts_voice_default),
                                subtitle = null,
                                selected = selectedVoice.isBlank(),
                                onClick = { onSelect("") },
                            )
                        }
                        items(filtered, key = { it.name }) { voice ->
                            DialogRadioRow(
                                title = voice.displayLabel,
                                subtitle = "${voice.localeTag} · ${voice.name}",
                                selected = selectedVoice == voice.name,
                                onClick = { onSelect(voice.name) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}

@Composable
private fun DialogRadioRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.padding(start = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun sortVoices(voices: Set<Voice>): List<VoiceOption> {
    val defaultLang = Locale.getDefault().language
    return voices
        .sortedWith(
            compareByDescending<Voice> { it.locale.language == defaultLang }
                .thenByDescending { it.locale.language == "zh" }
                .thenBy { it.isNetworkConnectionRequired }
                .thenBy { it.locale.toLanguageTag() }
                .thenBy { it.name }
        )
        .map { voice ->
            val tag = voice.locale.toLanguageTag()
            val display = "${voice.locale.displayName.ifBlank { tag }} · ${voice.name}"
            VoiceOption(name = voice.name, displayLabel = display, localeTag = tag)
        }
}

@Composable
private fun AllowlistPickerDialog(
    apps: List<AppOption>,
    allowedPackages: Set<String>,
    onToggle: (String, Boolean) -> Unit,
    onResetDefaults: () -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val sortedAndFiltered = remember(apps, allowedPackages, query) {
        val q = query.trim().lowercase(Locale.ROOT)
        apps.filter {
            q.isEmpty() ||
                it.label.lowercase(Locale.ROOT).contains(q) ||
                it.packageName.lowercase(Locale.ROOT).contains(q)
        }.sortedWith(
            compareByDescending<AppOption> { it.packageName in allowedPackages }
                .thenByDescending { it.isAudioApp }
                .thenBy { it.label.lowercase(Locale.ROOT) }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.allowlist_section_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.allowlist_search_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(sortedAndFiltered, key = { it.packageName }) { app ->
                        val checked = app.packageName in allowedPackages
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggle(app.packageName, !checked) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { onToggle(app.packageName, it) },
                            )
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Text(app.label, style = MaterialTheme.typography.bodyMedium)
                                val sub = if (app.isAudioApp) {
                                    "${stringResource(R.string.allowlist_audio_badge)} · ${app.packageName}"
                                } else {
                                    app.packageName
                                }
                                Text(
                                    sub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onResetDefaults) {
                Text(stringResource(R.string.allowlist_reset_default))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}

private fun loadCandidateApps(context: Context): List<AppOption> {
    val pm = context.packageManager
    val discovered = LinkedHashMap<String, AppOption>()

    fun record(pkg: String?, appInfo: ApplicationInfo?) {
        if (pkg.isNullOrBlank() || pkg == context.packageName || pkg == AnnounceContract.SYSTEM_UI_PACKAGE) {
            return
        }
        val info = appInfo ?: runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return
        val label = runCatching { pm.getApplicationLabel(info).toString() }
            .getOrDefault(pkg)
            .ifBlank { pkg }
        val isAudio = pkg in AnnounceContract.DEFAULT_MUSIC_PACKAGES ||
            info.category == ApplicationInfo.CATEGORY_AUDIO
        val prev = discovered[pkg]
        if (prev == null) {
            discovered[pkg] = AppOption(pkg, label, isAudio)
        } else if (isAudio && !prev.isAudioApp) {
            discovered[pkg] = prev.copy(isAudioApp = true)
        }
    }

    val mediaIntent = Intent("android.media.browse.MediaBrowserService")
    runCatching {
        pm.queryIntentServices(mediaIntent, PackageManager.MATCH_ALL)
    }.getOrDefault(emptyList()).forEach { resolveInfo ->
        val svc = resolveInfo.serviceInfo
        record(svc?.packageName, svc?.applicationInfo)
    }

    val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    runCatching {
        pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
    }.getOrDefault(emptyList()).forEach { resolveInfo ->
        val act = resolveInfo.activityInfo
        record(act?.packageName, act?.applicationInfo)
    }

    return discovered.values.toList()
}

private fun defaultInstalledMusicPackages(apps: List<AppOption>): Set<String> {
    val installedAudio = apps.filter { it.isAudioApp }.mapTo(LinkedHashSet()) { it.packageName }
    return if (installedAudio.isNotEmpty()) installedAudio else AnnounceContract.DEFAULT_MUSIC_PACKAGES
}
