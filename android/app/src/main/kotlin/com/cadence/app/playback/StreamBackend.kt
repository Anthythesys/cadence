package com.cadence.app.playback

/**
 * Interface for a real InnerTube/YouTube backend that can resolve video streams.
 */
interface StreamBackend {

    /**
     * Resolve a video stream.
     * @param videoId         YouTube video ID.
     * @param freshNonce      A fresh nonce for the request.
     * @param excludedClients Set of client names known to fail for this video.
     * @return [Resolution] on success, or throws [NoPlayableStreamException].
     */
    suspend fun resolve(
        videoId: String,
        freshNonce: String,
        excludedClients: Set<String>
    ): Resolution

    /** Refresh credentials after a stream rejection. */
    suspend fun refreshAfterStreamRejection()

    data class Resolution(
        val url: String,
        val client: String,
        val expiresAtMillis: Long,
        val headers: Map<String, String> = emptyMap(),
        val loudnessDb: Double? = null
    )
}

/** Thrown by [StreamBackend.resolve] when no stream can be obtained. */
class NoPlayableStreamException(val reason: String) : RuntimeException(reason)

/** Tracks which clients have failed per video ID. */
interface ClientFailureStore {
    fun failedClients(videoId: String): Set<String>
    fun clear(videoId: String)
    fun markFailed(videoId: String, client: String)
}

/** Refresher of credentials after stream rejection. */
interface CredentialRefresher {
    suspend fun refreshAfterStreamRejection()
}
