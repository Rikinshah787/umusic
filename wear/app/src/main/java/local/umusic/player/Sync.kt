package local.umusic.player

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.ParcelUuid
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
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

/** Finds umusic on the iPhone, over Bluetooth or the local Wi-Fi, and swaps states with it. */
class PhoneSync(private val context: Context) {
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

    /** Stays open: once umusic is in the background on the iPhone, it can't be found over Bluetooth again. */
    private var channel: BluetoothSocket? = null

    val canUseBluetooth
        get() = bluetoothPermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun connect(newCode: String) {
        prefs.edit { putString("code", newCode) }
        closeChannel()
        code = newCode
        status = Status.LOOKING
    }

    fun disconnect() {
        prefs.edit { remove("code") }
        closeChannel()
        code = null
        cipher = null
        status = Status.OFF
    }

    /** Sends [mine] and returns the iPhone's state, or null when it can't be reached. */
    suspend fun exchange(mine: SyncState): SyncState? {
        val code = code ?: return null
        val key = cipher?.takeIf { it.first == code }?.second
            ?: withContext(Dispatchers.Default) { SyncCipher(code) }.also { cipher = code to it }
        val (result, theirs) = talk(key, mine)
        // The code may have been changed or removed in the meantime.
        if (this.code != code) return null
        status = result
        return theirs
    }

    /** Uses the way that worked last time, or else whichever of Bluetooth and Wi-Fi finds the iPhone first. */
    private suspend fun talk(key: SyncCipher, mine: SyncState): Pair<Status, SyncState?> {
        channel?.let { open ->
            val answer = overBluetooth(open, key, mine)
            if (answer.first != Status.NOT_FOUND) return answer
        }
        address?.let { known ->
            val answer = overWifi(known, key, mine)
            if (answer.first != Status.NOT_FOUND) return answer
            // The iPhone's port changes when its app restarts, so look for it again.
            address = null
        }
        val found = merge(flow { emit(findNearby()) }, flow { emit(findOnWifi()) }).filterNotNull().firstOrNull()
        if (found is Nearby) {
            val answer = open(found)?.let { overBluetooth(it, key, mine) }
            if (answer != null && answer.first != Status.NOT_FOUND) return answer
        }
        val target = found as? InetSocketAddress ?: findOnWifi() ?: return Status.NOT_FOUND to null
        return overWifi(target, key, mine).also { if (it.first != Status.NOT_FOUND) address = target }
    }

    private suspend fun overWifi(target: InetSocketAddress, key: SyncCipher, mine: SyncState) =
        withContext(Dispatchers.IO) {
            swap(key, mine) {
                Socket().apply {
                    try {
                        connect(target, 4_000)
                        soTimeout = 6_000
                    } catch (e: IOException) {
                        close()
                        throw e
                    }
                }.let { Link(it.getInputStream(), it.getOutputStream(), it::close) }
            }
        }

    private suspend fun overBluetooth(socket: BluetoothSocket, key: SyncCipher, mine: SyncState) =
        closingAfter(10_000, socket) {
            swap(key, mine) { Link(socket.inputStream, socket.outputStream) {} }
        }.also { if (it.first != Status.CONNECTED) closeChannel() }

    private fun closeChannel() {
        channel?.let { runCatching { it.close() } }
        channel = null
    }

    /** Bluetooth sockets have no timeouts of their own. Closing one makes it give up. */
    private suspend fun <T> closingAfter(millis: Long, socket: BluetoothSocket, work: () -> T): T = coroutineScope {
        val timeout = launch {
            delay(millis)
            runCatching { socket.close() }
        }
        withContext(Dispatchers.IO) { work() }.also { timeout.cancel() }
    }

    private class Link(val input: InputStream, val output: OutputStream, val close: () -> Unit)

    /** One message each way: a 4-byte length, then the encrypted state. */
    private fun swap(key: SyncCipher, mine: SyncState, connect: () -> Link): Pair<Status, SyncState?> = try {
        val link = connect()
        try {
            val box = key.seal(mine.toJson())
            link.output.write(ByteBuffer.allocate(4 + box.size).putInt(box.size).put(box).array())
            val input = DataInputStream(link.input)
            val size = input.readInt()
            // Over Bluetooth, the iPhone answers a message it can't read with an empty one.
            if (size == 0) throw EOFException()
            if (size !in 28..MAX_MESSAGE) throw IOException("Unexpected reply.")
            Status.CONNECTED to SyncState.fromJson(key.open(ByteArray(size).also(input::readFully)))
        } finally {
            link.close()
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

    private class Nearby(val device: BluetoothDevice, val number: Int)

    /** The iPhone advertises its channel's number as its name: "u" and the number. */
    @SuppressLint("MissingPermission") // Checked by canUseBluetooth.
    private suspend fun findNearby(): Nearby? {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (!canUseBluetooth || adapter?.isEnabled != true) return null
        val scanner = adapter.bluetoothLeScanner ?: return null
        val found = CompletableDeferred<Nearby?>()
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) {
                val number = result.scanRecord?.deviceName?.removePrefix("u")?.toIntOrNull() ?: return
                found.complete(Nearby(result.device, number))
            }

            override fun onScanFailed(error: Int) {
                found.complete(null)
            }
        }
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(BLUETOOTH_SERVICE)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        // Throws if Bluetooth was turned off just now.
        runCatching { scanner.startScan(listOf(filter), settings, callback) }.onFailure { return null }
        try {
            return withTimeoutOrNull(8_000) { found.await() }
        } finally {
            // Throws for the same reason.
            runCatching { scanner.stopScan(callback) }
        }
    }

    @SuppressLint("MissingPermission") // Only called with what findNearby found.
    private suspend fun open(phone: Nearby): BluetoothSocket? = try {
        // "Insecure" means without pairing. The messages are encrypted with the code.
        val socket = phone.device.createInsecureL2capChannel(phone.number)
        try {
            closingAfter(10_000, socket) { socket.connect() }
            socket.also { channel = it }
        } catch (e: IOException) {
            runCatching { socket.close() }
            null
        }
    } catch (e: IOException) {
        null
    }

    private suspend fun findOnWifi(): InetSocketAddress? {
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

    companion object {
        private const val SERVICE = "_umusic._tcp"
        private const val MAX_MESSAGE = 1_000_000

        /** The iPhone's copy is in BluetoothLink.swift. */
        private val BLUETOOTH_SERVICE = UUID.fromString("7E1B6C5A-3F0D-4C58-9B1E-2A6D75A1C0E4")

        val bluetoothPermissions =
            if (Build.VERSION.SDK_INT >= 31) {
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
    }
}
