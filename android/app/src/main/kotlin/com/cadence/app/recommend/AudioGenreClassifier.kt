package com.cadence.app.recommend

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OnnxTensor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.max

/**
 * On-device audio genre classification using a small ONNX MLP.
 *
 * Loads `genre_classifier.onnx` and `genre_stats.json` from Android assets.
 * Decodes local audio files via MediaExtractor + MediaCodec (API 21+),
 * extracts 52-d features via [AudioGenreFeatures], normalizes with dataset statistics,
 * runs inference, and returns (genreLabel, confidence) or null on any failure.
 *
 * Usage:
 *   val classifier = AudioGenreClassifier(context.filesDir)
 *   val result = classifier.classify(audioFile) // suspend, runs on Dispatchers.IO
 *   // result?.let { (genre, conf) -> ... }
 */
class AudioGenreClassifier private constructor(
    private val ortEnv: OrtEnvironment,
    private val session: OrtSession,
    private val mean: FloatArray,
    private val std: FloatArray,
    private val labels: List<String>
) {

    companion object {
        private const val MODEL_ASSET = "genre_classifier.onnx"
        private const val STATS_ASSET = "genre_stats.json"
        private const val INPUT_NAME = "features"
        private const val OUTPUT_NAME = "logits"
        private const val MAX_DURATION_SEC = 30 // bound decode work
        private const val TARGET_SR = AudioGenreFeatures.TARGET_SR

        /**
         * Create classifier from assets. Loads model and stats, initializes ONNX session.
         * Best-effort: returns null if assets missing, model invalid, or stats malformed.
         */
        @Throws(Exception::class)
        fun fromAssets(context: Context, env: OrtEnvironment? = null): AudioGenreClassifier? {
            val ortEnv = env ?: OrtEnvironment.getEnvironment()

            // Copy model asset to cache (mirrors RankerRunner pattern)
            val modelFile = File(context.cacheDir, "genre_cached_$MODEL_ASSET")
            if (!modelFile.exists()) {
                context.assets.open(MODEL_ASSET).use { input ->
                    modelFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
            }

            // Load stats from assets
            val statsJson = context.assets.open(STATS_ASSET).bufferedReader().use { it.readText() }
            val (mean, std, labels) = parseStats(statsJson)

            val session = ortEnv.createSession(modelFile.absolutePath)
            return AudioGenreClassifier(ortEnv, session, mean, std, labels)
        }

        private fun parseStats(json: String): Triple<FloatArray, FloatArray, List<String>> {
            // Minimal JSON parsing without extra deps; stats structure is fixed.
            // Expected keys: "mean", "std", "labels", "features" (ignored)
            fun extractArray(key: String): FloatArray {
                val pattern = Regex("\"$key\"\\s*:\\s*\\[([^\\]]*)\\]")
                val match = pattern.find(json) ?: throw IllegalArgumentException("Missing $key in stats")
                val content = match.groupValues[1]
                return content.split(",").map { it.trim().toFloat() }.toFloatArray()
            }
            fun extractLabels(): List<String> {
                val pattern = Regex("\"labels\"\\s*:\\s*\\[([^\\]]*)\\]")
                val match = pattern.find(json) ?: throw IllegalArgumentException("Missing labels in stats")
                val content = match.groupValues[1]
                return content.split(",").map { it.trim().trim('"') }
            }
            val mean = extractArray("mean")
            val std = extractArray("std")
            val labels = extractLabels()
            require(mean.size == AudioGenreFeatures.FEATURE_DIM) { "mean size mismatch" }
            require(std.size == AudioGenreFeatures.FEATURE_DIM) { "std size mismatch" }
            require(labels.size == 10) { "expected 10 genre labels" }
            return Triple(mean, std, labels)
        }
    }

    /**
     * Classify a local audio file.
     *
     * @param file Audio file (any format supported by MediaExtractor: mp3, m4a, wav, flac, ogg, etc.)
     * @return Pair(genreLabel, confidence) where confidence is softmax probability in [0,1],
     *         or null on any failure (unsupported codec, decode error, bad model, cancellation).
     *         CancellationException is rethrown.
     */
    suspend fun classify(file: File): Pair<String, Float>? = withContext(Dispatchers.IO) {
        // 1. Decode to mono PCM FloatArray (first MAX_DURATION_SEC seconds)
        val pcm = decodeAudio(file) ?: return@withContext null

        // 2. Extract features
        val rawFeatures = AudioGenreFeatures.extract(pcm, TARGET_SR)
        if (rawFeatures.size != AudioGenreFeatures.FEATURE_DIM) return@withContext null

        // 3. Normalize: (x - mean) / std (clip std >= 1e-6)
        val features = FloatArray(AudioGenreFeatures.FEATURE_DIM)
        for (i in 0 until AudioGenreFeatures.FEATURE_DIM) {
            val s = max(std[i], 1e-6f)
            features[i] = (rawFeatures[i] - mean[i]) / s
        }

        // 4. Run ONNX inference
        val buffer = java.nio.FloatBuffer.wrap(features)
        val inputTensor = OnnxTensor.createTensor(ortEnv, buffer, longArrayOf(1L, AudioGenreFeatures.FEATURE_DIM.toLong()))
        val outputs = session.run(mapOf(INPUT_NAME to inputTensor))
        val outputValue = (outputs.get(OUTPUT_NAME) as? java.util.Optional<*>)?.orElse(null)
        val outputTensor = outputValue as? OnnxTensor ?: run {
            outputs.close()
            inputTensor.close()
            return@withContext null
        }

        val logitsBuffer = outputTensor.floatBuffer
        val logits = FloatArray(logitsBuffer.remaining()).also { logitsBuffer.get(it) }

        outputs.close()
        inputTensor.close()
        outputTensor.close()

        // 5. Softmax + argmax
        val (label, confidence) = softmaxArgmax(logits)
        Pair(label, confidence)
    }

    /**
     * Decode audio file to mono FloatArray at TARGET_SR.
     * Uses MediaExtractor + MediaCodec (API 21+). Limits to MAX_DURATION_SEC.
     */
    private fun decodeAudio(file: File): FloatArray? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)

            // Find audio track
            var trackIndex = -1
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIndex = i
                    break
                }
            }
            if (trackIndex == -1) return null

            extractor.selectTrack(trackIndex)
            val trackFormat = extractor.getTrackFormat(trackIndex)
            val sampleRate = trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channelCount = trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val durationUs = trackFormat.getLong(MediaFormat.KEY_DURATION, -1L)

            // Configure decoder
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return null
            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val inputBuffers = codec.inputBuffers
            val outputBuffers = codec.outputBuffers

            val pcmChunks = mutableListOf<FloatArray>()
            var totalSamples = 0
            val maxSamples = MAX_DURATION_SEC * TARGET_SR
            var sawEOS = false
            var presentationTimeUs = 0L

            while (!sawEOS && totalSamples < maxSamples) {
                // Dequeue input buffer
                val inputIndex = codec.dequeueInputBuffer(10000)
                if (inputIndex >= 0) {
                    val buffer = inputBuffers[inputIndex]
                    buffer.clear()
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        sawEOS = true
                    } else {
                        presentationTimeUs = extractor.sampleTime
                        codec.queueInputBuffer(inputIndex, 0, sampleSize, presentationTimeUs, 0)
                        extractor.advance()
                    }
                }

                // Dequeue output buffer
                val info = MediaCodec.BufferInfo()
                val outputIndex = codec.dequeueOutputBuffer(info, 10000)
                if (outputIndex >= 0) {
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        sawEOS = true
                    }
                    if (info.size > 0) {
                        val buffer = outputBuffers[outputIndex]
                        buffer.order(ByteOrder.nativeOrder())
                        // MediaCodec output is typically 16-bit PCM; convert to float [-1,1]
                        val frameCount = info.size / 2 / channelCount
                        val chunk = FloatArray(frameCount)
                        if (channelCount == 1) {
                            for (i in 0 until frameCount) {
                                val sample = buffer.getShort(i * 2)
                                chunk[i] = sample / 32768.0f
                            }
                        } else {
                            // Downmix to mono
                            for (i in 0 until frameCount) {
                                var sum = 0
                                for (ch in 0 until channelCount) {
                                    val idx = (i * channelCount + ch) * 2
                                    sum += buffer.getShort(idx)
                                }
                                chunk[i] = (sum / channelCount) / 32768.0f
                            }
                        }
                        // Resample if needed
                        val finalChunk = if (sampleRate != TARGET_SR) {
                            AudioGenreFeatures.resampleLinear(chunk, sampleRate, TARGET_SR)
                        } else chunk

                        val remaining = maxSamples - totalSamples
                        val toTake = minOf(finalChunk.size, remaining)
                        if (toTake > 0) {
                            val trimmed = finalChunk.copyOf(toTake)
                            pcmChunks.add(trimmed)
                            totalSamples += toTake
                        }
                        if (totalSamples >= maxSamples) sawEOS = true
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                } else if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // Format changed (rare mid-stream), ignore
                } else if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    // No output yet
                }
            }

            codec.stop()
            codec.release()
            extractor.release()

            if (pcmChunks.isEmpty()) return null

            // Concatenate chunks
            val result = FloatArray(totalSamples)
            var pos = 0
            for (chunk in pcmChunks) {
                System.arraycopy(chunk, 0, result, pos, chunk.size)
                pos += chunk.size
            }
            return result
        } catch (e: Exception) {
            extractor.release()
            return null
        }
    }

    /** Softmax + argmax on logits. Returns (label, probability). */
    private fun softmaxArgmax(logits: FloatArray): Pair<String, Float> {
        // Numerical stability: subtract max
        var maxLogit = Float.NEGATIVE_INFINITY
        for (v in logits) if (v > maxLogit) maxLogit = v

        var sumExp = 0.0
        val probs = FloatArray(logits.size)
        for (i in logits.indices) {
            val p = exp((logits[i] - maxLogit).toDouble())
            probs[i] = p.toFloat()
            sumExp += p
        }
        var bestIdx = 0
        var bestProb = 0.0f
        for (i in probs.indices) {
            val p = (probs[i] / sumExp).toFloat()
            if (p > bestProb) {
                bestProb = p
                bestIdx = i
            }
        }
        return labels.getOrElse(bestIdx) { "unknown" } to bestProb
    }
}