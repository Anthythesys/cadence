package com.cadence.app.recommend

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.ln

/**
 * Pure-Kotlin audio feature extractor matching the GTZAN/librosa feature set used to train
 * the genre_classifier.onnx model.
 *
 * Parameters (librosa defaults):
 *   - Sample rate: 22050 Hz
 *   - STFT: n_fft=2048, hop_length=512, Hann window
 *   - 128 mel bands (fmin=0, fmax=sr/2)
 *   - MFCC: 20 coefficients via DCT-II (including 0th coefficient)
 *   - Chroma: 12 pitch bins
 *   - Spectral rolloff: 0.85 threshold
 *
 * Output: FloatArray of 52 features in fixed order:
 *   [0]  chroma_stft_mean       [1]  chroma_stft_var
 *   [2]  rms_mean               [3]  rms_var
 *   [4]  spectral_centroid_mean [5]  spectral_centroid_var
 *   [6]  spectral_bandwidth_mean[7]  spectral_bandwidth_var
 *   [8]  rolloff_mean           [9]  rolloff_var
 *   [10] zero_crossing_rate_mean[11] zero_crossing_rate_var
 *   [12] mfcc1_mean             [13] mfcc1_var
 *   ...
 *   [50] mfcc20_mean            [51] mfcc20_var
 */
object AudioGenreFeatures {

    // --- Constants matching training configuration --------------------------

    const val TARGET_SR = 22050
    private const val N_FFT = 2048
    private const val HOP_LENGTH = 512
    private const val N_MELS = 128
    private const val N_MFCC = 20
    private const val N_CHROMA = 12
    private const val ROLLOFF_PERCENT = 0.85
    private const val FMIN = 0.0
    private const val FMAX = TARGET_SR / 2.0

    // Expected output size
    const val FEATURE_DIM = 52

    // Feature indices for readability
    private const val IDX_CHROMA_MEAN = 0
    private const val IDX_CHROMA_VAR = 1
    private const val IDX_RMS_MEAN = 2
    private const val IDX_RMS_VAR = 3
    private const val IDX_CENTROID_MEAN = 4
    private const val IDX_CENTROID_VAR = 5
    private const val IDX_BANDWIDTH_MEAN = 6
    private const val IDX_BANDWIDTH_VAR = 7
    private const val IDX_ROLLOFF_MEAN = 8
    private const val IDX_ROLLOFF_VAR = 9
    private const val IDX_ZCR_MEAN = 10
    private const val IDX_ZCR_VAR = 11
    private const val IDX_MFCC_START = 12 // 20 * 2 = 40 features

    /**
     * Extract 52-d feature vector from mono PCM audio.
     *
     * @param pcm Mono audio samples as FloatArray in range [-1, 1].
     * @param sampleRate Source sample rate. Resampled to 22050 Hz via linear interpolation if different.
     * @return FloatArray of size 52, or empty array if input is empty.
     */
    fun extract(pcm: FloatArray, sampleRate: Int): FloatArray {
        if (pcm.isEmpty()) return FloatArray(0)

        // 1. Resample to 22050 Hz if needed
        val audio = if (sampleRate != TARGET_SR) resampleLinear(pcm, sampleRate, TARGET_SR) else pcm

        // 2. Compute STFT frames
        val frames = stftFrames(audio)
        if (frames.isEmpty()) return FloatArray(FEATURE_DIM) // silence → zeros after normalization

        val nFrames = frames.size
        val nFreq = N_FFT / 2 + 1 // 1025

        // Pre-allocate per-frame feature arrays
        val chromaVals = FloatArray(nFrames)
        val rmsVals = FloatArray(nFrames)
        val centroidVals = FloatArray(nFrames)
        val bandwidthVals = FloatArray(nFrames)
        val rolloffVals = FloatArray(nFrames)
        val zcrVals = FloatArray(nFrames)
        val mfccVals = Array(N_MFCC) { FloatArray(nFrames) }

        // Pre-compute filterbanks and constants
        val melFilterbank = buildMelFilterbank()
        val chromaFilterbank = buildChromaFilterbank()
        val dctMatrix = buildDctMatrix(N_MFCC, N_MELS)
        val freqs = FloatArray(nFreq) { (it * TARGET_SR).toFloat() / N_FFT }
        val hannWindow = buildHannWindow()

        // Process each frame
        for (t in 0 until nFrames) {
            val frame = frames[t]
            val magnitude = FloatArray(nFreq)
            var sumSq = 0.0f

            // Compute magnitude spectrum (only positive frequencies)
            for (k in 0 until nFreq) {
                val re = frame[2 * k]
                val im = frame[2 * k + 1]
                val mag = hypot(re, im)
                magnitude[k] = mag
                sumSq += mag * mag
            }

            // RMS energy (mean square magnitude, scaled by window energy)
            val rms = sqrt(sumSq / nFreq)
            rmsVals[t] = rms

            // Spectral centroid
            var weightedFreqSum = 0.0f
            var magSum = 0.0f
            for (k in 0 until nFreq) {
                val m = magnitude[k]
                weightedFreqSum += freqs[k] * m
                magSum += m
            }
            val centroid = if (magSum > 0) weightedFreqSum / magSum else 0f
            centroidVals[t] = centroid

            // Spectral bandwidth (weighted RMS deviation from centroid)
            var bandwidthSum = 0.0f
            for (k in 0 until nFreq) {
                val m = magnitude[k]
                val diff = freqs[k] - centroid
                bandwidthSum += m * diff * diff
            }
            val bandwidth = if (magSum > 0) sqrt(bandwidthSum / magSum) else 0f
            bandwidthVals[t] = bandwidth

            // Spectral rolloff (0.85 of cumulative energy)
            var cumsum = 0.0f
            val totalEnergy = magSum
            var rolloffBin = nFreq - 1
            if (totalEnergy > 0) {
                val threshold = ROLLOFF_PERCENT * totalEnergy
                for (k in 0 until nFreq) {
                    cumsum += magnitude[k]
                    if (cumsum >= threshold) {
                        rolloffBin = k
                        break
                    }
                }
            }
            val rolloff = freqs[rolloffBin]
            rolloffVals[t] = rolloff

            // Mel spectrogram → MFCC
            val melEnergies = FloatArray(N_MELS)
            for (m in 0 until N_MELS) {
                var sum = 0.0f
                val weights = melFilterbank[m]
                for (k in 0 until nFreq) {
                    sum += weights[k] * magnitude[k]
                }
                melEnergies[m] = max(sum, 1e-10f) // log stability
            }
            // Log mel energies
            for (m in 0 until N_MELS) {
                melEnergies[m] = ln(melEnergies[m]).toFloat()
            }
            // DCT-II for MFCC (including 0th coefficient)
            for (c in 0 until N_MFCC) {
                var sum = 0.0f
                val row = dctMatrix[c]
                for (m in 0 until N_MELS) {
                    sum += row[m] * melEnergies[m]
                }
                mfccVals[c][t] = sum
            }

            // Chroma (12 bins → mean per frame)
            var chromaSum = 0.0f
            for (c in 0 until N_CHROMA) {
                var binSum = 0.0f
                val weights = chromaFilterbank[c]
                for (k in 0 until nFreq) {
                    binSum += weights[k] * magnitude[k]
                }
                chromaSum += binSum
            }
            chromaVals[t] = chromaSum / N_CHROMA

            // Zero crossing rate (from original time-domain frame, before windowing)
            // We'll compute this from the raw frame samples
            val rawFrame = getRawFrame(audio, t)
            var zcr = 0
            for (i in 1 until rawFrame.size) {
                if (rawFrame[i] * rawFrame[i - 1] < 0) zcr++
            }
            zcrVals[t] = zcr.toFloat() / rawFrame.size
        }

        // Aggregate: mean and variance across frames
        val features = FloatArray(FEATURE_DIM)

        // Chroma
        features[IDX_CHROMA_MEAN] = mean(chromaVals)
        features[IDX_CHROMA_VAR] = variance(chromaVals, features[IDX_CHROMA_MEAN])

        // RMS
        features[IDX_RMS_MEAN] = mean(rmsVals)
        features[IDX_RMS_VAR] = variance(rmsVals, features[IDX_RMS_MEAN])

        // Spectral centroid
        features[IDX_CENTROID_MEAN] = mean(centroidVals)
        features[IDX_CENTROID_VAR] = variance(centroidVals, features[IDX_CENTROID_MEAN])

        // Spectral bandwidth
        features[IDX_BANDWIDTH_MEAN] = mean(bandwidthVals)
        features[IDX_BANDWIDTH_VAR] = variance(bandwidthVals, features[IDX_BANDWIDTH_MEAN])

        // Spectral rolloff
        features[IDX_ROLLOFF_MEAN] = mean(rolloffVals)
        features[IDX_ROLLOFF_VAR] = variance(rolloffVals, features[IDX_ROLLOFF_MEAN])

        // Zero crossing rate
        features[IDX_ZCR_MEAN] = mean(zcrVals)
        features[IDX_ZCR_VAR] = variance(zcrVals, features[IDX_ZCR_MEAN])

        // MFCCs (20 coefficients × 2 = 40 features)
        for (c in 0 until N_MFCC) {
            val m = mean(mfccVals[c])
            val v = variance(mfccVals[c], m)
            features[IDX_MFCC_START + 2 * c] = m
            features[IDX_MFCC_START + 2 * c + 1] = v
        }

        return features
    }

    // ============ Internal signal processing primitives ============

    /**
     * Linear interpolation resampling.
     */
    internal fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (srcRate == dstRate) return input
        val ratio = srcRate.toDouble() / dstRate
        val outLen = (input.size / ratio).toInt()
        val output = FloatArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx = srcPos.toInt()
            val frac = (srcPos - idx).toFloat()
            if (idx + 1 < input.size) {
                output[i] = input[idx] + frac * (input[idx + 1] - input[idx])
            } else if (idx < input.size) {
                output[i] = input[idx]
            }
        }
        return output
    }

    /**
     * STFT frames using Hann window. Returns array of complex interleaved [re, im] per frame.
     * Each frame is length N_FFT, padded with zeros.
     */
    private fun stftFrames(audio: FloatArray): Array<FloatArray> {
        val window = buildHannWindow()
        val nFrames = maxOf(1, (audio.size - N_FFT) / HOP_LENGTH + 1)
        val frames = Array(nFrames) { FloatArray(2 * N_FFT) }

        for (t in 0 until nFrames) {
            val offset = t * HOP_LENGTH
            // Apply window and copy to real part
            val frame = frames[t]
            for (i in 0 until N_FFT) {
                val idx = offset + i
                frame[2 * i] = if (idx < audio.size) audio[idx] * window[i] else 0f
                frame[2 * i + 1] = 0f
            }
            // In-place FFT
            fft(frame)
        }
        return frames
    }

    /**
     * Iterative radix-2 Cooley-Tukey FFT (in-place, interleaved real/imag).
     * Input length must be power of 2.
     */
    internal fun fft(x: FloatArray) {
        val n = x.size / 2
        require(n.isPowerOfTwo()) { "FFT length must be power of 2, got $n" }

        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n - 1) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                // Swap real parts
                val tmpRe = x[2 * i]
                x[2 * i] = x[2 * j]
                x[2 * j] = tmpRe
                // Swap imag parts
                val tmpIm = x[2 * i + 1]
                x[2 * i + 1] = x[2 * j + 1]
                x[2 * j + 1] = tmpIm
            }
        }

        // Cooley-Tukey iterative
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wlenRe = cos(ang).toFloat()
            val wlenIm = sin(ang).toFloat()
            for (i in 0 until n step len) {
                var wRe = 1.0f
                var wIm = 0.0f
                val half = len shr 1
                for (j in 0 until half) {
                    val uIdx = i + j
                    val vIdx = i + j + half

                    val uRe = x[2 * uIdx]
                    val uIm = x[2 * uIdx + 1]
                    val vRe = x[2 * vIdx] * wRe - x[2 * vIdx + 1] * wIm
                    val vIm = x[2 * vIdx] * wIm + x[2 * vIdx + 1] * wRe

                    x[2 * uIdx] = uRe + vRe
                    x[2 * uIdx + 1] = uIm + vIm
                    x[2 * vIdx] = uRe - vRe
                    x[2 * vIdx + 1] = uIm - vIm

                    // Update twiddle factor
                    val nextWRe = wRe * wlenRe - wIm * wlenIm
                    val nextWIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nextWRe
                    wIm = nextWIm
                }
            }
            len = len shl 1
        }
    }

    /**
     * Hann window of length N_FFT.
     */
    private fun buildHannWindow(): FloatArray {
        return FloatArray(N_FFT) { i ->
            val v = sin(PI * i / (N_FFT - 1))
            (v * v).toFloat()
        }
    }

    /**
     * Mel filterbank: [N_MELS, n_freq] triangular filters.
     */
    private fun buildMelFilterbank(): Array<FloatArray> {
        val nFreq = N_FFT / 2 + 1
        // Hz to mel conversion (HTK formula)
        fun hzToMel(hz: Double) = 2595.0 * log10(1.0 + hz / 700.0)
        fun melToHz(mel: Double) = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

        val melMin = hzToMel(FMIN)
        val melMax = hzToMel(FMAX)
        val melPoints = DoubleArray(N_MELS + 2) { i ->
            melMin + (melMax - melMin) * i / (N_MELS + 1)
        }
        val hzPoints = DoubleArray(N_MELS + 2) { melToHz(melPoints[it]) }
        val bin = IntArray(N_MELS + 2) { floor(hzPoints[it] * N_FFT / TARGET_SR).toInt() }

        val filterbank = Array(N_MELS) { FloatArray(nFreq) }
        for (m in 1..N_MELS) {
            val left = bin[m - 1]
            val center = bin[m]
            val right = bin[m + 1]
            val weights = filterbank[m - 1]
            for (k in left until center) {
                if (center > left) weights[k] = (k - left).toFloat() / (center - left)
            }
            for (k in center until right) {
                if (right > center) weights[k] = (right - k).toFloat() / (right - center)
            }
        }
        return filterbank
    }

    /**
     * Chroma filterbank: [N_CHROMA, n_freq] mapping FFT bins to 12 pitch classes.
     * Uses the standard librosa approach: project onto 12 semitone bins cyclically.
     */
    private fun buildChromaFilterbank(): Array<FloatArray> {
        val nFreq = N_FFT / 2 + 1
        val filterbank = Array(N_CHROMA) { FloatArray(nFreq) }
        val freqs = DoubleArray(nFreq) { (it * TARGET_SR).toDouble() / N_FFT }

        // Reference: A4 = 440 Hz → MIDI note 69
        // Chroma bin = (MIDI note number) mod 12
        for (k in 1 until nFreq) { // skip DC (k=0)
            val f = freqs[k]
            if (f <= 0.0) continue
            val midi = 69.0 + 12.0 * (ln(f / 440.0) / ln(2.0))
            val midiInt = midi.roundToInt()
            val chromaBin = ((midiInt % 12) + 12) % 12
            filterbank[chromaBin][k] = 1.0f
        }
        // Normalize each chroma filter to unit L1 norm
        for (c in 0 until N_CHROMA) {
            var sum = 0.0f
            val weights = filterbank[c]
            for (k in 0 until nFreq) sum += weights[k]
            if (sum > 0) {
                for (k in 0 until nFreq) weights[k] /= sum
            }
        }
        return filterbank
    }

    /**
     * DCT-II matrix [N_MFCC, N_MELS] for MFCC computation.
     * Includes 0th coefficient (c=0).
     */
    private fun buildDctMatrix(nMfcc: Int, nMels: Int): Array<FloatArray> {
        val matrix = Array(nMfcc) { FloatArray(nMels) }
        val scale = sqrt(2.0 / nMels)
        for (k in 0 until nMfcc) {
            val row = matrix[k]
            if (k == 0) {
                // 0th coefficient: 1/sqrt(N) scaling
                val c0Scale = 1.0 / sqrt(nMels.toDouble())
                for (n in 0 until nMels) row[n] = c0Scale.toFloat()
            } else {
                for (n in 0 until nMels) {
                    row[n] = (scale * cos(PI * k * (n + 0.5) / nMels)).toFloat()
                }
            }
        }
        return matrix
    }

    /**
     * Extract raw (unwindowed) time-domain frame for ZCR computation.
     */
    private fun getRawFrame(audio: FloatArray, frameIdx: Int): FloatArray {
        val offset = frameIdx * HOP_LENGTH
        val len = minOf(N_FFT, audio.size - offset)
        val frame = FloatArray(len)
        for (i in 0 until len) frame[i] = audio[offset + i]
        return frame
    }

    // ============ Statistics helpers ============

    private fun mean(arr: FloatArray): Float {
        if (arr.isEmpty()) return 0f
        var sum = 0.0
        for (v in arr) sum += v
        return (sum / arr.size.toDouble()).toFloat()
    }

    private fun variance(arr: FloatArray, mean: Float): Float {
        if (arr.size <= 1) return 0f
        var sum = 0.0
        for (v in arr) {
            val d = v - mean
            sum += d * d
        }
        return (sum / arr.size).toFloat() // population variance (matching numpy default)
    }

    // ============ Test utilities ============

    /** Generate a sine wave at given frequency and duration. */
    internal fun genSine(freq: Double, durationSec: Double, sr: Int = TARGET_SR): FloatArray {
        val n = (durationSec * sr).toInt()
        return FloatArray(n) { i -> sin(2.0 * PI * freq * i / sr).toFloat() }
    }

    /** Generate silence. */
    internal fun genSilence(durationSec: Double, sr: Int = TARGET_SR): FloatArray {
        return FloatArray((durationSec * sr).toInt())
    }
}

private fun Int.isPowerOfTwo(): Boolean = this > 0 && (this and (this - 1)) == 0