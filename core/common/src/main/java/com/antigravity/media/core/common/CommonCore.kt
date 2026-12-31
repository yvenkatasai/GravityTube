package com.antigravity.media.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

interface DispatcherProvider {
    val main: CoroutineDispatcher
    val io: CoroutineDispatcher
    val default: CoroutineDispatcher
    val unconfined: CoroutineDispatcher
}

class StandardDispatcherProvider : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Main
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
    override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
}

interface AppLogger {
    fun v(tag: String, message: String)
    fun d(tag: String, message: String)
    fun i(tag: String, message: String)
    fun w(tag: String, message: String, throwable: Throwable? = null)
    fun e(tag: String, message: String, throwable: Throwable? = null)
}

class ConsoleAppLogger : AppLogger {
    override fun v(tag: String, message: String) = println("VERBOSE [$tag] $message")
    override fun d(tag: String, message: String) = println("DEBUG   [$tag] $message")
    override fun i(tag: String, message: String) = println("INFO    [$tag] $message")
    override fun w(tag: String, message: String, throwable: Throwable?) {
        println("WARN    [$tag] $message")
        throwable?.printStackTrace()
    }
    override fun e(tag: String, message: String, throwable: Throwable?) {
        System.err.println("ERROR   [$tag] $message")
        throwable?.printStackTrace()
    }
}
