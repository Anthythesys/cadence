package com.cadence.app.source.genre

import kotlinx.serialization.Serializable

/**
 * Result of a genre classification attempt.
 * Shared between [ITunesGenreSource], [GenreResolver], and the audio classifier hook.
 */
@Serializable
data class GenreGuess(
    val genre: String,
    val source: String,    // "manual" | "itunes" | "audio" | "catalog"
    val confidence: Float  // 0..1
)