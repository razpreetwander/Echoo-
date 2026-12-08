package com.echoo.app.api

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Fish.audio TTS & Voice Library service.
 * Uses zero-cost developer free tiers (`s3-pro-free` and `s2.1-pro-free`) by default
 * with automatic fallback between free models and device offline TTS so credits never drain.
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
        private const val KEY_CUSTOM_VOICES = "fish_custom_voices"

        const val DEFAULT_API_KEY = "sk-fish-kOlggOeL4WEjQb3jv8gEdW63Pwx0m3o8zCpb8BoYKBJ0bgcpv"
        const val MODEL_S3_FREE = "s3-pro-free"
        const val MODEL_S21_FREE = "s2.1-pro-free"
        const val VOICE_ANDROID_OFFLINE = "android_offline"

        private const val BASE_URL = "https://api.fish.audio"
        private const val MAX_CACHE_FILES = 35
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

    private val playGeneration = AtomicInteger(0)
    private val activeCall = AtomicReference<Call?>(null)
    private val playerLock = Any()
    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var lastEngineUsed: String = ""
    @Volatile
    private var lastStatusNote: String = "Free tier ready ($MODEL_S3_FREE)"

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
     * Automatically falls back to [onOfflineFallback] if Fish.audio is unreachable or rate-limited.
     */
    fun speak(
        cleanText: String,
        onCompleted: (errorMsg: String?) -> Unit,
        onOfflineFallback: (String) -> Unit
    ) {
        val gen = playGeneration.incrementAndGet()
        cancelNetworkAndPlayer()

        val text = cleanText.trim()
        if (text.isBlank()) {
            onCompleted(null)
            return
        }

        val voiceId = selectedVoiceId
        val primaryModel = ttsModel
        val secondaryModel = if (primaryModel == MODEL_S3_FREE) MODEL_S21_FREE else MODEL_S3_FREE
        val chunks = splitIntoSpeechChunks(text, maxChars = 1100)

        Thread {
            try {
                for (chunk in chunks) {
                    if (playGeneration.get() != gen) return@Thread

                    var audioFile = fetchOrCacheChunk(chunk, voiceId, primaryModel, gen)
                    var usedModel = primaryModel
                    if (audioFile == null && playGeneration.get() == gen) {
                        Log.w(TAG, "$primaryModel failed/rate-limited; retrying free fallback $secondaryModel")
                        audioFile = fetchOrCacheChunk(chunk, voiceId, secondaryModel, gen)
                        usedModel = secondaryModel
                    }

                    if (playGeneration.get() != gen) return@Thread

                    if (audioFile == null) {
                        lastEngineUsed = "android-offline-fallback"
                        lastStatusNote = "Switched to device voice (Fish free endpoint busy/offline)"
                        onOfflineFallback(text)
                        return@Thread
                    }

                    lastEngineUsed = "$usedModel ($selectedVoiceName)"
                    lastStatusNote = "Active: $usedModel ($0.00)"
                    val playedOk = playFileBlocking(audioFile, gen)
                    if (!playedOk || playGeneration.get() != gen) {
                        if (playGeneration.get() == gen) {
                            onOfflineFallback(text)
                        }
                        return@Thread
                    }
                }
                if (playGeneration.get() == gen) {
                    onCompleted(null)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Fish TTS error: ${e.message}")
                if (playGeneration.get() == gen) {
                    onOfflineFallback(text)
                }
            }
        }.apply {
            name = "EchooFishTtsPlayer"
            isDaemon = true
            start()
        }
    }

    fun stop() {
        playGeneration.incrementAndGet()
        cancelNetworkAndPlayer()
    }

    fun destroy() {
        stop()
    }

    private fun cancelNetworkAndPlayer() {
        activeCall.getAndSet(null)?.let { runCatching { it.cancel() } }
        synchronized(playerLock) {
            mediaPlayer?.let { mp ->
                runCatching {
                    if (mp.isPlaying) mp.stop()
                }
                runCatching { mp.release() }
            }
            mediaPlayer = null
        }
    }

    private fun fetchOrCacheChunk(text: String, voiceId: String, model: String, gen: Int): File? {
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
        activeCall.set(call)
        return try {
            call.execute().use { resp ->
                activeCall.compareAndSet(call, null)
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty().take(180)
                    Log.w(TAG, "Fish TTS HTTP ${resp.code} on $model: $err")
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
            activeCall.compareAndSet(call, null)
            Log.w(TAG, "Fish TTS network error on $model: ${e.message}")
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
                if (doneLatch.await(150L, TimeUnit.MILLISECONDS)) break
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

    private fun splitIntoSpeechChunks(text: String, maxChars: Int): List<String> {
        if (text.length <= maxChars) return listOf(text)
        val result = mutableListOf<String>()
        var remaining = text.trim()
        while (remaining.length > maxChars) {
            var splitAt = -1
            for (delim in listOf(". ", "। ", "? ", "! ", "\n", ", ")) {
                val idx = remaining.lastIndexOf(delim, maxChars)
                if (idx > maxChars / 3) {
                    splitAt = idx + delim.length
                    break
                }
            }
            if (splitAt <= 0) splitAt = maxChars
            result.add(remaining.substring(0, splitAt).trim())
            remaining = remaining.substring(splitAt).trim()
        }
        if (remaining.isNotBlank()) result.add(remaining)
        return result
    }

    private fun pruneOldCache() {
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".mp3") } ?: return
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
