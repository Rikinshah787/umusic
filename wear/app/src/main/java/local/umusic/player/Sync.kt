package local.umusic.player

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject

/** Whether a song is a favourite, and when that was decided (milliseconds since 1970). The newest decision wins. */
data class Like(val on: Boolean, val at: Long)

/** A song on either device. [position] is in seconds. */
data class NowPlaying(
    val id: String,
    val title: String,
    val artist: String,
    val position: Double,
    val playing: Boolean,
)

/** What the two apps tell each other. The iPhone's copy of this format is in WatchSync.swift. */
data class SyncState(val likes: Map<String, Like>, val now: NowPlaying?, val tookOver: Long) {
    fun toJson(): String = JSONObject()
        .put("version", 1)
        .put("likes", likesToJson(likes))
        .put("tookOver", tookOver)
        .apply {
            now?.let {
                put(
                    "now",
                    JSONObject().put("id", it.id).put("title", it.title).put("artist", it.artist)
                        .put("position", it.position).put("playing", it.playing),
                )
            }
        }
        .toString()

    companion object {
        fun fromJson(text: String): SyncState {
            val json = JSONObject(text)
            val now = json.optJSONObject("now")?.let {
                NowPlaying(
                    it.getString("id"), it.getString("title"), it.getString("artist"),
                    it.getDouble("position"), it.getBoolean("playing"),
                )
            }
            return SyncState(likesFromJson(json.getJSONObject("likes")), now, json.getLong("tookOver"))
        }
    }
}

fun likesToJson(likes: Map<String, Like>): JSONObject = JSONObject().apply {
    likes.forEach { (id, like) -> put(id, JSONObject().put("on", like.on).put("at", like.at)) }
}

fun likesFromJson(json: JSONObject): Map<String, Like> = json.keys().asSequence().associateWith { id ->
    json.getJSONObject(id).let { Like(it.getBoolean("on"), it.getLong("at")) }
}

/**
 * Encrypts messages with a key made from the code the iPhone shows.
 * A message is AES-GCM's nonce, ciphertext and tag.
 */
class SyncCipher(code: String) {
    // Slow on purpose, so a recorded message can't be used to guess the short code.
    private val key = SecretKeySpec(
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(code.toCharArray(), "umusic-sync-1".toByteArray(), 200_000, 256)).encoded,
        "AES",
    )

    fun seal(text: String): ByteArray {
        val nonce = ByteArray(NONCE).also(SecureRandom()::nextBytes)
        return nonce + cipher(Cipher.ENCRYPT_MODE, nonce).doFinal(text.toByteArray())
    }

    fun open(box: ByteArray): String =
        String(cipher(Cipher.DECRYPT_MODE, box.copyOf(NONCE)).doFinal(box, NONCE, box.size - NONCE))

    private fun cipher(mode: Int, nonce: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(128, nonce)) }

    private companion object {
        const val NONCE = 12
    }
}

/** Finds umusic on the iPhone over the local Wi-Fi and swaps states with it. */
class PhoneSync(context: Context) {
    enum class Status(val label: String) {
        OFF("Not connected"),
        LOOKING("Looking…"),
        CONNECTED("Connected"),
        WRONG_CODE("Check the code"),
        NOT_FOUND("iPhone not found"),
    }

    private val prefs = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
    private val nsd = context.getSystemService(NsdManager::class.java)

    var code by mutableStateOf(prefs.getString("code", null))
        private set
    var status by mutableStateOf(if (code == null) Status.OFF else Status.LOOKING)
        private set

    private var cipher: Pair<String, SyncCipher>? = null
    private var address: InetSocketAddress? = null

    fun connect(newCode: String) {
        prefs.edit { putString("code", newCode) }
        code = newCode
        status = Status.LOOKING
    }

    fun disconnect() {
        prefs.edit { remove("code") }
        code = null
        cipher = null
        status = Status.OFF
    }

    /** Sends [mine] and returns the iPhone's state, or null when it can't be reached. */
    suspend fun exchange(mine: SyncState): SyncState? {
        val code = code ?: return null
        val key = cipher?.takeIf { it.first == code }?.second
            ?: withContext(Dispatchers.Default) { SyncCipher(code) }.also { cipher = code to it }
        val target = address ?: find().also { address = it }
        val (result, theirs) = if (target == null) {
            Status.NOT_FOUND to null
        } else {
            withContext(Dispatchers.IO) { swap(target, key, mine) }
        }
        // The iPhone's port changes when its app restarts, so look for it again after any failure.
        if (result == Status.NOT_FOUND) address = null
        // The code may have been changed or removed in the meantime.
        if (this.code != code) return null
        status = result
        return theirs
    }

    /** One message each way: a 4-byte length, then the encrypted state. */
    private fun swap(target: InetSocketAddress, key: SyncCipher, mine: SyncState): Pair<Status, SyncState?> = try {
        Socket().use { socket ->
            socket.connect(target, 4_000)
            socket.soTimeout = 6_000
            val box = key.seal(mine.toJson())
            socket.getOutputStream().write(ByteBuffer.allocate(4 + box.size).putInt(box.size).put(box).array())
            val input = DataInputStream(socket.getInputStream())
            val size = input.readInt()
            if (size !in 28..MAX_MESSAGE) throw IOException("Unexpected reply.")
            Status.CONNECTED to SyncState.fromJson(key.open(ByteArray(size).also(input::readFully)))
        }
    } catch (e: EOFException) {
        // The iPhone hangs up without a word when it can't read the message.
        Status.WRONG_CODE to null
    } catch (e: GeneralSecurityException) {
        Status.WRONG_CODE to null
    } catch (e: IOException) {
        Status.NOT_FOUND to null
    } catch (e: JSONException) {
        Status.NOT_FOUND to null
    }

    private suspend fun find(): InetSocketAddress? {
        val found = CompletableDeferred<InetSocketAddress>()
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(service: NsdServiceInfo) = resolve(service, found)
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, discovery)
        try {
            return withTimeoutOrNull(8_000) { found.await() }
        } finally {
            // Throws if discovery never started. Either way it is over.
            runCatching { nsd.stopServiceDiscovery(discovery) }
        }
    }

    @Suppress("DEPRECATION") // The replacement needs Android 14, and Wear OS 3 is Android 11.
    private fun resolve(service: NsdServiceInfo, found: CompletableDeferred<InetSocketAddress>) {
        nsd.resolveService(
            service,
            object : NsdManager.ResolveListener {
                override fun onResolveFailed(service: NsdServiceInfo, error: Int) = Unit
                override fun onServiceResolved(service: NsdServiceInfo) {
                    val all = if (Build.VERSION.SDK_INT >= 34) service.hostAddresses else listOfNotNull(service.host)
                    val host = all.firstOrNull { it is Inet4Address } ?: all.firstOrNull() ?: return
                    found.complete(InetSocketAddress(host, service.port))
                }
            },
        )
    }

    private companion object {
        const val SERVICE = "_umusic._tcp"
        const val MAX_MESSAGE = 1_000_000
    }
}
