package com.cadence.app.recommend

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OnnxTensor
import android.content.Context
import java.io.File

/**
 * On-device inference with ONNX Runtime Mobile for song ranking.
 *
 * Loads a `ranker.onnx` model from Android assets and exposes `topK`.
 * The model is expected to accept an INT64 tensor of shape `(1, L)` representing recent track IDs
 * and return logits of shape `(1, L, nTracks)`. The score at position `L-1` across candidates is used.
 */
class RankerRunner private constructor(
    private val environment: OrtEnvironment,
    private val session: OrtSession,
    /** Total number of candidate tracks in the candidate pool; used to extract scores. */
    val nTracks: Int = 1000,
    /** Maximum sequence length (max_len) for the model input. */
    private val maxLen: Int = 12
) {
    companion object {
        private const val INPUT_NAME = "track_ids"
        private const val OUTPUT_NAME = "logits"

        /** Create a [RankerRunner] loading [modelName] from the APK's `assets/` directory. */
        @Throws(Exception::class)
        fun fromAssets(context: Context, modelName: String = "ranker.onnx", env: OrtEnvironment? = null): RankerRunner {
            val ortEnv = env ?: OrtEnvironment.getEnvironment()
            // Load model file from assets to a temporary cache file
            // assets.open() works whether or not aapt compressed the file;
            // openFd() throws "probably compressed" for compressed assets.
            val tempFile = File(context.cacheDir, "ranker_cached_$modelName")
            if (!tempFile.exists()) {
                context.assets.open(modelName).use { input ->
                    tempFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
            }
            val session = ortEnv.createSession(tempFile.absolutePath)
            // Load manifest.json from assets to get n_tracks and max_len.
            // The asset is ~380 KB (model arrays), but only these two config scalars
            // matter, so the raw text is scanned instead of decoding the whole JSON.
            var manifestNTracks = DEFAULT_N_TRACKS
            var manifestMaxLen = DEFAULT_MAX_LEN
            try {
                context.assets.open("manifest.json").use { manifestStream ->
                    val manifestText = manifestStream.bufferedReader().use { it.readText() }
                    manifestNTracks = scanManifestInt(manifestText, "n_tracks", DEFAULT_N_TRACKS)
                    manifestMaxLen = scanManifestInt(manifestText, "max_len", DEFAULT_MAX_LEN)
                }
            } catch (e: Exception) {
                // Use defaults if manifest missing or malformed
            }
            return RankerRunner(ortEnv, session, nTracks = manifestNTracks, maxLen = manifestMaxLen)
        }

        /** Fallbacks used when manifest.json is missing, unreadable, or lacks a usable value. */
        private const val DEFAULT_N_TRACKS = 64
        private const val DEFAULT_MAX_LEN = 12

        /**
         * Read a scalar integer `"key": value` pair from raw manifest text. Returns
         * [default] if the key is absent or the value is not an integer, mirroring
         * the missing/malformed-manifest failure mode of full JSON decoding.
         */
        private fun scanManifestInt(text: String, key: String, default: Int): Int {
            val match = Regex("\"$key\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").find(text)
            val raw = match?.groupValues?.get(1) ?: return default
            val value = raw.toDoubleOrNull() ?: return default
            // Reject fractional forms (e.g. 12.0), which strict Int decoding would reject too.
            if (value != Math.floor(value) || value.isNaN() || value.isInfinite()) return default
            return value.toInt()
        }
    }

    /**
     * Returns the top-[k] candidate track IDs (as integer indices into the candidate pool),
     * excluding those already in [trackIds], using the last position in the sequence.
     *
     * If [trackIds] is empty, returns an empty list. If [k] exceeds the candidate count minus
     * played entries, returns however many are available.
     *
     * @param trackIds Recent track IDs (will be truncated to sequence length L).
     * @param k Number of recommendations to return.
     */
    fun topK(trackIds: IntArray, k: Int): List<Int> {
        if (trackIds.isEmpty()) return emptyList()
        // Truncate to the model's max_len, taking the most recent IDs (no padding)
        val ids = if (trackIds.size > maxLen) {
            trackIds.takeLast(maxLen).toIntArray()
        } else {
            trackIds
        }
        val seqLen = ids.size

        // The model expects int64 IDs. A LongBuffer is required here: a ByteBuffer
        // would be interpreted as a byte tensor (56 elements instead of 7).
        val buffer = java.nio.LongBuffer.allocate(seqLen)
        ids.forEach { buffer.put(it.toLong()) }
        buffer.flip()
        val inputTensor = OnnxTensor.createTensor(environment, buffer, longArrayOf(1L, seqLen.toLong()))

        val result = session.run(mapOf(INPUT_NAME to inputTensor))
        // OrtSession.Result.get() returns Optional<OrtValue> in recent ORT versions.
        val outputValue = (result.get(OUTPUT_NAME) as? java.util.Optional<*>)?.orElse(null)
        val tensor = outputValue as? OnnxTensor ?: run {
            result.close()
            inputTensor.close()
            return emptyList()
        }
        // ONNX Runtime exposes a FloatBuffer for float32 tensors.
        val floatBuffer = tensor.floatBuffer
        val logitsData = FloatArray(floatBuffer.remaining()).also { floatBuffer.get(it) }
        // Extract scores for the last position in the sequence (index seqLen-1)
        val startIdx = (seqLen - 1) * nTracks
        val scoredPairs = (0 until nTracks).map { i ->
            val score = if (startIdx + i < logitsData.size) logitsData[startIdx + i] else Float.NEGATIVE_INFINITY
            i to score
        }.toMutableList()
        // Sort candidates by descending score
        scoredPairs.sortByDescending { it.second }
        result.close()
        inputTensor.close()

        val playedSet = trackIds.toSet()
        return scoredPairs.filter { (id, _) -> id !in playedSet }.take(k).map { (id, _) -> id }
    }
}
