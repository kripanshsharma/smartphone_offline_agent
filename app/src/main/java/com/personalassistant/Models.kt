package com.personalassistant

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipInputStream

class ModelStore(private val root: File, private val manifest: Properties) {
    private fun spec(name: String) = manifest.getProperty(name) ?: error("Missing file record for $name.")
    // Separate revisions even if the filename and length remain identical.
    fun directory(profile: VisionProfile) = File(root, profile.id + "-" +
        listOf(profile.languageFile, profile.projectorFile).joinToString("-") { spec(it).substringAfter(':') })
    fun installed(profile: VisionProfile) = listOf(profile.languageFile, profile.projectorFile).all {
        val file = File(directory(profile), it)
        file.isFile && file.length() == spec(it).substringBefore(':').toLong()
    }

    private fun copyChecked(name: String, file: File, source: InputStream) {
        val bytes = spec(name).substringBefore(':').toLong()
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var count = 0L
        source.use { input ->
            file.outputStream().use { out ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    count += n
                    require(count <= bytes) { "Unexpected file length for $name." }
                    out.write(buffer, 0, n)
                    hash.update(buffer, 0, n)
                }
            }
        }
        val digest = hash.digest().joinToString("") { "%02x".format(it) }
        require(count == bytes && digest == spec(name).substringAfter(':')) { "Verification failed for $name." }
    }

    private fun stage(dest: File, write: (File) -> Unit) {
        root.mkdirs()
        val stage = File(root, ".import")
        stage.deleteRecursively()
        check(stage.mkdir()) { "Cannot prepare private storage." }
        try {
            write(stage)
            if (dest.exists()) dest.deleteRecursively()
            check(stage.renameTo(dest)) { "Unable to install the files." }
        } finally {
            stage.deleteRecursively()
        }
    }

    @Synchronized fun install(files: Map<String, () -> InputStream>): VisionProfile {
        val profile = VisionProfile.values().singleOrNull {
            files.keys == setOf(it.languageFile, it.projectorFile)
        } ?: error("Select a matching VisionPsy2 Q4_K_M and Q8 projector pair.")
        if (!installed(profile)) stage(directory(profile)) { dir ->
            for ((name, open) in files) {
                val file = File(dir, name)
                copyChecked(name, file, open())
                file.inputStream().use {
                    require(java.io.DataInputStream(it).readInt() == 0x47475546) { "Invalid GGUF header." }
                }
            }
        }
        return profile
    }

    @Synchronized fun installSpeech(open: () -> InputStream) {
        val dest = File(root, "speech")
        val stamp = spec("speech.zip")
        val version = File(dest, ".version")
        if (version.isFile && version.readText() == stamp) return
        stage(dest) { dir ->
            val zip = File(dir, "speech.zip")
            copyChecked(zip.name, zip, open())
            ZipInputStream(zip.inputStream().buffered()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    val target = File(dir, entry.name).canonicalFile
                    require(target.startsWith(dir.canonicalFile) && entry.name.substringBefore('/') in setOf("asr", "tts"))
                    if (entry.isDirectory) continue
                    target.parentFile!!.mkdirs()
                    target.outputStream().use { input.copyTo(it) }
                }
            }
            zip.delete()
            File(dir, ".version").writeText(stamp)
        }
    }
}
