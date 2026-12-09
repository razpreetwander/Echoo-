package com.echoo.app.nativefeatures

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Native Android SpeechRecognizer + TextToSpeech controller for Echoo WebView UI
 * (dictation waveform, Live Conversation mode, and message Read Aloud).
 */
class NativeVoiceController(
    context: Context,
    private val emitEvent: (String, JSONObject) -> Unit
) {
    companion object {
        private const val TAG = "EchooVoice"

        fun cleanSpeechText(text: String): String {
            return text
                .replace(Regex("```[\\s\\S]*?```"), " code block omitted. ")
                .replace(Regex("`([^`]+)`"), "$1")
                .replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)"), "$1")
                .replace(Regex("https?://\\S+"), " link ")
                .replace(Regex("[*_`#>~]+"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var recognizer: SpeechRecognizer? = null
    @Volatile
    private var sttActive = false
    @Volatile
    private var sttContinuous = true
    @Volatile
    private var sttLanguage = "en-IN"
    @Volatile
    private var lastPartial = ""

    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false
    private var pendingSpeakText: String? = null
    private var pendingSpeakLanguage: String = "en-IN"
    private var pendingUtteranceId: String? = null
    @Volatile
    private var speechRate: Float = 1.0f

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.6f, 2.0f)
        mainHandler.post { runCatching { tts?.setSpeechRate(speechRate) } }
    }

    fun startListening(language: String = "en-IN", continuous: Boolean = true) {
        sttLanguage = language.ifBlank { "en-IN" }
        sttContinuous = continuous
        sttActive = true
        lastPartial = ""
        mainHandler.post { beginListening() }
    }

    fun stopListening() {
        val leftover = lastPartial
        lastPartial = ""
        sttActive = false
        mainHandler.post { destroyRecognizer() }
        if (leftover.isNotBlank()) {
            emitEvent("sttFinal", JSONObject().put("text", leftover))
        }
        emitEvent("sttStopped", JSONObject())
    }

    fun cancelListening() {
        lastPartial = ""
        sttActive = false
        mainHandler.post { destroyRecognizer() }
        emitEvent("sttStopped", JSONObject())
    }

    fun speak(text: String, language: String = "en-IN") {
        speakQueued(text, language, flush = true, isFinal = true)
    }

    fun speakQueued(text: String, language: String = "en-IN", flush: Boolean = false, isFinal: Boolean = true) {
        val clean = cleanForSpeech(text)
        if (clean.isBlank()) {
            if (isFinal) emitEvent("ttsDone", JSONObject())
            return
        }
        mainHandler.post {
            val utteranceId = if (isFinal) UUID.randomUUID().toString() else "clause_${UUID.randomUUID()}"
            if (isFinal) {
                pendingUtteranceId = utteranceId
            }
            val engine = tts
            if (engine == null) {
                pendingSpeakText = if (flush) clean else listOfNotNull(pendingSpeakText, clean).joinToString(" ")
                pendingSpeakLanguage = language
                pendingUtteranceId = utteranceId
                tts = TextToSpeech(appContext) { status ->
                    ttsReady = status == TextToSpeech.SUCCESS
                    if (ttsReady) {
                        configureTtsListener()
                        tts?.setSpeechRate(speechRate)
                        selectBestTtsLocale(tts, pendingSpeakLanguage)
                        val pending = pendingSpeakText
                        pendingSpeakText = null
                        if (!pending.isNullOrBlank()) {
                            speakChunked(pending, pendingUtteranceId ?: utteranceId, flush = true)
                        }
                    } else {
                        pendingSpeakText = null
                        emitEvent("ttsDone", JSONObject().put("error", "TTS unavailable"))
                    }
                }
            } else if (!ttsReady) {
                pendingSpeakText = if (flush) clean else listOfNotNull(pendingSpeakText, clean).joinToString(" ")
                pendingSpeakLanguage = language
                if (isFinal) pendingUtteranceId = utteranceId
            } else {
                engine.setSpeechRate(speechRate)
                selectBestTtsLocale(engine, language)
                speakChunked(clean, utteranceId, flush = flush)
            }
        }
    }

    private fun selectBestTtsLocale(engine: TextToSpeech?, lang: String) {
        if (engine == null) return
        val candidates = listOf(parseLocale(lang), Locale.ENGLISH, Locale.getDefault())
        for (loc in candidates) {
            val res = runCatching { engine.setLanguage(loc) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED) {
                return
            }
        }
    }

    fun stopSpeaking() {
        mainHandler.post {
            pendingSpeakText = null
            pendingUtteranceId = null
            runCatching { tts?.stop() }
        }
    }

    fun destroy() {
        sttActive = false
        mainHandler.post {
            destroyRecognizer()
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
            ttsReady = false
        }
    }

    private fun beginListening() {
        destroyRecognizer()
        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(appContext)
            sr.setRecognitionListener(recognitionListener)
            recognizer = sr
            listenOnce()
        } catch (e: Exception) {
            sttActive = false
            val msg = if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                "Google speech recognition service unavailable on this device"
            } else {
                e.message ?: "Speech init failed"
            }
            emitEvent("sttError", JSONObject().put("message", msg))
        }
    }

    private fun listenOnce() {
        if (!sttActive) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, sttLanguage)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching { recognizer?.startListening(intent) }.onFailure {
            Log.w(TAG, "startListening failed: ${it.message}")
        }
    }

    private fun destroyRecognizer() {
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            emitEvent("sttReady", JSONObject())
        }

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {
            val level = ((rmsdB + 2f) / 12f).coerceIn(0.05f, 1f)
            emitEvent("sttLevel", JSONObject().put("level", level.toDouble()))
        }

        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) {
                lastPartial = text
                emitEvent("sttPartial", JSONObject().put("text", text))
            }
        }

        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                .ifBlank { lastPartial }
            lastPartial = ""
            if (text.isNotBlank()) {
                emitEvent("sttFinal", JSONObject().put("text", text))
            }
            if (sttActive && sttContinuous) {
                mainHandler.postDelayed({ listenOnce() }, 180L)
            } else {
                sttActive = false
                emitEvent("sttStopped", JSONObject())
            }
        }

        override fun onError(error: Int) {
            if (!sttActive) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    val text = lastPartial
                    lastPartial = ""
                    if (text.isNotBlank()) {
                        emitEvent("sttFinal", JSONObject().put("text", text))
                    }
                    if (sttContinuous) {
                        mainHandler.postDelayed({ listenOnce() }, 250L)
                    } else {
                        sttActive = false
                        emitEvent("sttStopped", JSONObject())
                    }
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    sttActive = false
                    emitEvent("sttError", JSONObject().put("message", "Microphone permission denied"))
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    mainHandler.postDelayed({ if (sttActive) beginListening() }, 500L)
                }
                else -> {
                    if (sttContinuous) {
                        mainHandler.postDelayed({ if (sttActive) beginListening() }, 700L)
                    } else {
                        sttActive = false
                        emitEvent("sttError", JSONObject().put("message", "Speech recognition error ($error)"))
                    }
                }
            }
        }
    }

    private fun configureTtsListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == pendingUtteranceId) {
                    emitEvent("ttsDone", JSONObject())
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == pendingUtteranceId) {
                    emitEvent("ttsDone", JSONObject().put("error", "TTS playback error"))
                }
            }
        })
    }

    private fun speakChunked(clean: String, utteranceId: String, flush: Boolean = true) {
        val engine = tts ?: return
        val maxLen = TextToSpeech.getMaxSpeechInputLength().coerceAtMost(3500)
        val firstMode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        if (clean.length <= maxLen) {
            engine.speak(clean, firstMode, null, utteranceId)
            return
        }
        val chunks = clean.chunked(maxLen)
        chunks.forEachIndexed { idx, part ->
            val mode = if (idx == 0) firstMode else TextToSpeech.QUEUE_ADD
            val id = if (idx == chunks.lastIndex) utteranceId else "part_$idx"
            engine.speak(part, mode, null, id)
        }
    }

    private fun parseLocale(lang: String): Locale {
        val parts = lang.split('-', '_')
        return if (parts.size >= 2) Locale(parts[0], parts[1]) else Locale(parts[0].ifBlank { "en" })
    }

    private fun cleanForSpeech(text: String): String = cleanSpeechText(text)
}
