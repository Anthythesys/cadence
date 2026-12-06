package com.cadence.app.util

/** Simple sealed outcome type. */
sealed class Result<out T> {
    data class Success<T>(val value: T) : Result<T>()
    data class Error<T>(val reason: String) : Result<T>()

    companion object {
        fun <T> successOf(value: T) = Success(value)
        fun <T> errorOf(reason: String) = Error<T>(reason)
    }
    val isSuccess: Boolean get() = this is Success
    val isError: Boolean get() = this is Error
    fun getOrThrow(): T = when (this) {
        is Success -> value
        is Error -> throw IllegalStateException("Result is error: $reason")
    }
}
