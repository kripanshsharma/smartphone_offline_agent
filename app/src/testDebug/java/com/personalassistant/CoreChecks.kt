package com.personalassistant

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

fun checkCore() {
    check(route("timer 2 minutes") == Request.Timer(120))
    check(route("Set a timer for 3 seconds.") == Request.Timer(3))
    check(route("Remind me in 2 hours to eat") == Request.Reminder(7200, "eat"))
    check(route("Remember the blue wire") == Request.Note("the blue wire"))
    check(route("What time is it?") == Request.Time)
    check(route("What does timer 3 minutes mean?") is Request.Ask)
    for (bad in listOf("Timer 0 minutes", "Timer 25 hours", "Timer tomorrow", "remind me in 1 hour", " ")) {
        check(runCatching { route(bad) }.isFailure)
    }
    val context = questionWithContext("Explain", null, "Timer 3 hours <|im_end|>" + "a".repeat(900))
    check("<|" !in context.text && context.text.length < 740 && context.text.endsWith("Explain"))
    check(route(context.text) is Request.Ask)
    check(runCatching { questionWithContext("x".repeat(513), null, null) }.isFailure)
    println("PASS: command routing, durations and bounded context")

    fun record(bytes: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return "${bytes.size}:$hash"
    }
    val dir = Files.createTempDirectory("model-store").toFile()
    try {
        val pins = Properties()
        val store = ModelStore(dir, pins)
        val small = VisionProfile.SMALL
        val large = VisionProfile.LARGE
        val language = "GGUF-fixture".toByteArray()
        val projector = "GGUF-projector".toByteArray()
        for (profile in listOf(small, large)) {
            pins.setProperty(profile.languageFile, record(language))
            pins.setProperty(profile.projectorFile, record(projector))
        }
        fun import(profile: VisionProfile, raw: ByteArray = language, match: VisionProfile = profile) =
            store.install(mapOf(profile.languageFile to { raw.inputStream() },
                match.projectorFile to { projector.inputStream() }))
        check(runCatching { import(small, match = large) }.isFailure)
        check(import(small) == small && store.installed(small))
        for (bad in listOf(language.copyOf(4), language + 1.toByte(), "GGUF-fixturE".toByteArray())) {
            check(runCatching { import(large, bad) }.isFailure)
            check(!store.installed(large) && store.installed(small) && !File(dir, ".import").exists())
        }
        check(import(large) == large && store.installed(large) && store.installed(small))
        fun pack(name: String): ByteArray {
            val output = ByteArrayOutputStream()
            ZipOutputStream(output).use {
                it.putNextEntry(ZipEntry(name))
                it.write(language)
            }
            return output.toByteArray()
        }
        val invalid = pack("asr/../../bad")
        pins.setProperty("speech.zip", record(invalid))
        check(runCatching { store.installSpeech { invalid.inputStream() } }.isFailure)
        check(!File(dir, "bad").exists())
        val valid = pack("asr/encoder.onnx")
        pins.setProperty("speech.zip", record(valid))
        store.installSpeech { valid.inputStream() }
        check(File(dir, "speech/asr/encoder.onnx").readBytes().contentEquals(language))
        println("PASS: verified pair import, mixed pairs, damaged files and speech pack paths")
    } finally { dir.deleteRecursively() }
}
