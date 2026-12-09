package io.github.soclear.songcue.service

import android.content.SharedPreferences
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal object SongCueXposedConnection : XposedServiceHelper.OnServiceListener {
    private const val TAG = "SongCueXposedConnection"
    private val currentService = MutableStateFlow<XposedService?>(null)
    val service = currentService.asStateFlow()

    init {
        // libxposed has one process-wide listener. Both app entry points share its binder.
        XposedServiceHelper.registerListener(this)
    }

    override fun onServiceBind(service: XposedService) {
        currentService.value = service
    }

    override fun onServiceDied(service: XposedService) {
        currentService.update { current -> if (current === service) null else current }
    }

    fun preferences(service: XposedService? = currentService.value): SharedPreferences? =
        runCatching { service?.getRemotePreferences(AnnounceContract.PREF_NAME) }
            .onFailure { Log.w(TAG, "Could not read LSPosed settings", it) }
            .getOrNull()
}
