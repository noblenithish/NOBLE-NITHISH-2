package com.example.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Shared coroutine dispatcher abstraction to simplify testing and enforce
 * proper main/IO/computation separation across repositories and engines.
 */
interface AppDispatchers {
    val main: CoroutineDispatcher
    val io: CoroutineDispatcher
    val default: CoroutineDispatcher
}

class DefaultAppDispatchers : AppDispatchers {
    override val main: CoroutineDispatcher = Dispatchers.Main
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
}

/**
 * Uniform result wrapper for operations that need explicit error messaging
 * without silently swallowing failures or simulating success.
 */
sealed interface JarvisResult<out T> {
    data class Success<T>(val data: T) : JarvisResult<T>
    data class Error(val message: String, val cause: Throwable? = null) : JarvisResult<Nothing>
}
