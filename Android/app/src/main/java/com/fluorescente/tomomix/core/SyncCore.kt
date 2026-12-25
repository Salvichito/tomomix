package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.data.Backups
import com.fluorescente.tomomix.data.Paths
import com.fluorescente.tomomix.data.SaveBackup
import com.fluorescente.tomomix.data.SaveTransfer
import com.fluorescente.tomomix.data.Settings
import com.fluorescente.tomomix.tomomix.TomomixAlbum
import com.fluorescente.tomomix.tomomix.TomomixController
import com.fluorescente.tomomix.tomomix.TomomixExport
import com.fluorescente.tomomix.tomomix.TomomixStore
import com.fluorescente.tomomix.tomomix.TomomixTransfer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Tomomix Sync, the parts with no UI: the group secret and what's derived
// from it, the server's API, and a pet's save as one encrypted bundle.
// Byte for byte the same as the iOS app (TamaEmu/Sync/SyncCore.swift), so
// an Android phone and an iPhone share one group. Server: Server/relay
// (src/sync.js), which explains the design.

/** The one secret a sync group is. The recovery code is this, written out. */
class SyncSecret(val bytes: ByteArray) {
    init { require(bytes.size == LENGTH) }

    private fun hash(label: String): ByteArray =
        MessageDigest.getInstance("SHA-256").apply { update(label.toByteArray()); update(bytes) }.digest()

    /** The server's name for the group. */
    val groupId: String get() = hash("tomomix-sync-group").joinToString("") { "%02x".format(it) }.take(32)
    /** Proves a request comes from the group (the server keeps only a hash). */
    val auth: String get() = Base64.getUrlEncoder().withoutPadding().encodeToString(hash("tomomix-sync-auth"))
    /** Encrypts every save. Never leaves the device. */
    val key: ByteArray get() = hash("tomomix-sync-key")

    /** 8 groups of 4 letters and digits that are hard to mix up (no I, O, 0 or 1). */
    val recoveryCode: String get() {
        var bits = 0; var value = 0
        val out = StringBuilder()
        for (b in bytes) {
            value = ((value shl 8) or (b.toInt() and 0xFF)) and 0xFFFF
            bits += 8
            while (bits >= 5) { out.append(ALPHABET[(value shr (bits - 5)) and 31]); bits -= 5 }
        }
        if (bits > 0) out.append(ALPHABET[(value shl (5 - bits)) and 31])
        return out.chunked(4).joinToString("-")
    }

    override fun equals(other: Any?) = other is SyncSecret && other.bytes.contentEquals(bytes)
    override fun hashCode() = bytes.contentHashCode()

    companion object {
        const val LENGTH = 20
        const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun random() = SyncSecret(ByteArray(LENGTH).also { SecureRandom().nextBytes(it) })

        /** Reads a recovery code back, forgiving spaces, dashes and case. */
        fun fromRecoveryCode(text: String): SyncSecret? {
            val clean = text.uppercase().filter { !it.isWhitespace() && it != '-' }
            if (clean.length != 32) return null
            var bits = 0; var value = 0
            val out = java.io.ByteArrayOutputStream()
            for (ch in clean) {
                val i = ALPHABET.indexOf(ch)
                if (i < 0) return null
                value = ((value shl 5) or i) and 0xFFFF
                bits += 5
                if (bits >= 8) { out.write((value shr (bits - 8)) and 0xFF); bits -= 8 }
            }
            return out.toByteArray().takeIf { it.size == LENGTH }?.let { SyncSecret(it) }
        }
    }
}

object SyncCrypto {
    private val random = SecureRandom()

    /** nonce (12) | ciphertext | tag (16), the same layout iOS writes. */
    fun seal(plain: ByteArray, key: ByteArray): ByteArray {
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        return nonce + c.doFinal(plain)
    }

    fun open(sealed: ByteArray, key: ByteArray): ByteArray {
        if (sealed.size < 28) throw SyncException(SyncException.Kind.DAMAGED)
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
            c.doFinal(sealed, 12, sealed.size - 12)
        } catch (e: Exception) {
            throw SyncException(SyncException.Kind.DAMAGED)
        }
    }

    fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    /** An uncompressed P-256 point (0x04 | x | y), base64: what iOS's x963Representation is. */
    fun publicKeyString(pair: KeyPair): String {
        val w = (pair.public as ECPublicKey).w
        fun fixed(n: BigInteger) = n.toByteArray().let { b -> if (b.size >= 32) b.copyOfRange(b.size - 32, b.size) else ByteArray(32 - b.size) + b }
        return Base64.getEncoder().encodeToString(byteArrayOf(4) + fixed(w.affineX) + fixed(w.affineY))
    }

    /** Pairing: our private key and their public key make one AES key on both sides. */
    fun pairingKey(mine: KeyPair, theirs: String, code: String): ByteArray {
        val raw = runCatching { Base64.getDecoder().decode(theirs) }.getOrNull()
        if (raw == null || raw.size != 65 || raw[0].toInt() != 4) throw SyncException(SyncException.Kind.DAMAGED)
        val params = (mine.public as ECPublicKey).params
        val point = ECPoint(BigInteger(1, raw.copyOfRange(1, 33)), BigInteger(1, raw.copyOfRange(33, 65)))
        val other = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, params))
        val shared = KeyAgreement.getInstance("ECDH").apply { init(mine.private); doPhase(other, true) }.generateSecret()
        return MessageDigest.getInstance("SHA-256").apply {
            update("tomomix-sync-pair".toByteArray()); update(shared); update(code.toByteArray())
        }.digest()
    }
}

class SyncException(val kind: Kind, val status: Int = 0, val detail: String? = null) : Exception() {
    companion object {
        /** How an error's text is made (the app's strings; tests swap it). */
        // The app's strings: the top-level tr, named in full. Inside this class a bare `tr` meant
        // the helper below, which calls this again: a crash (stack overflow) on any error message.
        val appText: (Int, Array<out Any?>) -> String = { id, args -> com.fluorescente.tomomix.core.tr(id, *args) }
        @Volatile var text: (Int, Array<out Any?>) -> String = appText
        private fun say(id: Int, vararg args: Any?) = text(id, args)
    }

    enum class Kind { OFFLINE, SERVER, WRONG_CODE, TOO_MANY_TRIES, TOO_MANY_DEVICES, REMOVED, DELETED, DAMAGED, EXPIRED, NO_ANSWER }

    override val message: String get() = when (kind) {
        Kind.OFFLINE -> say(R.string.sync_err_offline)
        Kind.SERVER -> detail?.let { say(R.string.sync_err_server_x, it) } ?: say(R.string.sync_err_server)
        Kind.WRONG_CODE -> say(R.string.sync_err_wrong_code)
        Kind.TOO_MANY_TRIES -> say(R.string.sync_err_too_many_tries)
        Kind.TOO_MANY_DEVICES -> say(R.string.sync_err_too_many_devices)
        Kind.REMOVED -> say(R.string.sync_err_removed)
        Kind.DELETED -> say(R.string.sync_err_deleted)
        Kind.DAMAGED -> say(R.string.sync_err_damaged)
        Kind.EXPIRED -> say(R.string.sync_err_expired)
        Kind.NO_ANSWER -> say(R.string.sync_err_no_answer)
    }
}

// ---- Server API ----

@Serializable data class SyncDeviceInfo(val id: String, val name: String, val platform: String, val seen: Double)

@Serializable data class SyncPetInfo(
    val id: String, val holder: String? = null, val version: Int, val savedAt: Double? = null,
    val uploadedAt: Double? = null, val playing: Boolean = false, val meta: String? = null, val size: Int? = null,
)

@Serializable data class SyncState(val now: Double, val devices: List<SyncDeviceInfo>, val pets: List<SyncPetInfo>)

/** What a device sees of a pet it may not have (kept encrypted next to the save). */
@Serializable data class SyncPetMeta(val model: String, val family: String, val title: String)

/** [onGone] hears (group id, removed) when the server says this device's group is gone: deleted on
 *  another device, or this device removed from it (any thread). */
class SyncClient(val secret: SyncSecret?, val deviceId: String, val server: String = DEFAULT_SERVER,
                 private val onGone: ((String, Boolean) -> Unit)? = null) {
    private fun gone(kind: SyncException.Kind): SyncException {
        secret?.let { onGone?.invoke(it.groupId, kind == SyncException.Kind.REMOVED) }
        return SyncException(kind, 410)
    }

    companion object {
        const val DEFAULT_SERVER = "https://relay.tomomix-relay.workers.dev/sync/v1"
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
        private val JSON_TYPE = "application/json".toMediaType()
        private val BYTES_TYPE = "application/octet-stream".toMediaType()


        /** The new device's side of pairing: leave a key under the code, wait for the secret sealed to it.
         *  Cancel the coroutine to stop waiting; a dropped connection just retries. */
        suspend fun joinWithCode(code: String, server: String = DEFAULT_SERVER): SyncSecret {
            val c = code.uppercase().filter { it.isLetter() }
            if (c.length != 6) throw SyncException(SyncException.Kind.WRONG_CODE)
            val mine = SyncCrypto.newKeyPair()
            val pub = SyncCrypto.publicKeyString(mine)
            val anon = SyncClient(null, "", server)
            val body = buildJsonObject { put("pub", pub) }.toString()
            try { anon.call("POST", "pair/$c/join", body) } catch (e: SyncException) {
                if (e.status == 404) throw SyncException(SyncException.Kind.WRONG_CODE) else throw e
            }
            val deadline = System.currentTimeMillis() + 2 * 60_000
            while (System.currentTimeMillis() < deadline) {
                currentCoroutineContext().ensureActive()
                val r = try { anon.call("POST", "pair/$c/sealed", body) } catch (e: SyncException) {
                    if (e.status == 404) throw SyncException(SyncException.Kind.EXPIRED)
                    // The app was in the background or the network blinked: keep waiting.
                    if (e.kind == SyncException.Kind.OFFLINE) { delay(2000); continue }
                    throw e
                }
                val o = json.parseToJsonElement(r.text()) as JsonObject
                val theirs = o["pub"]?.jsonPrimitive?.content
                val box = o["box"]?.jsonPrimitive?.content
                if (theirs != null && box != null) {
                    val key = SyncCrypto.pairingKey(mine, theirs, c)
                    val bytes = SyncCrypto.open(Base64.getDecoder().decode(box), key)
                    if (bytes.size != SyncSecret.LENGTH) throw SyncException(SyncException.Kind.DAMAGED)
                    return SyncSecret(bytes)
                }
                delay(2000)
            }
            throw SyncException(SyncException.Kind.NO_ANSWER)
        }
    }

    class Response(val status: Int, val body: ByteArray, val headers: okhttp3.Headers) {
        fun text() = body.toString(Charsets.UTF_8)
        fun obj(): JsonObject = runCatching { json.parseToJsonElement(text()) as JsonObject }.getOrDefault(JsonObject(emptyMap()))
    }

    suspend fun call(method: String, path: String, jsonBody: String? = null, bytes: ByteArray? = null,
                     headers: Map<String, String> = emptyMap()): Response = withContext(Dispatchers.IO) {
        val body = when {
            jsonBody != null -> jsonBody.toRequestBody(JSON_TYPE)
            bytes != null -> bytes.toRequestBody(BYTES_TYPE)
            method == "POST" || method == "PUT" -> ByteArray(0).toRequestBody(JSON_TYPE)
            else -> null
        }
        val b = Request.Builder().url("$server/$path").method(method, body)
        secret?.let {
            b.header("X-Sync-Group", it.groupId).header("X-Sync-Auth", it.auth).header("X-Sync-Device", deviceId)
        }
        headers.forEach { (k, v) -> b.header(k, v) }
        val r = try { http.newCall(b.build()).execute() } catch (e: IOException) {
            throw SyncException(SyncException.Kind.OFFLINE)
        }
        r.use {
            val res = Response(it.code, it.body.bytes(), it.headers)
            val error = runCatching { res.obj()["error"]?.jsonPrimitive?.content }.getOrNull()
            when (res.status) {
                in 200..299, 409 -> res
                410 -> throw gone(if (error == "deleted") SyncException.Kind.DELETED else SyncException.Kind.REMOVED)
                // A server from before "deleted" answers a deleted group this way.
                404 -> throw if (error == "no such group" && secret != null) gone(SyncException.Kind.DELETED)
                    else SyncException(SyncException.Kind.SERVER, 404, error)
                429 -> throw SyncException(SyncException.Kind.TOO_MANY_TRIES, 429)
                else -> throw SyncException(SyncException.Kind.SERVER, res.status, error)
            }
        }
    }

    private fun state(r: Response): SyncState = runCatching { json.decodeFromString(SyncState.serializer(), r.text()) }
        .getOrElse { throw SyncException(SyncException.Kind.SERVER, r.status) }

    suspend fun createOrJoinGroup(name: String): SyncState {
        val r = call("POST", "group", buildJsonObject { put("name", name); put("platform", "android") }.toString())
        if (r.status == 409) throw SyncException(SyncException.Kind.TOO_MANY_DEVICES)
        return state(r)
    }

    suspend fun hello(name: String): SyncState {
        val r = call("POST", "hello", buildJsonObject { put("name", name); put("platform", "android") }.toString())
        if (r.status == 409) throw SyncException(SyncException.Kind.TOO_MANY_DEVICES)
        return state(r)
    }

    suspend fun state(): SyncState = state(call("GET", "state"))
    suspend fun markLost(device: String) { call("POST", "device/$device/lost") }
    suspend fun leave() { call("POST", "leave") }
    suspend fun deleteEverything() { call("DELETE", "group") }

    enum class TakeMode(val id: String) { AUTO("auto"), ASK("ask"), FORCE("force") }
    data class TakeResult(val taken: Boolean, val version: Int?, val holder: String?)

    suspend fun take(pet: String, mode: TakeMode): TakeResult {
        val o = call("POST", "pet/$pet/take", buildJsonObject { put("mode", mode.id) }.toString()).obj()
        return TakeResult(o["taken"]?.jsonPrimitive?.booleanOrNull ?: false, o["version"]?.jsonPrimitive?.intOrNull,
            o["holder"]?.jsonPrimitive?.content?.takeIf { o["holder"] !is kotlinx.serialization.json.JsonNull })
    }

    /** Another device's id when it asks for the pet; throws (409) when this device no longer holds it. */
    suspend fun beat(pet: String): String? {
        val r = call("POST", "pet/$pet/beat")
        if (r.status == 409) throw SyncException(SyncException.Kind.SERVER, 409, "moved")
        val ask = r.obj()["ask"]
        return if (ask == null || ask is kotlinx.serialization.json.JsonNull) null else ask.jsonPrimitive.content
    }

    suspend fun release(pet: String) { call("POST", "pet/$pet/release") }

    /** Deletes a pet and its saves from the group, for every device. */
    suspend fun forget(pet: String) { call("DELETE", "pet/$pet") }

    /** The new version, or null when another device holds it now. */
    suspend fun upload(pet: String, sealed: ByteArray, savedAt: Long, meta: String, baseVersion: Int?): Int? {
        val h = mutableMapOf("X-Saved-At" to savedAt.toString(), "X-Meta" to meta)
        baseVersion?.let { h["X-Base-Version"] = it.toString() }
        val r = call("PUT", "pet/$pet", bytes = sealed, headers = h)
        if (r.status == 409) return null
        return r.obj()["version"]?.jsonPrimitive?.intOrNull
    }

    suspend fun download(pet: String): Pair<ByteArray, Int> {
        val r = call("GET", "pet/$pet")
        return r.body to (r.headers["X-Version"]?.toIntOrNull() ?: 0)
    }

    /** Like [download], reporting how much has arrived (bytes so far, of the total) along the way
     *  when the size is known (from the response, or [expected]). */
    suspend fun download(pet: String, expected: Int?, progress: (Long, Long) -> Unit): Pair<ByteArray, Int> = withContext(Dispatchers.IO) {
        val b = Request.Builder().url("$server/pet/$pet").get()
        secret?.let { b.header("X-Sync-Group", it.groupId).header("X-Sync-Auth", it.auth).header("X-Sync-Device", deviceId) }
        val r = try { http.newCall(b.build()).execute() } catch (e: IOException) {
            throw SyncException(SyncException.Kind.OFFLINE)
        }
        r.use {
            when (it.code) {
                in 200..299 -> Unit
                410 -> throw gone(SyncException.Kind.REMOVED)
                429 -> throw SyncException(SyncException.Kind.TOO_MANY_TRIES, 429)
                else -> throw SyncException(SyncException.Kind.SERVER, it.code)
            }
            val length = it.body.contentLength()
            val total = if (length > 0) length else (expected ?: 0).toLong()
            val out = java.io.ByteArrayOutputStream(if (total > 0) total.toInt() else 65_536)
            val buffer = ByteArray(65_536)
            try {
                it.body.byteStream().use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (total > 0) progress(out.size().toLong(), total)
                    }
                }
            } catch (e: IOException) {
                throw SyncException(SyncException.Kind.OFFLINE)
            }
            out.toByteArray() to (it.headers["X-Version"]?.toIntOrNull() ?: 0)
        }
    }

    suspend fun newPairingCode(): String =
        call("POST", "pair").obj()["code"]?.jsonPrimitive?.content ?: throw SyncException(SyncException.Kind.SERVER)

    suspend fun joinerKey(code: String): String? {
        val p = call("GET", "pair/$code").obj()["pub"]
        return if (p == null || p is kotlinx.serialization.json.JsonNull) null else p.jsonPrimitive.content
    }

    suspend fun seal(code: String, joinerKey: String) {
        val s = secret ?: return
        val mine = SyncCrypto.newKeyPair()
        val key = SyncCrypto.pairingKey(mine, joinerKey, code)
        val box = Base64.getEncoder().encodeToString(SyncCrypto.seal(s.bytes, key))
        call("POST", "pair/$code/seal", buildJsonObject { put("pub", SyncCrypto.publicKeyString(mine)); put("box", box) }.toString())
    }
}

// ---- A pet as one bundle ----

/**
 * A pet's save and the few things around it, as one JSON file encrypted
 * before upload. The save is the same file the Export button makes (never
 * the firmware), base64 like iOS's JSONEncoder writes Data.
 */
@Serializable
data class SyncBundle(
    val format: String = FORMAT,
    val version: Int = 1,
    val id: String,
    val model: String,
    val family: String,
    val name: String? = null,
    val theme: String? = null,
    val paused: Boolean = false,
    /** The moment the save is current to (ms since 1970): the receiving device lives the time since. */
    val savedAt: Long,
    /** SHA-256 of the firmware it ran on (never the firmware). */
    val firmware: String? = null,
    /** The export file, base64. */
    val save: String,
    /** A phone game's clock file. */
    val clock: String? = null,
) {
    companion object { const val FORMAT = "tomomix-sync" }
}

val Family.syncName: String get() = when (this) {
    Family.CTAMA -> "ctama"; Family.V1 -> "v1"; Family.T7 -> "t7"; Family.T18 -> "t18"
    Family.V3 -> "v3"; Family.MIX -> "mix"; Family.SMART -> "smart"; Family.PIX -> "pix"; Family.J2ME -> "j2me"; Family.TOMOMIX -> "tomomix"
}

/** Reads a stopped pet's save as a bundle, and puts one back. Callers make sure the engine is stopped. */
object SyncPetCodec : SyncPetFiles {
    private val b64 = Base64.getEncoder()

    override fun firmwareHash(d: TamaDevice): String? {
        if (d.family == Family.TOMOMIX) return null
        val rom = Paths.rom(d.id).takeIf { it.exists() } ?: return null
        val md = MessageDigest.getInstance("SHA-256")
        rom.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) { val n = input.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    override fun bundle(d: TamaDevice): SyncBundle? {
        var savedAt = Settings.caughtUpTo(d.id) ?: System.currentTimeMillis()
        var clock: String? = null
        val save: ByteArray = if (d.family == Family.TOMOMIX) {
            val file = TomomixStore.load() ?: return null
            val export = TomomixExport(save = file, playerName = TomomixController.playerName, album = TomomixAlbum.load())
            savedAt = TomomixStore.saveFile.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis()
            // In the iOS layout, like an exported file.
            TomomixTransfer.toIos(TomomixStore.json.encodeToString(TomomixExport.serializer(), export)).toByteArray()
        } else {
            if (d.family == Family.J2ME) clock = File(Paths.saves, d.id + ".j2clock").takeIf { it.exists() }?.readText()
            SaveTransfer.exportBytes(d) ?: return null
        }
        return SyncBundle(
            id = d.id, model = d.modelID, family = d.family.syncName,
            name = Settings.tamaName(d.id),
            theme = if (d.family == Family.TOMOMIX) null else Settings.themeId(d),
            paused = d.family != Family.TOMOMIX && Settings.isPaused(d.id),
            savedAt = savedAt, firmware = firmwareHash(d), save = b64.encodeToString(save), clock = clock,
        )
    }

    override fun meta(d: TamaDevice) = SyncPetMeta(d.modelID, d.family.syncName, d.title)

    /** Puts a synced copy in place of this device's own (kept in Backups first). The time since savedAt is lived. */
    override fun apply(b: SyncBundle, d: TamaDevice) {
        if (b.format != SyncBundle.FORMAT || b.model != d.modelID) throw SyncException(SyncException.Kind.DAMAGED)
        val save = runCatching { Base64.getDecoder().decode(b.save) }.getOrNull() ?: throw SyncException(SyncException.Kind.DAMAGED)
        if (d.family == Family.TOMOMIX) {
            val export = runCatching {
                TomomixStore.json.decodeFromString(TomomixExport.serializer(), TomomixTransfer.fromAny(save.toString(Charsets.UTF_8)))
            }.getOrNull()
            if (export == null || export.format != TomomixExport.FORMAT) throw SyncException(SyncException.Kind.DAMAGED)
            if (TomomixStore.exists()) Backups.make(d.id, SaveBackup.Reason.BEFORE_SYNC)
            TomomixStore.write(export.save)
            if (export.playerName != null && TomomixController.playerName == null) TomomixController.playerName = export.playerName
            TomomixAlbum.replace(export.album ?: emptyList(), export.save.brain)
            Settings.tomomixRemovedByPlayer = false
            return
        }
        try {
            SaveTransfer.importBytes(d, save, SaveBackup.Reason.BEFORE_SYNC)
        } catch (e: IllegalArgumentException) {
            throw SyncException(SyncException.Kind.DAMAGED)
        } catch (e: IllegalStateException) {
            throw SyncException(SyncException.Kind.DAMAGED)
        }
        if (d.family == Family.J2ME) b.clock?.let { File(Paths.saves, d.id + ".j2clock").writeText(it) }
        Settings.setCaughtUpTo(d.id, minOf(b.savedAt, System.currentTimeMillis()))
        b.theme?.let { Settings.setThemeId(d, it) }
        Settings.setPaused(d.id, b.paused)
        // It was paused earlier, on the other device: unpausing owes nothing.
        Settings.forgetPauseMoment(d.id)
    }
}
