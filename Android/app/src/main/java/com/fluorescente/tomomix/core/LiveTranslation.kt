package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Base64
import com.fluorescente.tomomix.TomomixApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * Live Translation (Premium): one tap reads the Japanese on a Tama's screen
 * and shows it in English in a bubble above the
 * screen. Same engine, prompt and wording as iOS CloudTranslator: Google
 * Gemini, with a free API key the player pastes in Settings. The key only
 * ever goes to Google's own API, straight from this device.
 *
 * Android adaptation: iOS also has an on-device choice (Apple's own model).
 * Android has no on-device model that reads pictures on most phones, and a
 * plain text reader (OCR) can't read the toys' tiny pixel font (tried on iOS
 * and dropped), so Gemini is the only engine here.
 */
object LiveTranslation {
    /** What the bubble shows. [id] is new for every result, so the 5 s timer restarts. */
    data class Bubble(val deviceId: String, val text: String, val isError: Boolean, val id: Long)

    private val _bubble = MutableStateFlow<Bubble?>(null)
    val bubble: StateFlow<Bubble?> = _bubble.asStateFlow()
    private val _busy = MutableStateFlow<String?>(null)
    /** The Tama being translated right now, if any. */
    val busy: StateFlow<String?> = _busy.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Only while the ROM may be in Japanese (see [RomLanguage]). */
    fun supports(d: TamaDevice) = RomLanguage.mayBeJapanese(d)

    /** What kind of screen is sent (iOS ScreenPicture). */
    private enum class Picture {
        /** Text in the middle, stat icons above and below. */
        COLOR_TEXT,
        /** A whole color screen (Meets/On, m!x, Smart). */
        COLOR_WHOLE,
        /** A black-and-white dot screen (first-gen, Digimon, Uratama). */
        DOTS,
    }

    private fun pictureOf(family: Family) = when (family) {
        Family.CTAMA -> Picture.COLOR_TEXT
        Family.V1, Family.V3 -> Picture.DOTS
        else -> Picture.COLOR_WHOLE
    }

    // MARK: Key

    /**
     * Its own preferences file, left out of backups and device transfer
     * (backup_rules, data_extraction_rules): a key typed on this phone is the
     * player's to enter again on a new one (iOS keeps it out of iCloud too).
     */
    private val prefs by lazy { TomomixApp.instance.getSharedPreferences("secrets", Context.MODE_PRIVATE) }
    private val _hasKey by lazy { MutableStateFlow(!apiKey.isNullOrBlank()) }
    val hasKey: StateFlow<Boolean> get() = _hasKey
    private val apiKey: String? get() = prefs.getString("geminiApiKey", null)

    /** No format check on purpose (iOS): Google's key format has changed before. Gemini says if a key is bad. */
    fun setKey(key: String?) {
        val k = key?.trim().orEmpty()
        prefs.edit().apply { if (k.isEmpty()) remove("geminiApiKey") else putString("geminiApiKey", k) }.apply()
        _hasKey.value = k.isNotEmpty()
    }

    // MARK: Translate

    /** One shot: what's on screen now, once. A tap while one is running does nothing. */
    fun translateNow(device: TamaDevice, c: TamaController) {
        if (_busy.value != null) return
        // A copy: the decoder keeps writing into its two bitmaps.
        val frame = c.frame.value?.bitmap?.let { Bitmap.createBitmap(it) } ?: return
        val key = apiKey
        _busy.value = device.id
        scope.launch {
            val result = if (key.isNullOrBlank()) Result.failure(Failure(NO_KEY))
            else withContext(Dispatchers.IO) { translate(frame, key, pictureOf(device.family), if (device.isSome) "Korean" else "Japanese") }
            _busy.value = null
            _bubble.value = Bubble(device.id, result.getOrElse { (it as? Failure)?.message ?: UNEXPECTED },
                result.isFailure, System.nanoTime())
        }
    }

    fun dismiss(id: Long? = null) {
        if (id == null || _bubble.value?.id == id) _bubble.value = null
    }

    private class Failure(message: String) : Exception(message)

    private const val NAME = "Gemini"
    private val NO_KEY get() = tr(R.string.add_a_free_x_api_key_in_settings_live_tr, NAME)
    private val UNEXPECTED get() = tr(R.string.couldn_t_get_a_translation_from_x_try_ag, NAME)
    private val TIMED_OUT get() = tr(R.string.x_took_too_long_try_again, NAME)
    private val OFFLINE get() = tr(R.string.no_internet_connection)
    private val RATE_LIMITED get() = tr(R.string.too_many_requests_to_x_wait_a_moment_and, NAME)
    private val BUSY get() = tr(R.string.x_is_busy_right_now_try_again, NAME)
    private val BAD_KEY get() = tr(R.string.x_didn_t_accept_your_api_key_check_it_in, NAME)
    private val NOTHING get() = tr(R.string.no_text_found_on_screen)

    private fun opening(picture: Picture) = when (picture) {
        Picture.COLOR_TEXT -> "This is a cropped close-up of the text display area, in the middle of " +
            "a Tamagotchi virtual pet toy's tiny LCD screen — the decorative " +
            "stat-icon strips above and below it have already been cropped out."
        Picture.COLOR_WHOLE -> "This is the whole color screen of a Tamagotchi virtual pet toy, " +
            "enlarged. Ignore the pictures and icons."
        // No example words: models repeat them as if they were on screen.
        Picture.DOTS -> "This is the whole screen of a black-and-white virtual pet toy " +
            "(Tamagotchi or Digimon), enlarged so that each LCD dot is one black " +
            "square. Its characters are hiragana, katakana or simple kanji only " +
            "about 7 dots tall, so their strokes are simplified. Ignore the " +
            "pictures, hearts, arrows and clock."
    }

    private fun prompt(language: String) = "It shows short $language UI text — a stat readout, a menu, a room name, a " +
        "dialog prompt, or similar. Reply with ONLY the English translation of " +
        "exactly what's visible, as a single line — no transcription, no " +
        "labels, no explanation, and no extra items that aren't actually shown. " +
        "If several separate pieces of text are shown (a label and a value, " +
        "several menu items), join them with \", \". A character or pet name " +
        "should be transliterated to its standard spelling, not translated " +
        "word-for-word. If nothing is legible, reply with an empty string."

    /** One attempt's hard limit (iOS attemptTimeout): the picture is tens of KB. */
    private const val TIMEOUT_MS = 15_000

    private suspend fun translate(frame: Bitmap, key: String, picture: Picture, language: String): Result<String> {
        val png = ByteArrayOutputStream().also { readablePicture(frame, picture).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", opening(picture) + " " + prompt(language)))
                .put(JSONObject().put("inlineData", JSONObject()
                    .put("mimeType", "image/png")
                    .put("data", Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP)))))))
            // Temperature 0: reading the screen has one right answer. The cap
            // only stops a runaway reply; a real answer is a few words.
            .put("generationConfig", JSONObject().put("temperature", 0).put("maxOutputTokens", 512))
            .toString()

        // One retry, only for "busy" / "rate-limited": those come back fast
        // and often clear within a second. A timeout isn't retried.
        var result = attempt(body, key)
        val msg = result.exceptionOrNull()?.message
        if (msg == BUSY || msg == RATE_LIMITED) { delay(1500); result = attempt(body, key) }
        return result.mapCatching { json ->
            val parts = json.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                ?: throw Failure(UNEXPECTED)
            // Skip any thought-summary parts; the answer is the plain text part.
            val text = (0 until parts.length()).mapNotNull { parts.optJSONObject(it) }
                .filter { !it.optBoolean("thought", false) && it.has("text") }
                .joinToString("") { it.optString("text") }
                .trim().trim('"').trim()
            if (text.isEmpty()) throw Failure(NOTHING) else text
        }
    }

    private fun attempt(body: String, key: String): Result<JSONObject> {
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent")
            .openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.useCaches = false
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-goog-api-key", key)
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            val reply = (if (status in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            when (status) {
                in 200..299 -> runCatching { JSONObject(reply) }.recoverCatching { throw Failure(UNEXPECTED) }
                401, 403 -> Result.failure(Failure(BAD_KEY))
                // Gemini reports a bad key as a 400, not a 401.
                400 -> Result.failure(Failure(if ("API_KEY_INVALID" in reply || "API key not valid" in reply) BAD_KEY else UNEXPECTED))
                429 -> Result.failure(Failure(RATE_LIMITED))
                in 500..599 -> Result.failure(Failure(BUSY))
                else -> Result.failure(Failure(UNEXPECTED))
            }
        } catch (e: SocketTimeoutException) {
            Result.failure(Failure(TIMED_OUT))
        } catch (e: UnknownHostException) {
            Result.failure(Failure(OFFLINE))
        } catch (e: java.net.ConnectException) {
            Result.failure(Failure(OFFLINE))
        } catch (e: IOException) {
            Result.failure(Failure(UNEXPECTED))
        } finally {
            conn.disconnect()
        }
    }

    /**
     * iOS ScreenImagePrep: the color models' text sits between strips of
     * stat icons along the top and bottom (15% each), which only cost the
     * model attention, so they're cut off; other color screens are sent
     * whole. Then 4× nearest-neighbor, so the pixel font stays sharp. Dot
     * screens come already enlarged, on a clear background: they go on white,
     * with an edge around them.
     */
    private fun readablePicture(src: Bitmap, picture: Picture, scale: Int = 4): Bitmap {
        if (picture == Picture.DOTS) {
            val edge = src.width / 16
            return Bitmap.createBitmap(src.width + edge * 2, src.height + edge * 2, Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                canvas.drawColor(Color.WHITE)
                canvas.drawBitmap(src, edge.toFloat(), edge.toFloat(), null)
            }
        }
        val margin = if (picture == Picture.COLOR_WHOLE) 0 else Math.round(src.height * 0.15f)
        val cropped = Bitmap.createBitmap(src, 0, margin, src.width, src.height - margin * 2)
        return Bitmap.createScaledBitmap(cropped, cropped.width * scale, cropped.height * scale, false)
    }
}
