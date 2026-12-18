package com.example.carwithin

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Android TTS adapter. Lifecycle is owned by the Compose page; renderers never call speech. */
internal class NiuRideVoiceController(context: Context) {
    private val app = context.applicationContext
    private var tts: TextToSpeech? = null
    private var ready = false
    private var released = false
    private var pending: String? = null
    private var utterance = 0

    init {
        tts = TextToSpeech(app) { status ->
            if (released) return@TextToSpeech
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                val engine = tts ?: return@TextToSpeech
                val result = runCatching { engine.setLanguage(Locale.SIMPLIFIED_CHINESE) }
                    .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    runCatching { engine.setLanguage(Locale.CHINESE) }
                }
                runCatching { engine.setSpeechRate(1.0f) }
                val text = pending
                pending = null
                if (!text.isNullOrBlank()) speakNow(text)
            }
        }
    }

    private fun speakNow(text: String) {
        val engine = tts ?: return
        if (!ready || released) return
        utterance++
        runCatching { engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "niu-nav-$utterance") }
    }

    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || released) return
        if (!ready) {
            pending = clean
            return
        }
        speakNow(clean)
    }

    fun stop() {
        pending = null
        if (!released) runCatching { tts?.stop() }
    }

    fun shutdown() {
        if (released) return
        released = true
        pending = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }
}

/** Single speech owner shared by preview and instrument; gates on active navigation, fix and voice switch. */
internal class NiuRideVoiceHost(context: Context) {
    private val app = context.applicationContext
    private val guide = NiuVoiceGuide()
    private var controller: NiuRideVoiceController? = null

    fun update(input: NiuVoiceInput) {
        if (!input.enabled || !input.navigationActive || !input.permissionGranted) {
            controller?.stop()
            guide.reset()
            return
        }
        val follow = input.follow
        val canSpeak = input.hasRecentFix && input.route != null && follow != null && !follow.offRoute
        if (!canSpeak) {
            controller?.stop()
            if (input.route == null) guide.reset()
            return
        }
        val cue = guide.next(input) ?: return
        val tts = controller ?: NiuRideVoiceController(app).also { controller = it }
        tts.speak(cue.text)
    }

    fun stop() {
        controller?.stop()
    }

    fun reset() {
        controller?.stop()
        guide.reset()
    }

    fun shutdown() {
        controller?.shutdown()
        controller = null
        guide.reset()
    }
}
