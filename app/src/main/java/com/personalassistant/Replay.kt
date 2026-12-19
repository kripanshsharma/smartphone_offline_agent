package com.personalassistant

import kotlinx.coroutines.CancellationException

data class ReplayCase(val id: String, val question: Question)

data class ReplayResult(
    val caseId: String,
    val profile: VisionProfile,
    val firstTextMs: Long?,
    val elapsedMs: Long,
    val error: String?,
)

/** Replay fixed questions through an isolated assistant for one profile. Score answers separately. */
suspend fun replay(
    assistant: Assistant,
    cases: List<ReplayCase>,
    onAnswer: (String, String) -> Unit,
): List<ReplayResult> {
    val profile = assistant.selected
    return cases.map { case ->
        val start = System.nanoTime()
        fun elapsed() = (System.nanoTime() - start) / 1_000_000
        var firstText: Long? = null
        val answer = StringBuilder()
        val error = try {
            assistant.ask(case.question).collect { chunk ->
                if (firstText == null && chunk.isNotBlank()) firstText = elapsed()
                answer.append(chunk)
            }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            failure.javaClass.simpleName
        }
        val result = ReplayResult(case.id, profile, firstText, elapsed(), error)
        if (error == null) onAnswer(case.id, answer.toString())
        result
    }
}

fun metricsCsv(rows: List<ReplayResult>): String = buildString {
    appendLine("case_id,model,first_text_ms,elapsed_ms,error")
    rows.forEach {
        appendLine("${it.caseId},${it.profile.id},${it.firstTextMs ?: ""},${it.elapsedMs},${it.error.orEmpty()}")
    }
}
