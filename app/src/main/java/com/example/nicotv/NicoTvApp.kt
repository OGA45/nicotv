package com.example.nicotv

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.example.nicotv.diag.Diag
import com.example.nicotv.diag.DiagNames
import kotlinx.coroutines.launch

class NicoTvApp : Application(), SingletonImageLoader.Factory {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        installDiagnostics()
        // Validate the stored session in the background (never throws).
        container.appScope.launch { container.authRepository.refresh() }
    }

    /** Process start in the journal (fsynced) and a last word from uncaught exceptions. */
    private fun installDiagnostics() {
        Diag.log(
            "PROC_START",
            "version" to BuildConfig.VERSION_NAME, "code" to BuildConfig.VERSION_CODE,
            "build" to if (BuildConfig.DEBUG) "debug" else "release",
            "sdk" to android.os.Build.VERSION.SDK_INT, "device" to android.os.Build.MODEL,
        )
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            Diag.log("CRASH", "thread" to t.name, "exc" to e.javaClass.name, "msg" to e.message, "at" to e.stackTrace.firstOrNull()?.toString())
            container.journal.flush(500)
            previous?.uncaughtException(t, e)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Diag.log("TRIM_MEMORY", "level" to DiagNames.trimLevel(level))
    }

    /** Coil reuses the shared OkHttpClient; modest memory cache because the TV has a weak SoC. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { container.okHttpClient })) }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.15).build() }
            .build()
}
