package com.example.momoguard

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * One-tap Twi audio alert player for Danger warnings (Proposal 3).
 *
 * Reads the Danger rule aloud in Twi for users who find reading hard or are under pressure during
 * a live scam call. Attempts an Akan/Twi TTS voice first and falls back cleanly to Ghanaian English
 * / device default TTS so playback always works during prototype testing. Native-speaker recorded
 * Twi clips can later drop straight in ahead of TTS synthesis.
 */
class TwiAudioAlertPlayer(
    context: Context,
    private var onSpeakingChanged: ((Boolean) -> Unit)? = null
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pendingText: String? = null
    @Volatile
    private var speaking = false

    fun setOnSpeakingChangedListener(listener: ((Boolean) -> Unit)?) {
        onSpeakingChanged = listener
    }

    fun speakDanger(scamType: ScamType, customTwiText: String? = null) {
        val text = customTwiText?.takeIf { it.isNotBlank() }
            ?: scamType.rule(twi = true).ifBlank { ScamType.CATEGORICAL_RULE_TWI }
        speakText(text)
    }

    fun speakText(text: String) {
        if (text.isBlank()) return
        if (tts == null) {
            pendingText = text
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    configureVoice(tts)
                    ready = true
                    pendingText?.let { queued ->
                        pendingText = null
                        utterNow(queued)
                    }
                } else {
                    ready = false
                    pendingText = null
                    updateSpeaking(false)
                }
            }
            return
        }

        if (ready) {
            utterNow(text)
        } else {
            pendingText = text
        }
    }

    fun stop() {
        pendingText = null
        runCatching { tts?.stop() }
        updateSpeaking(false)
    }

    fun release() {
        onSpeakingChanged = null
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }

    fun isSpeaking(): Boolean = speaking

    private fun configureVoice(engine: TextToSpeech?) {
        if (engine == null) return
        val preferredLocales = listOf(
            Locale("ak", "GH"),
            Locale("tw", "GH"),
            Locale("en", "GH"),
            Locale.UK,
            Locale.US
        )
        for (locale in preferredLocales) {
            val availability = engine.isLanguageAvailable(locale)
            if (availability >= TextToSpeech.LANG_AVAILABLE) {
                engine.language = locale
                break
            }
        }
        engine.setSpeechRate(0.92f)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = updateSpeaking(true)
            override fun onDone(utteranceId: String?) = updateSpeaking(false)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = updateSpeaking(false)
            override fun onError(utteranceId: String?, errorCode: Int) = updateSpeaking(false)
        })
    }

    private fun utterNow(text: String) {
        val engine = tts ?: return
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        updateSpeaking(true)
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, UTTERANCE_ID)
        if (result == TextToSpeech.ERROR) {
            updateSpeaking(false)
        }
    }

    private fun updateSpeaking(isNowSpeaking: Boolean) {
        if (speaking == isNowSpeaking) return
        speaking = isNowSpeaking
        mainHandler.post {
            onSpeakingChanged?.invoke(isNowSpeaking)
        }
    }

    private companion object {
        const val UTTERANCE_ID = "momoguard_twi_alert"
    }
}
