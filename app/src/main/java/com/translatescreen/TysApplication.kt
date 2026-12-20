package com.translatescreen

import android.app.Application
import com.translatescreen.packs.PackManager
import com.translatescreen.pipeline.OfflineTranslator
import com.translatescreen.pipeline.PipelineTelemetry

class TysApplication : Application() {
    @Volatile var activityVisible: Boolean = false
    lateinit var packManager: PackManager
        private set
    private val translatorDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) { OfflineTranslator(packManager, this, telemetry) }
    val translator: OfflineTranslator by translatorDelegate
    fun closeTranslatorIfInitialized() { if (translatorDelegate.isInitialized()) translator.close() }
    val telemetry = PipelineTelemetry()

    override fun onCreate() {
        super.onCreate()
        packManager = PackManager(this)
        val nnapiReported = android.os.Build.VERSION.SDK_INT >= 27 && packageManager.hasSystemFeature("android.hardware.neuralnetworks")
        val soc = if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MODEL.takeIf { it.isNotBlank() } ?: android.os.Build.HARDWARE else android.os.Build.HARDWARE
        telemetry.update {
            copy(
                activeBackend = "Translation model not initialized; Rust image kernels use CPU",
                acceleratorAvailability = "SoC: ${soc.take(80)}; NNAPI ${if (nnapiReported) "feature reported" else "not reported"}; GPU identity/utilization unavailable"
            )
        }
    }
}
