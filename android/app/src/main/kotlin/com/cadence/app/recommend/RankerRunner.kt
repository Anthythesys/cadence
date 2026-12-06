package com.cadence.app.recommend

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OnnxTensor
import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable private data class ManifestConfig(val n_tracks: Int = 64, val max_len: Int = 12)
@Serializable private data class Manifest(val config: ManifestConfig = ManifestConfig())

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
            // Load manifest.json from assets to get n_tracks and max_len
            var manifestNTracks = 64
            var manifestMaxLen = 12
            try {
                context.assets.open("manifest.json").use { manifestStream ->
                    val manifestText = manifestStream.bufferedReader().use { it.readText() }
                    val json = Json { ignoreUnknownKeys = true }
                    val manifest = json.decodeFromString<Manifest>(manifestText)
                    manifestNTracks = manifest.config.n_tracks
                    manifestMaxLen = manifest.config.max_len
                }
            } catch (e: Exception) {
                // Use defaults if manifest missing or malformed
            }
            return RankerRunner(ortEnv, session, nTracks = manifestNTracks, maxLen = manifestMaxLen)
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

    fun topKEmpty(k: Int): List<Int> = emptyList()
}
