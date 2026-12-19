package com.personalassistant

import android.app.Activity
import android.media.*
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

const val HAS_NATIVE = true

class Voice(private val activity: Activity, val status: (String) -> Unit, val transcript: (String) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val worker = Mutex()
    private val root = File(activity.noBackupFilesDir, "models/speech")
    private var job: Job? = null
    @Volatile private var recording = false

    private fun runVoice(block: suspend () -> Unit) {
        stop()
        if (!root.isDirectory) {
            status("Import the speech pack in Models first.")
            return
        }
        job = scope.launch {
            val task = currentCoroutineContext().job
            try {
                worker.withLock { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnsatisfiedLinkError) {
                activity.runOnUiThread { if (task === job) status("Native speech library unavailable.") }
            } catch (e: Exception) {
                activity.runOnUiThread { if (task === job) status(e.message ?: "Speech failed.") }
            }
        }
    }

    fun listen() {
        if (recording) {
            recording = false
            status("Transcribing…")
            return
        }
        runVoice {
            val task = currentCoroutineContext().job
            val rate = 16000
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(min > 0) { "No compatible microphone." }
            val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(8192, min))
            val pcm = ShortArray(15 * rate)
            var length = 0
            try {
                mic.startRecording()
                recording = true
                activity.runOnUiThread { if (task === job) status("Listening… Tap Speak again to finish.") }
                while (recording && length < pcm.size) {
                    task.ensureActive()
                    val read = mic.read(pcm, length, minOf(800, pcm.size - length))
                    check(read > 0) { "No audio input." }
                    length += read
                }
            } finally {
                recording = false
                mic.release()
            }
            task.ensureActive()
            val config = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = "$root/asr/encoder.onnx", decoder = "$root/asr/decoder.onnx", joiner = "$root/asr/joiner.onnx"),
                tokens = "$root/asr/tokens.txt", numThreads = 2, modelType = "transducer")
            val asr = OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = config))
            try {
                val stream = asr.createStream()
                try {
                    stream.acceptWaveform(FloatArray(length) { pcm[it] / 32768f }, rate)
                    asr.decode(stream)
                    val text = asr.getResult(stream).text.trim()
                    require(text.isNotEmpty()) { "No speech detected." }
                    activity.runOnUiThread { if (task === job) transcript(text) }
                } finally { stream.release() }
            } finally { asr.release() }
        }
    }

    fun speak(text: String) = runVoice {
        val vits = OfflineTtsVitsModelConfig(model = "$root/tts/voice.onnx", tokens = "$root/tts/tokens.txt",
            dataDir = "$root/tts/espeak-ng-data")
        val tts = OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(vits = vits, numThreads = 2)))
        val sound = try { tts.generate(text.take(1024)) } finally { tts.release() }
        currentCoroutineContext().ensureActive()
        val track = AudioTrack.Builder()
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sound.sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
            .setBufferSizeInBytes(maxOf(16384, AudioTrack.getMinBufferSize(sound.sampleRate,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT))).build()
        try {
            track.play()
            var offset = 0
            while (offset < sound.samples.size) {
                currentCoroutineContext().ensureActive()
                val n = track.write(sound.samples, offset, minOf(2048, sound.samples.size - offset), AudioTrack.WRITE_BLOCKING)
                check(n > 0) { "Playback failed." }
                offset += n
            }
            while (track.playbackHeadPosition < offset) delay(20)
        } finally { track.release() }
    }

    fun stop() { recording = false; job?.cancel(); job = null }
    fun close() { stop(); scope.cancel() }
}
