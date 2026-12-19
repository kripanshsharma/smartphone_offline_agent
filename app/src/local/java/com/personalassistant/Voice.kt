package com.personalassistant

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.*
import android.speech.tts.TextToSpeech

const val HAS_NATIVE = false

class Voice(private val activity: Activity, val status: (String) -> Unit, val transcript: (String) -> Unit) {
    private var recognizer: SpeechRecognizer? = null
    private var ready = false
    private val tts = TextToSpeech(activity) { ready = it == TextToSpeech.SUCCESS }

    fun listen() {
        stop()
        if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(activity)) {
            status("On-device recognition unavailable. Type a question or use the full speech build.")
            return
        }
        val service = SpeechRecognizer.createOnDeviceSpeechRecognizer(activity)
        recognizer = service
        service.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) {
                if (recognizer !== service) return
                val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!text.isNullOrBlank()) transcript(text) else status("No speech detected.")
                stop()
            }
            override fun onError(error: Int) {
                if (recognizer !== service) return
                status("Offline recognition failed ($error). Check your English language pack.")
                stop()
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rms: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(results: Bundle?) = Unit
            override fun onEvent(type: Int, params: Bundle?) = Unit
        })
        status("Listening… Tap Stop to cancel.")
        service.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US"))
    }

    fun speak(text: String) {
        stop()
        val voice = if (!ready) null else tts.voices?.firstOrNull {
            it.locale.language == "en" && !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
        }
        if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS ||
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "answer") == TextToSpeech.ERROR)
            status("No offline English voice ready. Check the phone’s speech settings.")
    }

    fun stop() {
        val old = recognizer
        recognizer = null
        old?.destroy()
        tts.stop()
    }
    fun close() { stop(); tts.shutdown() }
}
