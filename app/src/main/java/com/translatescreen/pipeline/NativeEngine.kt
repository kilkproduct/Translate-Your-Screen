package com.translatescreen.pipeline

import androidx.annotation.Keep

/**
 * JNI surface of the Rust translation engine (`tys_core`). The Rust side
 * loads libonnxruntime.so dynamically from [dylibPath] (the .so the
 * onnxruntime-android AAR ships into `nativeLibraryDir`), so no Kotlin code
 * links against the ORT Java API anymore.
 */
@Keep
internal object NativeEngine {
    init {
        System.loadLibrary("tys_core")
    }

    /**
     * Creates an engine for the pack directory (format decided from
     * pack.json). Returns an opaque handle, or 0 after throwing
     * IllegalArgumentException with the native failure message.
     */
    @Keep
    external fun engineCreate(packDir: String, dylibPath: String, numThreads: Int): Long

    /**
     * Translates one sentence. Returns JSON
     * `{text, encodeMs, beamMs, steps, sourceTokens, outputTokens}`;
     * throws IllegalArgumentException on failure.
     */
    @Keep
    external fun engineTranslate(handle: Long, text: String): String

    /** Releases the engine. Passing 0 is a no-op. */
    @Keep
    external fun engineClose(handle: Long)

    /**
     * Install-time validation of a Marian pack (config + tokenizer cross
     * checks + all three graphs opened). Returns JSON
     * `{numBeams, maxLength}` for pack.json synthesis.
     */
    @Keep
    external fun probeMarian(packDir: String, dylibPath: String): String

    /**
     * Install-time validation of a legacy wordpiece pack: full load and
     * exact graph-name contract check. Returns the backend name.
     */
    @Keep
    external fun probeLegacy(
        packDir: String,
        dylibPath: String,
        inputIdsName: String,
        attentionMaskName: String,
        outputLogitsName: String,
    ): String

    /** Absolute path of the bundled libonnxruntime.so for this device. */
    fun dylibPath(context: android.content.Context): String =
        context.applicationInfo.nativeLibraryDir + "/libonnxruntime.so"
}
