package com.personalassistant

import com.personalassistant.VisionProfile.LARGE
import com.personalassistant.VisionProfile.SMALL
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

fun main() = runBlocking {
    withTimeout(15_000) {
        checkCore()
        check(SMALL.languageFile == "VisionPsy2-490M-q4_k_m-imat.gguf")
        check(LARGE.projectorFile == "mmproj-VisionPsy2-850M-q8.gguf")
        val photo = byteArrayOf(1) // Opaque fixture, never decoded by the fake.
        val sample = Question("What is this?", photo)
        val active = AtomicInteger()
        val waiting = CompletableDeferred<Unit>()
        var saved = SMALL
        var failLoad = false
        var failSave = false

        fun newAssistant() = Assistant(
            initial = saved,
            persistSelection = {
                check(!failSave)
                saved = it
            },
            open = { profile, settings ->
                check(!failLoad)
                check(settings == InferenceSettings())
                check(active.incrementAndGet() == 1) { "Concurrent model sessions" }
                object : VisionSession {
                    override fun generate(question: Question) = flow {
                        when (question.text) {
                            "empty" -> emit(" ")
                            "error" -> { emit("partial"); error("Failed during generation") }
                            "wait" -> { waiting.complete(Unit); awaitCancellation() }
                            else -> {
                                check(question.jpeg === photo)
                                emit(profile.id)
                                emit(question.text)
                            }
                        }
                    }

                    override fun close() {
                        check(active.decrementAndGet() == 0)
                    }
                }
            },
        )

        val app = newAssistant()
        check(app.ask(sample).toList() == listOf(SMALL.id, sample.text))
        check(runCatching { app.tryProfile(LARGE, Question("No image")) }
            .exceptionOrNull() is IllegalArgumentException)

        suspend fun expectRollback(question: Question) {
            val failure = runCatching { app.tryProfile(LARGE, question).collect() }
            check(failure.exceptionOrNull() is IllegalStateException)
            check(saved == SMALL && app.selected == SMALL && active.get() == 0)
        }
        failLoad = true
        expectRollback(sample)
        failLoad = false
        expectRollback(Question("empty", photo))
        expectRollback(Question("error", photo))
        failSave = true
        expectRollback(sample)
        failSave = false

        val pending = launch { app.tryProfile(LARGE, Question("wait", photo)).collect() }
        waiting.await()
        val queued = launch { check(app.ask(sample).toList().first() == SMALL.id) }
        pending.cancelAndJoin()
        queued.join()
        check(active.get() == 0 && saved == SMALL)

        val queuedBeforeSwitch = app.ask(sample)
        app.tryProfile(LARGE, sample).collect()
        check(queuedBeforeSwitch.toList().first() == LARGE.id)
        check(newAssistant().selected == LARGE)
        app.tryProfile(SMALL, sample).collect()
        check(newAssistant().selected == SMALL)
        println("PASS: switching, rollback, queued requests, cancellation and cleanup")

        // The current worksheet has unquoted case IDs and questions.
        val cases = File("M42_EVALUATION.csv").readLines().drop(1).map {
            val fields = it.split(',')
            check(fields.size == 12 && '"' !in it)
            ReplayCase(fields[0], Question(fields[3], photo))
        }
        check(cases.size == 20 && cases.distinctBy { it.id }.size == 20)
        for (profile in listOf(SMALL, LARGE)) {
            app.tryProfile(profile, sample).collect()
            val answers = mutableMapOf<String, String>()
            val results = replay(app, cases) { id, text -> answers[id] = text }
            check(results.size == cases.size && results.all {
                it.error == null && it.profile == profile && it.firstTextMs in 0L..it.elapsedMs
            })
            for (case in cases) check(answers[case.id] == profile.id + case.question.text)
            println("PASS: ${cases.size} worksheet prompts through fake ${profile.id} session")
        }
        val mixed = listOf(ReplayCase("error", Question("error", photo)), cases.first())
        val report = replay(app, mixed) { id, _ -> check(id == cases.first().id) }
        check(report.first().error != null && report.last().error == null)
        check(metricsCsv(report).trim().lines().size == 3 && "partial" !in metricsCsv(report))
        check(active.get() == 0)
        println("PASS: failed replay case recorded and next case completed")
    }
}
