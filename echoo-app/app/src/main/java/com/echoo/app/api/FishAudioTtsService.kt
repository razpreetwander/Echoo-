package com.echoo.app.api

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Build
import android.util.Log
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fish.audio TTS & Voice Library service.
 * Streams real-time raw PCM (24kHz) into Android AudioTrack with 1-ahead clause pipelining
 * so playback starts as soon as first audio bytes arrive, with s3-pro-free <-> s2.1-pro-free
 * and device offline fallback so credits never drain.
 */
class FishAudioTtsService(context: Context) {

    companion object {
        private const val TAG = "EchooFishTTS"
        private const val PREFS_NAME = "echoo_fish_audio"

        private const val KEY_API_KEY = "fish_api_key"
        private const val KEY_MODEL = "fish_model"
        private const val KEY_VOICE_ID = "fish_voice_id"
        private const val KEY_VOICE_NAME = "fish_voice_name"
        private const val KEY_ENABLED = "fish_enabled"
        private const val KEY_STREAM_AUDIO = "fish_stream_audio"
        private const val KEY_SPEED = "fish_speed"
        private const val KEY_CUSTOM_VOICES = "fish_custom_voices"

        const val DEFAULT_API_KEY = "sk-fish-kOlggOeL4WEjQb3jv8gEdW63Pwx0m3o8zCpb8BoYKBJ0bgcpv"
        const val MODEL_S3_FREE = "s3-pro-free"
        const val MODEL_S21_FREE = "s2.1-pro-free"
        const val VOICE_ANDROID_OFFLINE = "android_offline"

        private const val BASE_URL = "https://api.fish.audio"
        private const val PCM_SAMPLE_RATE = 24000
        private const val MAX_CACHE_FILES = 45
    }

    data class VoicePreset(
        val id: String,
        val name: String,
        val category: String,
        val lang: String,
        val desc: String
    )

    private val curatedVoices = listOf(
        // Hindi Fun / Cartoon Icons
        VoicePreset("613e92112e6e4d80b3299d7c0e3e91f3", "Oggy (Hindi)", "Cartoon", "hi", "Iconic Hindi Oggy dub voice"),
        VoicePreset("79ffd0c4be424e35be257b898963e9b5", "Shinchan (Hindi)", "Cartoon", "hi", "Playful Hindi Shinchan voice"),
        VoicePreset("a32f14ad4d66457193d68abb997ed6c1", "Doraemon (Hindi)", "Cartoon", "hi", "Classic Doraemon Hindi voice"),
        VoicePreset("abe6814788b249ea89b627ffc05fa095", "Nobita (Hindi)", "Cartoon", "hi", "Nobita Hindi dub voice"),
        VoicePreset("f35d20ad503146d0b6204ff9e28670aa", "Motu (Hindi)", "Cartoon", "hi", "Motu Patlu Hindi voice"),
        VoicePreset("b79b6174191548d08af0fb6bf0396127", "Gojo (Hindi Anime)", "Cartoon", "hi", "Hindi anime hero style"),

        // Hindi Cinema & Sports Heroes
        VoicePreset("5c48a91127c34850b6730a2205437275", "Shah Rukh Khan", "Hindi Heroes", "hi", "Bollywood King Khan style (Hindi)"),
        VoicePreset("5db2bd92e9a84fdaa7385954dfef7bf9", "Salman Bhai", "Hindi Heroes", "hi", "Dabangg Bhaijaan style (Hindi)"),
        VoicePreset("ea7cdc74aeae4b608be27fdc37fdcb05", "Amitabh Bachchan", "Hindi Heroes", "hi", "Deep iconic baritone (Hindi)"),
        VoicePreset("6e73e916843c429db26abc426138687f", "Hrithik Roshan", "Hindi Heroes", "hi", "Smooth Hindi actor voice"),
        VoicePreset("01bcd1c88a224b69bd1feb8e9b82a63a", "Akshay Kumar", "Hindi Heroes", "hi", "Energetic Khiladi style (Hindi)"),
        VoicePreset("b9c3100fb9de40729abd21033803035f", "Thalapathy Vijay", "Hindi Heroes", "hi", "Mass hero Hindi dubbed voice"),
        VoicePreset("ed6c00777bfa4fb4a99f50e8e7813f75", "Virat Kohli", "Hindi Heroes", "hi/en", "Hindi + English cricketer voice"),
        VoicePreset("3f3563c4f12e44b48cf396fb80c08002", "Narendra Modi", "Hindi Heroes", "hi", "Classic Hindi orator style"),

        // Natural Hindi & Bilingual Assistants
        VoicePreset("0de8162a9e384545a0106046b57488a7", "Hindi Narrator", "Hindi Studio", "hi", "Clear Hindi storytelling male"),
        VoicePreset("2b9e2a84cb664489a7ab9ca71af5dff5", "Indian Girl (Hindi)", "Hindi Studio", "hi", "Warm conversational Hindi female"),
        VoicePreset("6366ea69a97d41ada9eb855a64e56fba", "Bunty (Hi + En)", "Hindi Studio", "hi/en", "Natural Hinglish conversational voice"),

        // English AI Voices
        VoicePreset("612b878b113047d9a770c069c8b4fdfe", "J.A.R.V.I.S (MCU)", "English AI", "en", "Tony Stark AI butler voice"),
        VoicePreset("711cf3ed00ab441a8f54a45058047b7a", "Verity (Assistant)", "English AI", "en", "Polished assistant voice"),
        VoicePreset("933563129e564b19a115bedd57b7406a", "Sarah (Warm)", "English AI", "en", "Friendly English female voice"),

        // Offline Fallback
        VoicePreset(VOICE_ANDROID_OFFLINE, "Device Offline Voice", "Offline", "auto", "Built-in Android TTS (no internet needed)")
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val cacheDir = File(appContext.cacheDir, "fish_tts").apply { mkdirs() }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val prefetchExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "EchooFishPrefetch").apply { isDaemon = true }
    }
    private val playGeneration = AtomicInteger(0)
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    private val playerLock = Any()
    private var mediaPlayer: MediaPlayer? = null
    private var audioTrack: AudioTrack? = null

    private data class StreamTask(
        val isEnd: Boolean = false,
        val rawText: String = "",
        val future: CompletableFuture<AudioSource?>? = null
    )

    private sealed class AudioSource {
        class LivePcm(val response: Response, val stream: InputStream, val cacheTarget: File, val modelUsed: String) : AudioSource()
        class CachedPcm(val file: File, val modelUsed: String) : AudioSource()
        class CachedMp3(val file: File, val modelUsed: String) : AudioSource()
    }

    @Volatile
    private var activeQueueGen: Int = -1
    @Volatile
    private var activeQueue: LinkedBlockingQueue<StreamTask>? = null

    @Volatile
    private var lastEngineUsed: String = ""
    @Volatile
    private var lastStatusNote: String = "Streaming PCM Ready ($MODEL_S3_FREE)"

    var apiKey: String
        get() = prefs.getString(KEY_API_KEY, DEFAULT_API_KEY)?.takeIf { it.isNotBlank() } ?: DEFAULT_API_KEY
        set(value) {
            prefs.edit().putString(KEY_API_KEY, value.trim()).apply()
        }

    var ttsModel: String
        get() {
            val saved = prefs.getString(KEY_MODEL, MODEL_S3_FREE) ?: MODEL_S3_FREE
            return if (saved == MODEL_S21_FREE) MODEL_S21_FREE else MODEL_S3_FREE
        }
        set(value) {
            val safe = if (value == MODEL_S21_FREE) MODEL_S21_FREE else MODEL_S3_FREE
            prefs.edit().putString(KEY_MODEL, safe).apply()
        }

    var selectedVoiceId: String
        get() = prefs.getString(KEY_VOICE_ID, curatedVoices.first().id) ?: curatedVoices.first().id
        set(value) {
            prefs.edit().putString(KEY_VOICE_ID, value.ifBlank { curatedVoices.first().id }).apply()
        }

    var selectedVoiceName: String
        get() = prefs.getString(KEY_VOICE_NAME, curatedVoices.first().name) ?: curatedVoices.first().name
        set(value) {
            prefs.edit().putString(KEY_VOICE_NAME, value.ifBlank { curatedVoices.first().name }).apply()
        }

    var isEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    var streamAudioEnabled: Boolean
        get() = prefs.getBoolean(KEY_STREAM_AUDIO, true)
        set(value) = prefs.edit().putBoolean(KEY_STREAM_AUDIO, value).apply()

    var playbackSpeed: Float
        get() = prefs.getFloat(KEY_SPEED, 1.0f).coerceIn(0.75f, 2.0f)
        set(value) = prefs.edit().putFloat(KEY_SPEED, value.coerceIn(0.75f, 2.0f)).apply()

    fun shouldUseFish(): Boolean {
        return isEnabled && selectedVoiceId != VOICE_ANDROID_OFFLINE && apiKey.isNotBlank()
    }

    fun selectVoice(voiceId: String, voiceName: String) {
        selectedVoiceId = voiceId
        selectedVoiceName = voiceName.ifBlank {
            curatedVoices.firstOrNull { it.id == voiceId }?.name ?: "Custom Voice"
        }
        if (voiceId != VOICE_ANDROID_OFFLINE && !voiceName.startsWith("Device Offline")) {
            saveToCustomIfNeeded(voiceId, selectedVoiceName)
        }
    }

    fun getConfigJson(): String {
        val voicesArr = JSONArray()
        val seenIds = HashSet<String>()
        curatedVoices.forEach { v ->
            seenIds.add(v.id)
            voicesArr.put(
                JSONObject()
                    .put("id", v.id)
                    .put("name", v.name)
                    .put("category", v.category)
                    .put("lang", v.lang)
                    .put("desc", v.desc)
            )
        }
        getCustomVoices().forEach { v ->
            if (seenIds.add(v.id)) {
                voicesArr.put(v.toJson())
            }
        }
        val keyMasked = apiKey.let { k ->
            if (k.length <= 14) k else k.take(10) + "…" + k.takeLast(5)
        }
        return JSONObject()
            .put("enabled", isEnabled)
            .put("streamAudio", streamAudioEnabled)
            .put("speed", playbackSpeed.toDouble())
            .put("model", ttsModel)
            .put("voiceId", selectedVoiceId)
            .put("voiceName", selectedVoiceName)
            .put("hasKey", apiKey.isNotBlank())
            .put("apiKeyMasked", keyMasked)
            .put("apiKey", apiKey)
            .put("lastEngineUsed", lastEngineUsed)
            .put("lastStatusNote", lastStatusNote)
            .put("voices", voicesArr)
            .toString()
    }

    fun checkCreditsAndHealth(): String {
        val out = JSONObject()
        out.put("model", ttsModel)
        out.put("voiceId", selectedVoiceId)
        out.put("voiceName", selectedVoiceName)
        out.put("enabled", isEnabled)

        val key = apiKey
        if (key.isBlank()) {
            out.put("ok", false)
            out.put("creditText", "No Fish.audio API key set")
            out.put("freeStatus", "Add API key to enable s3-pro-free / s2.1-pro-free")
            return out.toString()
        }

        // Check wallet endpoint (requires billing:read scope on account key if present)
        var creditNote = ""
        try {
            val req = Request.Builder()
                .url("$BASE_URL/wallet/self/api-credit")
                .header("Authorization", "Bearer $key")
                .header("User-Agent", "EchooApp/1.0")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val obj = JSONObject(body)
                    val creditVal = obj.optString("credit", obj.optDouble("credit", 0.0).toString())
                    creditNote = "Paid Wallet Credit: \$$creditVal"
                } else if (resp.code == 403) {
                    creditNote = "API key uses restricted scope (no billing:read) · Paid credits not readable"
                } else {
                    creditNote = "Wallet check HTTP ${resp.code}"
                }
            }
        } catch (e: Exception) {
            creditNote = "Wallet check offline: ${e.message}"
        }

        // Probe free model header concurrency & readiness via tiny search
        var freeReady = false
        var rateLimitInfo = ""
        try {
            val req = Request.Builder()
                .url("$BASE_URL/model?page_size=1")
                .header("Authorization", "Bearer $key")
                .header("User-Agent", "EchooApp/1.0")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                freeReady = resp.isSuccessful
                val lim = resp.header("ratelimit-limit-concurrency")
                if (!lim.isNullOrBlank()) rateLimitInfo = " · Concurrency limit: $lim"
            }
        } catch (_: Exception) {}

        out.put("ok", freeReady)
        out.put("creditText", creditNote)
        out.put(
            "freeStatus",
            if (freeReady) "Free Engine Active ($MODEL_S3_FREE & $MODEL_S21_FREE = \$0.00)$rateLimitInfo"
            else "Check internet connection to reach api.fish.audio"
        )
        lastStatusNote = out.getString("freeStatus")
        return out.toString()
    }

    fun searchVoices(query: String, language: String = ""): String {
        val key = apiKey
        if (key.isBlank()) {
            return JSONObject().put("error", "Fish.audio API key missing").put("voices", JSONArray()).toString()
        }
        return try {
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            val sb = StringBuilder("$BASE_URL/model?page_size=20&sort_by=task_count")
            if (query.isNotBlank()) sb.append("&title=").append(q)
            if (language.isNotBlank()) sb.append("&language=").append(URLEncoder.encode(language.trim(), "UTF-8"))
            val req = Request.Builder()
                .url(sb.toString())
                .header("Authorization", "Bearer $key")
                .header("User-Agent", "EchooApp/1.0")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return JSONObject()
                        .put("error", "HTTP ${resp.code}: ${body.take(150)}")
                        .put("voices", JSONArray())
                        .toString()
                }
                val root = JSONObject(body)
                val items = root.optJSONArray("items") ?: JSONArray()
                val arr = JSONArray()
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val langsArr = item.optJSONArray("languages")
                    val langs = buildList {
                        if (langsArr != null) {
                            for (j in 0 until langsArr.length()) add(langsArr.optString(j))
                        }
                    }.joinToString("/")
                    val runs = item.optInt("task_count", 0)
                    arr.put(
                        JSONObject()
                            .put("id", item.optString("_id"))
                            .put("name", item.optString("title").trim())
                            .put("category", "Search")
                            .put("lang", langs.ifBlank { "multi" })
                            .put("desc", "${langs.ifBlank { "multi" }} · $runs uses")
                    )
                }
                JSONObject().put("voices", arr).toString()
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: "Voice search failed").put("voices", JSONArray()).toString()
        }
    }

    /**
     * Synthesizes & plays speech using Fish.audio free models (s3-pro-free <-> s2.1-pro-free fallback).
     * Uses fast-first chunking (short initial phrase <= 65 chars) + live chunked PCM AudioTrack
     * streaming with 1-ahead concurrent pre-fetching so audio begins as soon as the first words arrive.
     */
    fun speak(
        cleanText: String,
        onCompleted: (errorMsg: String?) -> Unit,
        onOfflineFallback: (String) -> Unit
    ) {
        val text = cleanText.trim()
        if (text.isBlank()) {
            stop()
            onCompleted(null)
            return
        }
        val gen = beginStreamSession(onCompleted, onOfflineFallback)
        val chunks = splitFastFirstChunks(text, firstMaxChars = 65, nextMaxChars = 220)
        for (chunk in chunks) {
            if (playGeneration.get() != gen) return
            enqueueClauseForGen(gen, chunk)
        }
        finishStreamSessionForGen(gen)
    }

    /** Starts an incremental speech queue for streaming LLM replies clause-by-clause. */
    fun beginStreamSession(
        onCompleted: (errorMsg: String?) -> Unit,
        onOfflineFallback: (String) -> Unit
    ): Int {
        val gen = playGeneration.incrementAndGet()
        cancelNetworkAndPlayer()
        val queue = LinkedBlockingQueue<StreamTask>()
        activeQueueGen = gen
        activeQueue = queue

        Thread {
            var track: AudioTrack? = null
            var totalWrittenBytes = 0L
            var playedAnyAudio = false
            val rawPlayedFallbackBuf = StringBuilder()
            try {
                while (playGeneration.get() == gen) {
                    val task = queue.take()
                    if (playGeneration.get() != gen) break

                    if (task.isEnd) {
                        drainPcmTrackSafely(track, totalWrittenBytes, gen)
                        releaseTrack(track)
                        track = null
                        if (playGeneration.get() == gen) {
                            onCompleted(null)
                        }
                        break
                    }

                    if (task.rawText.isNotBlank()) {
                        if (rawPlayedFallbackBuf.isNotEmpty()) rawPlayedFallbackBuf.append(' ')
                        rawPlayedFallbackBuf.append(task.rawText)
                    }

                    val source = runCatching { task.future?.get() }.getOrNull()
                    if (playGeneration.get() != gen) {
                        (source as? AudioSource.LivePcm)?.let { runCatching { it.response.close() } }
                        break
                    }

                    if (source == null) {
                        if (!playedAnyAudio && playGeneration.get() == gen) {
                            val remainingText = drainPendingTaskTexts(queue, task.rawText)
                            releaseTrack(track)
                            track = null
                            lastEngineUsed = "android-offline-fallback"
                            lastStatusNote = "Switched to device voice (Fish free endpoint busy/offline)"
                            onOfflineFallback(remainingText)
                            break
                        }
                        continue
                    }

                    when (source) {
                        is AudioSource.CachedPcm -> {
                            lastEngineUsed = "${source.modelUsed} ($selectedVoiceName · PCM)"
                            lastStatusNote = "Instant Cache (${source.modelUsed}, \$0.00)"
                            if (track == null) track = createPcmTrack(gen)
                            val t = track ?: break
                            val bytes = streamCachedPcmToTrack(source.file, t, gen)
                            if (bytes < 0 || playGeneration.get() != gen) break
                            totalWrittenBytes += bytes
                            playedAnyAudio = true
                        }
                        is AudioSource.LivePcm -> {
                            lastEngineUsed = "${source.modelUsed} ($selectedVoiceName · Live PCM)"
                            lastStatusNote = "Live Streaming PCM (${source.modelUsed}, \$0.00)"
                            if (track == null) track = createPcmTrack(gen)
                            val t = track ?: run {
                                runCatching { source.response.close() }
                                break
                            }
                            val bytes = streamLivePcmToTrack(source, t, gen)
                            if (bytes < 0 || playGeneration.get() != gen) break
                            totalWrittenBytes += bytes
                            if (bytes > 0L) playedAnyAudio = true
                        }
                        is AudioSource.CachedMp3 -> {
                            lastEngineUsed = "${source.modelUsed} ($selectedVoiceName · MP3)"
                            lastStatusNote = "Playing MP3 (${source.modelUsed}, \$0.00)"
                            if (track != null) {
                                drainPcmTrackSafely(track, totalWrittenBytes, gen)
                                releaseTrack(track)
                                track = null
                                totalWrittenBytes = 0L
                            }
                            val ok = playFileBlocking(source.file, gen)
                            if (!ok || playGeneration.get() != gen) break
                            playedAnyAudio = true
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Fish streaming player error: ${e.message}")
                if (playGeneration.get() == gen && !playedAnyAudio) {
                    val fallbackTxt = rawPlayedFallbackBuf.toString().ifBlank { "" }
                    if (fallbackTxt.isNotBlank()) onOfflineFallback(fallbackTxt)
                    else onCompleted(e.message)
                }
            } finally {
                releaseTrack(track)
            }
        }.apply {
            name = "EchooFishStreamPlayer"
            isDaemon = true
            start()
        }
        return gen
    }

    /** Enqueues a clause to the currently active streaming session so prefetching starts immediately. */
    fun enqueueStreamClause(clauseText: String): Boolean {
        val gen = activeQueueGen
        if (gen <= 0 || playGeneration.get() != gen) return false
        return enqueueClauseForGen(gen, clauseText)
    }

    /** Marks the active streaming session complete after all enqueued clauses play out. */
    fun finishStreamSession() {
        val gen = activeQueueGen
        if (gen > 0 && playGeneration.get() == gen) {
            finishStreamSessionForGen(gen)
        }
    }

    private fun enqueueClauseForGen(gen: Int, rawClause: String): Boolean {
        val clause = rawClause.trim()
        if (clause.isBlank()) return true
        val q = activeQueue ?: return false
        if (playGeneration.get() != gen) return false

        val voiceId = selectedVoiceId
        val primaryModel = ttsModel
        val secondaryModel = if (primaryModel == MODEL_S3_FREE) MODEL_S21_FREE else MODEL_S3_FREE

        val future = CompletableFuture<AudioSource?>()
        prefetchExecutor.execute {
            try {
                if (playGeneration.get() != gen) {
                    future.complete(null)
                    return@execute
                }
                var src: AudioSource? = null
                if (streamAudioEnabled) {
                    src = openPcmStreamWithFallback(clause, voiceId, primaryModel, secondaryModel, gen)
                }
                if (src == null && playGeneration.get() == gen) {
                    val mp3 = fetchOrCacheMp3(clause, voiceId, primaryModel, gen)
                        ?: if (playGeneration.get() == gen) fetchOrCacheMp3(clause, voiceId, secondaryModel, gen) else null
                    if (mp3 != null) {
                        src = AudioSource.CachedMp3(mp3, primaryModel)
                    }
                }
                future.complete(src)
            } catch (e: Exception) {
                Log.w(TAG, "Prefetch clause error: ${e.message}")
                future.complete(null)
            }
        }
        q.offer(StreamTask(isEnd = false, rawText = clause, future = future))
        return true
    }

    private fun finishStreamSessionForGen(gen: Int) {
        if (playGeneration.get() == gen) {
            activeQueue?.offer(StreamTask(isEnd = true))
        }
    }

    private fun drainPendingTaskTexts(queue: LinkedBlockingQueue<StreamTask>, firstText: String): String {
        val sb = StringBuilder(firstText.trim())
        while (true) {
            val next = queue.poll() ?: break
            if (!next.isEnd && next.rawText.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(next.rawText)
            }
        }
        return sb.toString().trim()
    }

    fun stop() {
        playGeneration.incrementAndGet()
        activeQueue?.offer(StreamTask(isEnd = true))
        activeQueue = null
        activeQueueGen = -1
        cancelNetworkAndPlayer()
    }

    fun destroy() {
        stop()
        runCatching { prefetchExecutor.shutdownNow() }
    }

    private fun cancelNetworkAndPlayer() {
        val snapshot = activeCalls.toList()
        activeCalls.clear()
        snapshot.forEach { runCatching { it.cancel() } }
        synchronized(playerLock) {
            audioTrack?.let { tr ->
                runCatching { tr.pause() }
                runCatching { tr.flush() }
                runCatching { tr.release() }
            }
            audioTrack = null
            mediaPlayer?.let { mp ->
                runCatching {
                    if (mp.isPlaying) mp.stop()
                }
                runCatching { mp.release() }
            }
            mediaPlayer = null
        }
    }

    private fun createPcmTrack(gen: Int): AudioTrack? {
        if (playGeneration.get() != gen) return null
        val minBuf = AudioTrack.getMinBufferSize(
            PCM_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(8192)
        val bufBytes = (minBuf * 3).coerceAtLeast(16384)
        val track = AudioTrack(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(PCM_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
            bufBytes,
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE
        )
        val spd = playbackSpeed
        if (spd != 1.0f) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    track.playbackParams = PlaybackParams().setSpeed(spd)
                } else {
                    track.playbackRate = (PCM_SAMPLE_RATE * spd).toInt().coerceIn(8000, 48000)
                }
            }
        }
        synchronized(playerLock) {
            if (playGeneration.get() != gen) {
                runCatching { track.release() }
                return null
            }
            audioTrack?.let { prev ->
                runCatching { prev.pause() }
                runCatching { prev.flush() }
                runCatching { prev.release() }
            }
            audioTrack = track
        }
        track.play()
        return track
    }

    private fun releaseTrack(track: AudioTrack?) {
        if (track == null) return
        synchronized(playerLock) {
            if (audioTrack === track) {
                audioTrack = null
            }
        }
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.release() }
    }

    private fun drainPcmTrackSafely(track: AudioTrack?, totalWrittenBytes: Long, gen: Int) {
        if (track == null || totalWrittenBytes <= 0L || playGeneration.get() != gen) return
        val totalFrames = (totalWrittenBytes / 2L).coerceAtLeast(0L)
        runCatching { track.stop() }
        val deadline = System.currentTimeMillis() + 3000L
        while (playGeneration.get() == gen && System.currentTimeMillis() < deadline) {
            val head = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            if (head >= totalFrames - 120L) break
            Thread.sleep(40L)
        }
    }

    private fun streamCachedPcmToTrack(file: File, track: AudioTrack, gen: Int): Long {
        var totalWritten = 0L
        val buf = ByteArray(4096)
        FileInputStream(file).use { fis ->
            while (playGeneration.get() == gen) {
                val read = fis.read(buf)
                if (read <= 0) break
                val evenLen = read and 1.inv()
                if (evenLen > 0) {
                    val w = writeBlockingEven(track, buf, evenLen, gen)
                    if (w < 0) return -1L
                    totalWritten += w
                }
            }
        }
        return totalWritten
    }

    private fun streamLivePcmToTrack(src: AudioSource.LivePcm, track: AudioTrack, gen: Int): Long {
        var totalWritten = 0L
        val buf = ByteArray(4096)
        var hasCarry = false
        var carryByte: Byte = 0
        val cacheAccum = ByteArrayOutputStream(32768)
        var naturalEof = false

        try {
            src.stream.use { ins ->
                while (playGeneration.get() == gen) {
                    val read = ins.read(buf, if (hasCarry) 1 else 0, buf.size - if (hasCarry) 1 else 0)
                    if (read < 0) {
                        naturalEof = true
                        break
                    }
                    val total = if (hasCarry) {
                        buf[0] = carryByte
                        read + 1
                    } else read
                    if (total <= 0) continue

                    val evenLen = total and 1.inv()
                    hasCarry = (total and 1) != 0
                    if (hasCarry) carryByte = buf[total - 1]

                    if (evenLen > 0) {
                        if (cacheAccum.size() + evenLen <= 3 * 1024 * 1024) {
                            cacheAccum.write(buf, 0, evenLen)
                        }
                        val w = writeBlockingEven(track, buf, evenLen, gen)
                        if (w < 0) return -1L
                        totalWritten += w
                    }
                }
            }
        } finally {
            runCatching { src.response.close() }
        }

        if (naturalEof && playGeneration.get() == gen && totalWritten > 1024L && cacheAccum.size() == totalWritten.toInt()) {
            runCatching {
                val tmp = File(cacheDir, "${src.cacheTarget.name}.tmp")
                FileOutputStream(tmp).use { it.write(cacheAccum.toByteArray()) }
                if (!tmp.renameTo(src.cacheTarget)) {
                    tmp.copyTo(src.cacheTarget, overwrite = true)
                    tmp.delete()
                }
                pruneOldCache()
            }
        }
        return totalWritten
    }

    private fun writeBlockingEven(track: AudioTrack, buf: ByteArray, len: Int, gen: Int): Int {
        var offset = 0
        while (offset < len && playGeneration.get() == gen) {
            val written = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                track.write(buf, offset, len - offset, AudioTrack.WRITE_BLOCKING)
            } else {
                track.write(buf, offset, len - offset)
            }
            if (written < 0) return -1
            if (written == 0) {
                Thread.sleep(8L)
                continue
            }
            offset += written
        }
        return if (playGeneration.get() == gen) offset else -1
    }

    private fun openPcmStreamWithFallback(
        text: String,
        voiceId: String,
        primaryModel: String,
        secondaryModel: String,
        gen: Int
    ): AudioSource? {
        openPcmStreamSingle(text, voiceId, primaryModel, gen)?.let { return it }
        if (playGeneration.get() != gen) return null
        Log.w(TAG, "PCM stream retry on fallback model $secondaryModel")
        return openPcmStreamSingle(text, voiceId, secondaryModel, gen)
    }

    private fun openPcmStreamSingle(text: String, voiceId: String, model: String, gen: Int): AudioSource? {
        if (playGeneration.get() != gen) return null
        val hash = sha256("pcm24k|$model|$voiceId|$text")
        val cached = File(cacheDir, "$hash.pcm")
        if (cached.exists() && cached.length() > 1024L) {
            cached.setLastModified(System.currentTimeMillis())
            return AudioSource.CachedPcm(cached, model)
        }

        val key = apiKey
        if (key.isBlank()) return null

        val payloadJson = JSONObject()
            .put("text", text)
            .put("format", "pcm")
            .put("sample_rate", PCM_SAMPLE_RATE)
            .put("latency", "balanced")
            .put("chunk_length", 100)
        if (voiceId.isNotBlank() && voiceId != VOICE_ANDROID_OFFLINE) {
            payloadJson.put("reference_id", voiceId)
        }

        val req = Request.Builder()
            .url("$BASE_URL/v1/tts")
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .header("model", model)
            .header("User-Agent", "EchooApp/1.0")
            .post(payloadJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val call = client.newCall(req)
        activeCalls.add(call)
        return try {
            val resp = call.execute()
            if (!resp.isSuccessful) {
                val err = runCatching { resp.body?.string().orEmpty().take(180) }.getOrDefault("")
                resp.close()
                activeCalls.remove(call)
                Log.w(TAG, "Fish PCM HTTP ${resp.code} on $model: $err")
                return null
            }
            val body = resp.body
            if (body == null) {
                resp.close()
                activeCalls.remove(call)
                return null
            }
            // Note: keep call tracked while streaming; cleaned up on cancelNetworkAndPlayer or GC after close
            AudioSource.LivePcm(resp, body.byteStream(), cached, model)
        } catch (e: Exception) {
            activeCalls.remove(call)
            Log.w(TAG, "Fish PCM network error on $model: ${e.message}")
            null
        }
    }

    private fun fetchOrCacheMp3(text: String, voiceId: String, model: String, gen: Int): File? {
        if (playGeneration.get() != gen) return null
        val hash = sha256("$model|$voiceId|$text")
        val cached = File(cacheDir, "$hash.mp3")
        if (cached.exists() && cached.length() > 512L) {
            cached.setLastModified(System.currentTimeMillis())
            return cached
        }

        val key = apiKey
        if (key.isBlank()) return null

        val payloadJson = JSONObject()
            .put("text", text)
            .put("format", "mp3")
            .put("mp3_bitrate", 64)
        if (voiceId.isNotBlank() && voiceId != VOICE_ANDROID_OFFLINE) {
            payloadJson.put("reference_id", voiceId)
        }

        val req = Request.Builder()
            .url("$BASE_URL/v1/tts")
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .header("model", model)
            .header("User-Agent", "EchooApp/1.0")
            .post(payloadJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val call = client.newCall(req)
        activeCalls.add(call)
        return try {
            call.execute().use { resp ->
                activeCalls.remove(call)
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty().take(180)
                    Log.w(TAG, "Fish MP3 HTTP ${resp.code} on $model: $err")
                    return null
                }
                val bytes = resp.body?.bytes() ?: return null
                if (bytes.size < 256) return null
                val tmp = File(cacheDir, "$hash.tmp")
                FileOutputStream(tmp).use { it.write(bytes) }
                if (!tmp.renameTo(cached)) {
                    tmp.copyTo(cached, overwrite = true)
                    tmp.delete()
                }
                pruneOldCache()
                cached
            }
        } catch (e: Exception) {
            activeCalls.remove(call)
            Log.w(TAG, "Fish MP3 network error on $model: ${e.message}")
            null
        }
    }

    private fun playFileBlocking(file: File, gen: Int): Boolean {
        if (playGeneration.get() != gen) return false
        val doneLatch = java.util.concurrent.CountDownLatch(1)
        var ok = true

        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { doneLatch.countDown() }
            mp.setOnErrorListener { _, _, _ ->
                ok = false
                doneLatch.countDown()
                true
            }
            mp.prepare()
            val spd = playbackSpeed
            if (spd != 1.0f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching { mp.playbackParams = PlaybackParams().setSpeed(spd) }
            }
            if (playGeneration.get() != gen) {
                mp.release()
                return false
            }
            synchronized(playerLock) {
                if (playGeneration.get() != gen) {
                    mp.release()
                    return false
                }
                mediaPlayer?.let { prev ->
                    runCatching { prev.stop() }
                    runCatching { prev.release() }
                }
                mediaPlayer = mp
            }
            mp.start()
            while (playGeneration.get() == gen) {
                if (doneLatch.await(120L, TimeUnit.MILLISECONDS)) break
            }
            return ok && playGeneration.get() == gen
        } catch (e: Exception) {
            Log.w(TAG, "MediaPlayer failure: ${e.message}")
            runCatching { mp.release() }
            runCatching { file.delete() }
            return false
        } finally {
            if (!ok) runCatching { file.delete() }
            synchronized(playerLock) {
                if (mediaPlayer === mp) {
                    runCatching { mp.release() }
                    mediaPlayer = null
                }
            }
        }
    }

    private fun splitFastFirstChunks(text: String, firstMaxChars: Int, nextMaxChars: Int): List<String> {
        val result = mutableListOf<String>()
        var remaining = text.trim()
        var isFirst = true
        while (remaining.isNotEmpty()) {
            val limit = if (isFirst) firstMaxChars else nextMaxChars
            if (remaining.length <= limit) {
                result.add(remaining)
                break
            }
            var splitAt = -1
            val minFloor = if (isFirst) 12 else limit / 3
            val delims = if (isFirst) {
                listOf(". ", "। ", "? ", "! ", "\n", ", ", "; ", ": ", " ")
            } else {
                listOf(". ", "। ", "? ", "! ", "\n", ", ", " ")
            }
            for (delim in delims) {
                val idx = remaining.lastIndexOf(delim, limit)
                if (idx >= minFloor) {
                    splitAt = idx + delim.length
                    break
                }
            }
            if (splitAt <= 0) splitAt = limit
            val piece = remaining.substring(0, splitAt).trim()
            if (piece.isNotEmpty()) result.add(piece)
            remaining = remaining.substring(splitAt).trim()
            isFirst = false
        }
        return result
    }

    private fun pruneOldCache() {
        val files = cacheDir.listFiles { f -> f.isFile && (f.name.endsWith(".mp3") || f.name.endsWith(".pcm")) } ?: return
        if (files.size <= MAX_CACHE_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHE_FILES)
            .forEach { it.delete() }
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    private data class SavedVoice(val id: String, val name: String, val desc: String = "Saved Fish.audio voice") {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("name", name)
            .put("category", "Saved")
            .put("lang", "custom")
            .put("desc", desc)
    }

    private fun getCustomVoices(): MutableList<SavedVoice> {
        val raw = prefs.getString(KEY_CUSTOM_VOICES, "[]") ?: "[]"
        val list = mutableListOf<SavedVoice>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val name = o.optString("name")
                if (id.isNotBlank() && name.isNotBlank()) {
                    list.add(SavedVoice(id, name, o.optString("desc", "Custom Fish.audio voice")))
                }
            }
        }
        return list
    }

    private fun saveToCustomIfNeeded(id: String, name: String) {
        if (curatedVoices.any { it.id == id }) return
        val existing = getCustomVoices()
        existing.removeAll { it.id == id }
        existing.add(0, SavedVoice(id, name))
        val trimmed = existing.take(15)
        val arr = JSONArray()
        trimmed.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("desc", it.desc)) }
        prefs.edit().putString(KEY_CUSTOM_VOICES, arr.toString()).apply()
    }
}
