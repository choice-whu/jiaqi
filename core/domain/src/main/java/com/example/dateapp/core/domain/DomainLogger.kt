package com.example.dateapp.core.domain

/**
 * Minimal logger abstraction so domain code stays Android-free.
 * Pass a no-op instance for production silence, or wire in android.util.Log for debugging.
 */
fun interface DomainLogger {
    fun debug(tag: String, message: String)

    companion object {
        val NOOP = DomainLogger { _, _ -> }
    }
}
