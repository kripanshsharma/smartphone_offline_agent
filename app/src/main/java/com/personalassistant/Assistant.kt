package com.personalassistant

import java.io.Closeable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class VisionProfile(val id: String) {
    SMALL("VisionPsy2-490M"),
    LARGE("VisionPsy2-850M");

    val languageFile get() = "$id-q4_k_m-imat.gguf"
    val projectorFile get() = "mmproj-$id-q8.gguf"
}

data class Question(val text: String, val jpeg: ByteArray? = null) {
    init {
        require(text.isNotBlank()) { "Enter a question" }
        require(jpeg == null || jpeg.isNotEmpty()) { "Empty photo" }
    }
}

data class InferenceSettings(
    val threads: Int = 2,
    val contextTokens: Int = 2048,
    val maxOutputTokens: Int = 64,
    val imageMaxSide: Int = 512,
) {
    init {
        require(threads > 0 && imageMaxSide > 0 && maxOutputTokens in 1 until contextTokens)
    }
}

/** A session owns one loaded model pair. Generation must cooperate with cancellation. */
interface VisionSession : Closeable {
    fun generate(question: Question): Flow<String>
}

class Assistant(
    private val open: (VisionProfile, InferenceSettings) -> VisionSession,
    private val persistSelection: (VisionProfile) -> Unit,
    initial: VisionProfile = VisionProfile.SMALL,
    private val settings: InferenceSettings = InferenceSettings(),
) {
    // Activity recreation must not overlap a native turn that is still unwinding.
    private companion object { val queue = Mutex() }
    @Volatile var selected = initial
        private set

    // Select the active profile inside the queue so a pending turn observes a completed switch.
    fun ask(question: Question): Flow<String> = turn(question, null)

    fun tryProfile(profile: VisionProfile, question: Question): Flow<String> {
        require(question.jpeg != null) { "Switching models requires a photo" }
        return turn(question, profile)
    }

    private fun turn(question: Question, candidate: VisionProfile?) = flow {
        queue.withLock {
            val profile = candidate ?: selected
            var hasAnswer = false
            open(profile, settings).use { session ->
                session.generate(question).collect { chunk ->
                    if (chunk.isNotBlank()) hasAnswer = true
                    emit(chunk)
                }
            }
            check(hasAnswer) { "Empty response from ${profile.id}" }
            currentCoroutineContext().ensureActive()
            // Keep the previous selection on load, generation, close or persistence failure.
            if (profile != selected) {
                persistSelection(profile)
                selected = profile
            }
        }
    }.flowOn(Dispatchers.IO)
}
