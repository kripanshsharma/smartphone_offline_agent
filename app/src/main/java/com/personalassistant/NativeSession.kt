package com.personalassistant

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File

class NativeSession(
    private val folder: File,
    private val profile: VisionProfile,
    private val settings: InferenceSettings,
) : VisionSession {
    private var handle = 0L
    private external fun prepare(model: String, projector: String, prompt: ByteArray, image: ByteArray?,
                                 threads: Int, context: Int, limit: Int): Long
    private external fun next(handle: Long): ByteArray?
    private external fun release(handle: Long)

    override fun generate(question: Question) = flow {
        check(handle == 0L)
        try {
            System.loadLibrary("pocket")
        } catch (error: UnsatisfiedLinkError) {
            throw IllegalStateException("Native inference library unavailable on this device.", error)
        }
        handle = prepare(File(folder, profile.languageFile).path, File(folder, profile.projectorFile).path,
            question.text.toByteArray(), question.jpeg, settings.threads, settings.contextTokens, settings.maxOutputTokens)
        check(handle != 0L) { "Model initialization failed." }
        val pending = ByteArrayOutputStream()
        for (index in 0 until settings.maxOutputTokens) {
            currentCoroutineContext().ensureActive()
            pending.write(next(handle) ?: break)
            // A Unicode character can span multiple token pieces.
            val text = pending.toString("UTF-8")
            if (!text.endsWith('\uFFFD')) {
                emit(text)
                pending.reset()
            }
        }
        if (pending.size() > 0) emit(pending.toString("UTF-8"))
    }

    override fun close() {
        if (handle != 0L) release(handle)
        handle = 0L
    }
}
