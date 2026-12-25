package com.tclremote.app.protocol

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

data class VolumeInfo(
    val level: Int,
    val max: Int,
    val muted: Boolean
)

data class TvDeviceInfo(
    val model: String = "",
    val vendor: String = "",
    val appVersion: String = ""
)

sealed class ConnectionState {
    data object Disconnected : ConnectionState()
    data class Connecting(val host: String) : ConnectionState()
    data class PairingPrompt(val host: String, val tvName: String) : ConnectionState()
    data class Connected(val host: String, val tvName: String, val isOn: Boolean = true) : ConnectionState()
    data class Error(val message: String, val needsPairing: Boolean = false) : ConnectionState()
}

/**
 * Full implementation of the Android TV Remote Protocol v2:
 * - Pairing over TLS port 6467 using polo.proto OuterMessage
 * - Remote control, ping/pong, volume status, IME text input, and app link launch
 *   over TLS port 6466 using remotemessage.proto RemoteMessage
 */
class AtvRemoteClient(
    private val certManager: CertificateManager,
    private val clientName: String = "TCL Remote"
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendExecutor = Executors.newSingleThreadExecutor()

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _volume = MutableStateFlow<VolumeInfo?>(null)
    val volume: StateFlow<VolumeInfo?> = _volume.asStateFlow()

    private val _currentApp = MutableStateFlow<String>("")
    val currentApp: StateFlow<String> = _currentApp.asStateFlow()

    private var remoteSocket: SSLSocket? = null
    private var remoteOut: OutputStream? = null
    private var readerJob: Job? = null
    private var reconnectJob: Job? = null

    private var pairingSocket: SSLSocket? = null
    private var pairingIn: InputStream? = null
    private var pairingOut: OutputStream? = null
    private var pairingServerCert: X509Certificate? = null
    private var pairingHost: String = ""
    private var pairingTvName: String = ""

    private var activeHost: String? = null
    private var activeTvName: String = "TCL Android TV"
    private var activeFeatures: Int = TvKeyCodes.DEFAULT_REQUESTED_FEATURES
    @Volatile private var imeCounter: Int = 0
    @Volatile private var imeFieldCounter: Int = 0
    @Volatile private var hasImeCounter: Boolean = false
    @Volatile private var hasImeFieldCounter: Boolean = false
    @Volatile private var isTvOn: Boolean = true
    @Volatile private var manuallyDisconnected: Boolean = false

    fun connect(host: String, tvName: String = host) {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) return
        manuallyDisconnected = false
        activeHost = cleanHost
        activeTvName = tvName.ifBlank { cleanHost }
        cancelPairing()
        closeRemoteSocket()
        reconnectJob?.cancel()

        readerJob = scope.launch {
            runRemoteSession(cleanHost, activeTvName, allowAutoReconnect = true)
        }
    }

    fun disconnect() {
        manuallyDisconnected = true
        reconnectJob?.cancel()
        readerJob?.cancel()
        cancelPairing()
        closeRemoteSocket()
        _state.value = ConnectionState.Disconnected
    }

    fun destroy() {
        disconnect()
        sendExecutor.shutdownNow()
    }

    private suspend fun runRemoteSession(host: String, tvName: String, allowAutoReconnect: Boolean) {
        _state.value = ConnectionState.Connecting(host)
        var needPairing = false
        try {
            val sslBundle = certManager.createSslBundle()
            val socket = sslBundle.sslContext.socketFactory.createSocket() as SSLSocket
            socket.connect(InetSocketAddress(host, REMOTE_PORT), CONNECT_TIMEOUT_MS)
            socket.soTimeout = READ_TIMEOUT_MS
            socket.startHandshake()

            remoteSocket = socket
            val input = socket.inputStream
            remoteOut = socket.outputStream

            hasImeCounter = false
            hasImeFieldCounter = false
            imeCounter = 0
            imeFieldCounter = 0
            activeFeatures = TvKeyCodes.DEFAULT_REQUESTED_FEATURES

            while (socket.isConnected && !socket.isClosed) {
                val frame = ProtoCodec.readDelimitedMessage(input)
                handleRemoteMessage(frame, host, tvName)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SSLException) {
            Log.w(TAG, "TLS error on remote port: ${e.message}")
            needPairing = true
            _state.value = ConnectionState.Error(
                message = "TV ke saath pehle pairing zaroori hai",
                needsPairing = true
            )
        } catch (e: Exception) {
            Log.w(TAG, "Remote session ended: ${e.message}")
            if (!manuallyDisconnected) {
                _state.value = ConnectionState.Error(
                    message = "Connection toot gaya — dobara connect ho raha hai...",
                    needsPairing = false
                )
            }
        } finally {
            closeRemoteSocket()
        }

        if (allowAutoReconnect && !manuallyDisconnected && !needPairing) {
            reconnectJob?.cancel()
            reconnectJob = scope.launch {
                delay(3000)
                if (!manuallyDisconnected && activeHost == host) {
                    runRemoteSession(host, tvName, allowAutoReconnect = true)
                }
            }
        }
    }

    private fun handleRemoteMessage(raw: ByteArray, host: String, tvName: String) {
        val msg = ProtoReader(raw)
        when {
            msg.hasField(1) -> { // remote_configure
                val cfg = msg.firstField(1)!!.asReader()
                val supported = cfg.firstField(1)?.asInt() ?: TvKeyCodes.DEFAULT_REQUESTED_FEATURES
                activeFeatures = TvKeyCodes.DEFAULT_REQUESTED_FEATURES and supported
                if ((activeFeatures and TvKeyCodes.FEATURE_KEY) == 0) {
                    // Fallback: keep ping & key bits if TV reports an unexpected mask
                    activeFeatures = activeFeatures or TvKeyCodes.FEATURE_PING or TvKeyCodes.FEATURE_KEY
                }
                val response = ProtoWriter().apply {
                    writeMessageField(1) {
                        writeInt32Field(1, activeFeatures)
                        writeMessageField(2) {
                            writeInt32Field(3, 1) // unknown1
                            writeStringField(4, "1") // unknown2
                            writeStringField(5, "atvremote") // package_name
                            writeStringField(6, "1.0.0") // app_version
                        }
                    }
                }.toByteArray()
                sendRaw(response)
            }

            msg.hasField(2) -> { // remote_set_active
                val response = ProtoWriter().apply {
                    writeMessageField(2) {
                        writeInt32Field(1, activeFeatures)
                    }
                }.toByteArray()
                sendRaw(response)
            }

            msg.hasField(8) -> { // remote_ping_request
                val pingVal = msg.firstField(8)!!.asReader().firstField(1)?.asInt() ?: 0
                val response = ProtoWriter().apply {
                    writeMessageField(9) { // remote_ping_response
                        writeInt32Field(1, pingVal)
                    }
                }.toByteArray()
                sendRaw(response)
            }

            msg.hasField(40) -> { // remote_start
                val started = msg.firstField(40)!!.asReader().firstField(1)?.asBool() ?: true
                isTvOn = started
                _state.value = ConnectionState.Connected(host, tvName, isOn = started)
            }

            msg.hasField(50) -> { // remote_set_volume_level
                val vol = msg.firstField(50)!!.asReader()
                val max = vol.firstField(6)?.asInt() ?: 100
                val level = vol.firstField(7)?.asInt() ?: 0
                val muted = vol.firstField(8)?.asBool() ?: false
                _volume.value = VolumeInfo(level = level, max = max, muted = muted)
            }

            msg.hasField(20) -> { // remote_ime_key_inject
                val inject = msg.firstField(20)!!.asReader()
                inject.firstField(1)?.asReader()?.let { appInfo ->
                    appInfo.firstField(12)?.asString()?.let { pkg -> _currentApp.value = pkg }
                    val counter = appInfo.firstField(1)?.asInt() ?: 0
                    imeCounter = counter
                    hasImeCounter = counter != 0
                }
                inject.firstField(2)?.asReader()?.let { fieldStatus ->
                    val fc = fieldStatus.firstField(1)?.asInt() ?: 0
                    imeFieldCounter = fc
                    hasImeFieldCounter = fc != 0
                }
            }

            msg.hasField(22) -> { // remote_ime_show_request
                val req = msg.firstField(22)!!.asReader()
                req.firstField(2)?.asReader()?.let { fieldStatus ->
                    imeFieldCounter = fieldStatus.firstField(1)?.asInt() ?: 0
                    hasImeFieldCounter = true
                }
            }

            msg.hasField(21) -> { // remote_ime_batch_edit
                val edit = msg.firstField(21)!!.asReader()
                if (!hasImeCounter) imeCounter = edit.firstField(1)?.asInt() ?: 0
                if (!hasImeFieldCounter) imeFieldCounter = edit.firstField(2)?.asInt() ?: 0
            }

            msg.hasField(3) -> { // remote_error
                Log.w(TAG, "TV returned remote_error")
            }
        }
    }

    fun sendKey(keyCode: Int, direction: Int = TvKeyCodes.DIR_SHORT): Boolean {
        if (remoteOut == null || remoteSocket?.isClosed != false) return false
        val payload = ProtoWriter().apply {
            writeMessageField(10) { // remote_key_inject
                writeInt32Field(1, keyCode)
                writeInt32Field(2, direction)
            }
        }.toByteArray()
        sendRaw(payload)
        return true
    }

    fun sendAppLink(appLink: String): Boolean {
        if (remoteOut == null || remoteSocket?.isClosed != false || appLink.isBlank()) return false
        val payload = ProtoWriter().apply {
            writeMessageField(90) { // remote_app_link_launch_request
                writeStringField(1, appLink.trim())
            }
        }.toByteArray()
        sendRaw(payload)
        return true
    }

    fun sendText(text: String): Boolean {
        if (remoteOut == null || remoteSocket?.isClosed != false || text.isEmpty()) return false
        val payload = ProtoWriter().apply {
            writeMessageField(21) { // remote_ime_batch_edit
                writeInt32Field(1, imeCounter)
                writeInt32Field(2, imeFieldCounter)
                writeMessageField(3) { // edit_info
                    writeInt32Field(1, 1) // insert
                    writeMessageField(2) { // text_field_status (RemoteImeObject)
                        writeInt32Field(1, text.length) // start
                        writeInt32Field(2, text.length) // end
                        writeStringField(3, text) // value
                    }
                }
            }
        }.toByteArray()
        sendRaw(payload)
        return true
    }

    private fun sendRaw(payload: ByteArray) {
        val out = remoteOut ?: return
        sendExecutor.execute {
            try {
                ProtoCodec.writeDelimitedMessage(payload, out)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to write frame: ${e.message}")
            }
        }
    }

    /**
     * Initiates Android TV Remote v2 pairing over TLS port 6467.
     * Upon success, the TV screen displays a 6-character hex pairing code.
     */
    suspend fun startPairing(host: String, tvName: String = host): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanHost = host.trim()
            require(cleanHost.isNotEmpty()) { "Valid IP address enter karein" }
            manuallyDisconnected = true
            reconnectJob?.cancel()
            readerJob?.cancel()
            closeRemoteSocket()
            cancelPairing()

            _state.value = ConnectionState.Connecting(cleanHost)
            val sslBundle = certManager.createSslBundle()
            val socket = sslBundle.sslContext.socketFactory.createSocket() as SSLSocket
            socket.connect(InetSocketAddress(cleanHost, PAIRING_PORT), CONNECT_TIMEOUT_MS)
            socket.soTimeout = PAIRING_READ_TIMEOUT_MS
            socket.startHandshake()

            val serverCert = sslBundle.serverCertificateRef.get()
                ?: (socket.session.peerCertificates.firstOrNull() as? X509Certificate)
                ?: throw IllegalStateException("TV certificate nahi mila")

            val input = socket.inputStream
            val output = socket.outputStream
            pairingSocket = socket
            pairingIn = input
            pairingOut = output
            pairingServerCert = serverCert
            pairingHost = cleanHost
            pairingTvName = tvName.ifBlank { cleanHost }

            // 1. Send PairingRequest
            val pairingReq = ProtoWriter().apply {
                writeInt32Field(1, 2) // protocol_version = 2
                writeInt32Field(2, STATUS_OK)
                writeMessageField(10) { // pairing_request
                    writeStringField(1, "atvremote") // service_name
                    writeStringField(2, clientName) // client_name
                }
            }.toByteArray()
            ProtoCodec.writeDelimitedMessage(pairingReq, output)

            // Loop until configuration_ack (field 31) arrives
            while (true) {
                val reply = ProtoReader(ProtoCodec.readDelimitedMessage(input))
                val status = reply.firstField(2)?.asInt() ?: STATUS_ERROR
                if (status != STATUS_OK) {
                    throw IllegalStateException("TV ne pairing reject kar di (status $status)")
                }

                when {
                    reply.hasField(11) -> { // pairing_request_ack
                        reply.firstField(11)?.asReader()?.firstField(1)?.asString()?.takeIf { it.isNotBlank() }?.let {
                            pairingTvName = it
                        }
                        val optionsMsg = ProtoWriter().apply {
                            writeInt32Field(1, 2)
                            writeInt32Field(2, STATUS_OK)
                            writeMessageField(20) { // options
                                writeMessageField(1) { // input_encodings
                                    writeInt32Field(1, ENCODING_HEX)
                                    writeInt32Field(2, 6)
                                }
                                writeInt32Field(3, ROLE_INPUT) // preferred_role
                            }
                        }.toByteArray()
                        ProtoCodec.writeDelimitedMessage(optionsMsg, output)
                    }

                    reply.hasField(20) -> { // options from TV
                        val cfgMsg = ProtoWriter().apply {
                            writeInt32Field(1, 2)
                            writeInt32Field(2, STATUS_OK)
                            writeMessageField(30) { // configuration
                                writeMessageField(1) { // encoding
                                    writeInt32Field(1, ENCODING_HEX)
                                    writeInt32Field(2, 6)
                                }
                                writeInt32Field(2, ROLE_INPUT) // client_role
                            }
                        }.toByteArray()
                        ProtoCodec.writeDelimitedMessage(cfgMsg, output)
                    }

                    reply.hasField(31) -> { // configuration_ack -> TV is now showing 6-char hex PIN
                        _state.value = ConnectionState.PairingPrompt(pairingHost, pairingTvName)
                        return@runCatching
                    }

                    else -> throw IllegalStateException("Unexpected pairing response from TV")
                }
            }
        }.onFailure {
            cancelPairing()
            _state.value = ConnectionState.Error(it.message ?: "TV se connect nahi ho saka", needsPairing = true)
        }
    }

    /**
     * Completes pairing using the 6-character hex code displayed on the TV screen.
     */
    suspend fun finishPairing(pairingCode: String): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val serverCert = pairingServerCert ?: throw IllegalStateException("Pairing session expire ho gaya — dobara try karein")
            val output = pairingOut ?: throw IllegalStateException("Pairing connection band ho gaya")
            val input = pairingIn ?: throw IllegalStateException("Pairing connection band ho gaya")
            val clientCert = certManager.getOrCreateIdentity().certificate

            val secretHash = CertificateManager.computePairingSecret(clientCert, serverCert, pairingCode)

            val secretMsg = ProtoWriter().apply {
                writeInt32Field(1, 2)
                writeInt32Field(2, STATUS_OK)
                writeMessageField(40) { // secret
                    writeBytesField(1, secretHash)
                }
            }.toByteArray()
            ProtoCodec.writeDelimitedMessage(secretMsg, output)

            val ack = ProtoReader(ProtoCodec.readDelimitedMessage(input))
            val status = ack.firstField(2)?.asInt() ?: STATUS_ERROR
            if (status != STATUS_OK || !ack.hasField(41)) {
                throw SecurityException("TV ne code accept nahi kiya (status $status)")
            }

            val resultHost = pairingHost
            val resultName = pairingTvName
            cancelPairing()
            Pair(resultHost, resultName)
        }
    }

    fun cancelPairing() {
        try {
            pairingSocket?.close()
        } catch (_: Exception) {
        }
        pairingSocket = null
        pairingIn = null
        pairingOut = null
        pairingServerCert = null
    }

    private fun closeRemoteSocket() {
        try {
            remoteSocket?.close()
        } catch (_: Exception) {
        }
        remoteSocket = null
        remoteOut = null
    }

    companion object {
        private const val TAG = "AtvRemoteClient"
        const val REMOTE_PORT = 6466
        const val PAIRING_PORT = 6467
        private const val CONNECT_TIMEOUT_MS = 6000
        private const val READ_TIMEOUT_MS = 20000
        private const val PAIRING_READ_TIMEOUT_MS = 15000

        private const val STATUS_OK = 200
        private const val STATUS_ERROR = 400
        private const val ENCODING_HEX = 3
        private const val ROLE_INPUT = 1
    }
}
