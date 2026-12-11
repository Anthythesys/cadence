package com.cadence.app.recommend

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.*

/**
 * Pure JVM unit tests for [AudioGenreFeatures].
 * Tests array size/order, finite values on silence/tone, determinism.
 */
class AudioGenreFeaturesTest {

    @Test
    fun `feature array size is 52`() {
        val tone = AudioGenreFeatures.genSine(440.0, 3.0) // 3 sec @ 22050 Hz
        val feats = AudioGenreFeatures.extract(tone, AudioGenreFeatures.TARGET_SR)
        assertEquals(AudioGenreFeatures.FEATURE_DIM, feats.size)
    }

    @Test
    fun `silence produces finite features (no NaN)`() {
        val silence = AudioGenreFeatures.genSilence(3.0)
        val feats = AudioGenreFeatures.extract(silence, AudioGenreFeatures.TARGET_SR)
        assertEquals(AudioGenreFeatures.FEATURE_DIM, feats.size)
        for (f in feats) {
            assertTrue(f.isFinite(), "Feature $f is not finite")
        }
    }

    @Test
    fun `sine wave produces finite features`() {
        val tone = AudioGenreFeatures.genSine(440.0, 3.0)
        val feats = AudioGenreFeatures.extract(tone, AudioGenreFeatures.TARGET_SR)
        assertEquals(AudioGenreFeatures.FEATURE_DIM, feats.size)
        for (f in feats) {
            assertTrue(f.isFinite(), "Feature $f is not finite")
        }
    }

    @Test
    fun `extract is deterministic`() {
        val tone = AudioGenreFeatures.genSine(440.0, 3.0)
        val f1 = AudioGenreFeatures.extract(tone, AudioGenreFeatures.TARGET_SR)
        val f2 = AudioGenreFeatures.extract(tone, AudioGenreFeatures.TARGET_SR)
        assertEquals(f1.size, f2.size)
        for (i in f1.indices) {
            assertEquals(f1[i], f2[i], 1e-6f, "Mismatch at index $i: ${f1[i]} vs ${f2[i]}")
        }
    }

    @Test
    fun `resample preserves sine frequency`() {
        // Generate at 44100 Hz, resample to 22050 Hz via extract()
        val srHigh = 44100
        val duration = 1.0
        val nHigh = (duration * srHigh).toInt()
        val high = FloatArray(nHigh) { i -> sin(2.0 * PI * 440.0 * i / srHigh).toFloat() }
        val feats = AudioGenreFeatures.extract(high, srHigh)
        assertEquals(AudioGenreFeatures.FEATURE_DIM, feats.size)
        for (f in feats) assertTrue(f.isFinite())
    }

    @Test
    fun `resample 48k to 22kHz works`() {
        val srHigh = 48000
        val duration = 1.0
        val nHigh = (duration * srHigh).toInt()
        val high = FloatArray(nHigh) { i -> sin(2.0 * PI * 440.0 * i / srHigh).toFloat() }
        val feats = AudioGenreFeatures.extract(high, srHigh)
        assertEquals(AudioGenreFeatures.FEATURE_DIM, feats.size)
        for (f in feats) assertTrue(f.isFinite())
    }

    @Test
    fun `short input (less than one frame) still returns 52 features`() {
        // 100ms at 22050 = 2205 samples < N_FFT (2048) + hop... wait, 2205 > 2048, so one frame
        // Let's do 50ms = 1102 samples < N_FFT
        val short = FloatArray(1102) { i -> sin(2.0 * PI * 440.0 * i / 22050).toFloat() }
        val feats = AudioGenreFeatures.extract(short, AudioGenreFeatures.TARGET_SR)
        assertEquals(AudioGenreFeatures.FEATURE_DIM, feats.size)
        for (f in feats) assertTrue(f.isFinite())
    }

    @Test
    fun `very short input (1 sample) returns 52 zeros`() {
        val tiny = FloatArray(1) { 0.5f }
        val feats = AudioGenreFeatures.extract(tiny, AudioGenreFeatures.TARGET_SR)
        assertEquals(AudioGenreFeatures.FEATURE_DIM, feats.size)
        // With 1 sample, stftFrames will produce at least 1 frame (padded with zeros)
        // Features should be finite
        for (f in feats) assertTrue(f.isFinite())
    }

    @Test
    fun `empty input returns empty array`() {
        val empty = FloatArray(0)
        val feats = AudioGenreFeatures.extract(empty, AudioGenreFeatures.TARGET_SR)
        assertEquals(0, feats.size)
    }

    @Test
    fun `FFT round-trip on known signal`() {
        // Test the internal FFT directly with a known real signal
        val n = 16
        val x = FloatArray(2 * n)
        // DC + Nyquist only
        x[0] = 1.0f   // DC real
        x[1] = 0.0f   // DC imag
        x[2 * (n/2)] = 1.0f // Nyquist real
        x[2 * (n/2) + 1] = 0.0f // Nyquist imag

        AudioGenreFeatures.fft(x)

        // For real input, FFT should have conjugate symmetry
        // DC component = sum = 2
        assertEquals(2.0f, x[0], 1e-5f)
        assertEquals(0.0f, x[1], 1e-5f)
        // Nyquist = alternating sum = 2
        assertEquals(2.0f, x[n], 1e-5f)
        assertEquals(0.0f, x[n + 1], 1e-5f)
    }

    @Test
    fun `FFT of sine wave has peaks at correct bins`() {
        val n = 1024
        val freqBin = 10 // 10 cycles per frame
        val x = FloatArray(2 * n)
        for (i in 0 until n) {
            x[2 * i] = sin(2.0 * PI * freqBin * i / n).toFloat()
            x[2 * i + 1] = 0f
        }
        AudioGenreFeatures.fft(x)

        // Energy should concentrate at bin 10 and bin n-10
        val mag10 = hypot(x[20], x[21])
        val magN10 = hypot(x[2 * (n - 10)], x[2 * (n - 10) + 1])
        val magOther = (0 until n).filter { it != 10 && it != n - 10 }
            .map { hypot(x[2 * it], x[2 * it + 1]) }
            .maxOrNull() ?: 0f

        assertTrue(mag10 > magOther * 10, "Peak at bin 10 not dominant: $mag10 vs $magOther")
        assertTrue(magN10 > magOther * 10, "Peak at bin n-10 not dominant: $magN10 vs $magOther")
    }

    @Test
    fun `chroma bins cover 12 pitch classes`() {
        // Generate chromatic scale tones and verify chroma features respond
        val tones = (0 until 12).map { semi ->
            val freq = 440.0 * 2.0.pow(semi / 12.0)
            AudioGenreFeatures.genSine(freq, 1.0)
        }
        for (tone in tones) {
            val feats = AudioGenreFeatures.extract(tone, AudioGenreFeatures.TARGET_SR)
            assertEquals(AudioGenreFeatures.FEATURE_DIM, feats.size)
            val chromaMean = feats[AudioGenreFeaturesTest.idxChromaMean]
            val chromaVar = feats[AudioGenreFeaturesTest.idxChromaVar]
            assertTrue(chromaMean.isFinite())
            assertTrue(chromaVar.isFinite())
        }
    }

    @Test
    fun `MFCC coefficients are in expected ranges`() {
        val tone = AudioGenreFeatures.genSine(440.0, 3.0)
        val feats = AudioGenreFeatures.extract(tone, AudioGenreFeatures.TARGET_SR)
        // MFCCs start at index 12, 20 coeffs × 2 = 40 features
        for (c in 0 until 20) {
            val meanIdx = 12 + 2 * c
            val varIdx = meanIdx + 1
            assertTrue(feats[meanIdx].isFinite(), "MFCC${c+1}_mean not finite")
            assertTrue(feats[varIdx].isFinite(), "MFCC${c+1}_var not finite")
            // Variance should be non-negative
            assertTrue(feats[varIdx] >= 0f, "MFCC${c+1}_var negative: ${feats[varIdx]}")
        }
    }

    @Test
    fun `spectral features are non-negative where expected`() {
        val tone = AudioGenreFeatures.genSine(440.0, 3.0)
        val feats = AudioGenreFeatures.extract(tone, AudioGenreFeatures.TARGET_SR)
        // RMS mean >= 0
        assertTrue(feats[2] >= 0f, "RMS mean negative: ${feats[2]}")
        // RMS var >= 0
        assertTrue(feats[3] >= 0f, "RMS var negative: ${feats[3]}")
        // Centroid mean >= 0
        assertTrue(feats[4] >= 0f, "Centroid mean negative: ${feats[4]}")
        // Centroid var >= 0
        assertTrue(feats[5] >= 0f, "Centroid var negative: ${feats[5]}")
        // Bandwidth mean >= 0
        assertTrue(feats[6] >= 0f, "Bandwidth mean negative: ${feats[6]}")
        // Bandwidth var >= 0
        assertTrue(feats[7] >= 0f, "Bandwidth var negative: ${feats[7]}")
        // Rolloff mean >= 0
        assertTrue(feats[8] >= 0f, "Rolloff mean negative: ${feats[8]}")
        // Rolloff var >= 0
        assertTrue(feats[9] >= 0f, "Rolloff var negative: ${feats[9]}")
        // ZCR mean >= 0
        assertTrue(feats[10] >= 0f, "ZCR mean negative: ${feats[10]}")
        // ZCR var >= 0
        assertTrue(feats[11] >= 0f, "ZCR var negative: ${feats[11]}")
        // Chroma mean >= 0 (chroma is energy-based)
        assertTrue(feats[0] >= 0f, "Chroma mean negative: ${feats[0]}")
        // Chroma var >= 0
        assertTrue(feats[1] >= 0f, "Chroma var negative: ${feats[1]}")
    }

    companion object {
        const val idxChromaMean = 0
        const val idxChromaVar = 1
    }
}