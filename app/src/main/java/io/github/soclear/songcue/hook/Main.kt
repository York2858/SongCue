package io.github.soclear.songcue.hook

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import io.github.soclear.songcue.service.AnnounceContract

class Main : XposedModule() {
    @SuppressLint("DiscouragedPrivateApi")
    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        if (param.isSystemServer) return
        if (param.processName != AnnounceContract.SYSTEM_UI_PACKAGE) return
        // 只在 SystemUI 主进程挂钩，通过内置白名单精准筛选生效的音乐应用。
        hook(Application::class.java.getDeclaredMethod("attach", Context::class.java))
            .intercept { chain ->
                val result = chain.proceed()
                try {
                    with(chain.args[0] as Context) { SystemUiMediaCue.install() }
                } catch (e: Exception) {
                    log(Log.ERROR, "SongCue", "Cannot install SystemUI media hooks", e)
                }
                result
            }
    }
}
