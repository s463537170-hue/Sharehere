package com.airlink.share.transfer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.airlink.share.model.DeviceBrand
import com.airlink.share.model.IncomingConsentRequest
import com.airlink.share.model.NearbyDevice
import com.airlink.share.model.ShareableFile
import com.airlink.share.model.TransferDirection
import com.airlink.share.model.TransferFileSummary
import com.airlink.share.model.TransferSession
import com.airlink.share.model.TransferState
import com.airlink.share.security.CryptoManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey

class TransferEngine(
    private val context: Context,
    private val cryptoManager: CryptoManager,
    private val localDeviceName: String,
    private val onSessionFinished: (TransferSession) -> Unit
) {
    companion object {
        private const val TAG = "AirLinkTransfer"
        private const val CHUNK_SIZE = 64 * 1024
        private const val FRAME_FILE_CHUNK: Byte = 1
        private const val FRAME_COMPLETE: Byte = 3
        private const val FRAME_CANCEL: Byte = 4
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _activeSessions = MutableStateFlow<List<TransferSession>>(emptyList())
    val activeSessions: StateFlow<List<TransferSession>> = _activeSessions.asStateFlow()

    private val _pendingConsent = MutableStateFlow<IncomingConsentRequest?>(null)
    val pendingConsent: StateFlow<IncomingConsentRequest?> = _pendingConsent.asStateFlow()

    private val consentResponses = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val pausedSessions = ConcurrentHashMap<String, Boolean>()
    private val cancelledSessions = ConcurrentHashMap<String, Boolean>()

    private var serverSocket: ServerSocket? = null
    var listeningPort: Int = 0
        private set

    fun startServer(): Int {
        if (serverSocket != null && !serverSocket!!.isClosed) return listeningPort
        val ss = ServerSocket(0)
        serverSocket = ss
        listeningPort = ss.localPort
        scope.launch {
            while (!ss.isClosed) {
                try {
                    val client = ss.accept()
                    launch { handleIncomingConnection(client) }
                } catch (e: Exception) {
                    if (!ss.isClosed) Log.e(TAG, "Server accept error", e)
                }
            }
        }
        return listeningPort
    }

    fun stopServer() {
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    fun respondToConsent(sessionId: String, accepted: Boolean) {
        consentResponses[sessionId]?.complete(accepted)
        if (_pendingConsent.value?.sessionId == sessionId) {
            _pendingConsent.value = null
        }
    }

    fun togglePause(sessionId: String) {
        val current = pausedSessions[sessionId] ?: false
        pausedSessions[sessionId] = !current
        updateSession(sessionId) {
            it.copy(state = if (!current) TransferState.PAUSED else TransferState.TRANSFERRING)
        }
    }

    fun cancelTransfer(sessionId: String) {
        cancelledSessions[sessionId] = true
        pausedSessions[sessionId] = false
        updateSession(sessionId) {
            it.copy(state = TransferState.CANCELLED)
        }
    }

    fun sendFilesToDevices(
        targets: List<NearbyDevice>,
        files: List<ShareableFile>
    ) {
        if (files.isEmpty()) return
        targets.forEach { target ->
            scope.launch {
                executeOutgoingTransfer(target, files)
            }
        }
    }

    private suspend fun executeOutgoingTransfer(
        target: NearbyDevice,
        files: List<ShareableFile>
    ) {
        val ip = target.ipAddress
        val port = if (target.port > 0) target.port else listeningPort
        val sessionId = UUID.randomUUID().toString()
        val summaries = files.map { TransferFileSummary(it.name, it.sizeBytes, it.mimeType, it.relativePath) }
        val totalBytes = files.sumOf { it.sizeBytes }

        val initialSession = TransferSession(
            sessionId = sessionId,
            deviceName = target.name,
            deviceBrand = target.brand,
            deviceId = target.id,
            files = summaries,
            totalBytes = totalBytes,
            state = TransferState.PENDING_CONSENT,
            direction = TransferDirection.OUTGOING
        )
        addSession(initialSession)

        if (ip.isNullOrBlank() || port <= 0) {
            val failed = initialSession.copy(
                state = TransferState.FAILED,
                errorMessage = "Device IP/Port unavailable. Pair via QR or Wi-Fi Direct first."
            )
            replaceSession(failed)
            onSessionFinished(failed)
            return
        }

        var attempt = 0
        var resumeFileIndex = 0
        var resumeByteOffset = 0L
        var totalSentAcrossAttempts = 0L

        while (attempt < 3) {
            var socket: Socket? = null
            try {
                socket = Socket()
                socket.connect(InetSocketAddress(ip, port), 8000)
                socket.soTimeout = 30_000

                val input = DataInputStream(socket.getInputStream())
                val output = DataOutputStream(socket.getOutputStream())

                val handshakeOut = JSONObject().apply {
                    put("sessionId", sessionId)
                    put("deviceName", localDeviceName)
                    put("brand", Build.MANUFACTURER)
                    put("pubKey", cryptoManager.publicKeyBase64)
                    put("resumeFileIndex", resumeFileIndex)
                    put("resumeByteOffset", resumeByteOffset)
                }.toString().toByteArray(Charsets.UTF_8)
                output.writeInt(handshakeOut.size)
                output.write(handshakeOut)
                output.flush()

                val peerLen = input.readInt()
                val peerBytes = ByteArray(peerLen)
                input.readFully(peerBytes)
                val peerJson = JSONObject(String(peerBytes, Charsets.UTF_8))
                val sessionKey = cryptoManager.deriveSessionKey(peerJson.getString("pubKey"))

                val offerJson = JSONObject().apply {
                    put("totalBytes", totalBytes)
                    put("files", JSONArray().apply {
                        files.forEach { f ->
                            put(JSONObject().apply {
                                put("name", f.name)
                                put("size", f.sizeBytes)
                                put("mime", f.mimeType)
                                put("relPath", f.relativePath)
                            })
                        }
                    })
                }.toString().toByteArray(Charsets.UTF_8)
                writeEncryptedFrame(output, sessionKey, offerJson)

                val consentBytes = readEncryptedFrame(input, sessionKey)
                val consentJson = JSONObject(String(consentBytes, Charsets.UTF_8))
                if (!consentJson.optBoolean("accepted", false)) {
                    val declined = initialSession.copy(state = TransferState.DECLINED)
                    replaceSession(declined)
                    onSessionFinished(declined)
                    return
                }

                updateSession(sessionId) { it.copy(state = TransferState.TRANSFERRING) }

                val buffer = ByteArray(CHUNK_SIZE)
                var lastSpeedCheckMs = System.currentTimeMillis()
                var bytesSinceSpeedCheck = 0L

                for (index in resumeFileIndex until files.size) {
                    val file = files[index]
                    val startOffset = if (index == resumeFileIndex) resumeByteOffset else 0L
                    var currentOffset = startOffset

                    context.contentResolver.openInputStream(file.uri)?.use { stream ->
                        if (startOffset > 0) {
                            stream.skip(startOffset)
                        }
                        while (true) {
                            if (cancelledSessions[sessionId] == true) {
                                output.writeByte(FRAME_CANCEL.toInt())
                                output.flush()
                                val cancelled = _activeSessions.value.first { it.sessionId == sessionId }
                                onSessionFinished(cancelled)
                                return
                            }

                            while (pausedSessions[sessionId] == true) {
                                delay(200)
                                if (cancelledSessions[sessionId] == true) break
                            }

                            val read = stream.read(buffer)
                            if (read <= 0) break

                            val chunkPayload = ByteArray(8 + read)
                            chunkPayload[0] = ((index shr 24) and 0xFF).toByte()
                            chunkPayload[1] = ((index shr 16) and 0xFF).toByte()
                            chunkPayload[2] = ((index shr 8) and 0xFF).toByte()
                            chunkPayload[3] = (index and 0xFF).toByte()
                            chunkPayload[4] = ((read shr 24) and 0xFF).toByte()
                            chunkPayload[5] = ((read shr 16) and 0xFF).toByte()
                            chunkPayload[6] = ((read shr 8) and 0xFF).toByte()
                            chunkPayload[7] = (read and 0xFF).toByte()
                            System.arraycopy(buffer, 0, chunkPayload, 8, read)

                            output.writeByte(FRAME_FILE_CHUNK.toInt())
                            writeEncryptedFrame(output, sessionKey, chunkPayload)

                            currentOffset += read
                            totalSentAcrossAttempts += read
                            bytesSinceSpeedCheck += read
                            resumeFileIndex = index
                            resumeByteOffset = currentOffset

                            val now = System.currentTimeMillis()
                            val elapsed = now - lastSpeedCheckMs
                            if (elapsed >= 350) {
                                val speed = (bytesSinceSpeedCheck * 1000L) / elapsed.coerceAtLeast(1)
                                updateSession(sessionId) {
                                    it.copy(
                                        transferredBytes = totalSentAcrossAttempts,
                                        speedBytesPerSec = speed
                                    )
                                }
                                lastSpeedCheckMs = now
                                bytesSinceSpeedCheck = 0L
                            }
                        }
                    }
                    resumeByteOffset = 0L
                }

                output.writeByte(FRAME_COMPLETE.toInt())
                output.flush()

                val completed = _activeSessions.value.firstOrNull { it.sessionId == sessionId }
                    ?.copy(
                        state = TransferState.COMPLETED,
                        transferredBytes = totalBytes,
                        speedBytesPerSec = 0L
                    ) ?: initialSession.copy(state = TransferState.COMPLETED)
                replaceSession(completed)
                onSessionFinished(completed)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Transfer attempt ${attempt + 1} interrupted: ${e.message}")
                attempt++
                if (attempt < 3 && cancelledSessions[sessionId] != true) {
                    updateSession(sessionId) { it.copy(state = TransferState.RECOVERING) }
                    delay(1500L * attempt)
                } else {
                    val failed = (_activeSessions.value.firstOrNull { it.sessionId == sessionId } ?: initialSession)
                        .copy(
                            state = TransferState.FAILED,
                            errorMessage = e.localizedMessage ?: "Connection lost"
                        )
                    replaceSession(failed)
                    onSessionFinished(failed)
                    return
                }
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private suspend fun handleIncomingConnection(socket: Socket) {
        var sessionId = ""
        try {
            socket.soTimeout = 30_000
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())

            val peerLen = input.readInt()
            val peerBytes = ByteArray(peerLen)
            input.readFully(peerBytes)
            val peerJson = JSONObject(String(peerBytes, Charsets.UTF_8))

            sessionId = peerJson.getString("sessionId")
            val senderName = peerJson.optString("deviceName", "AIRLINK Sender")
            val senderBrand = DeviceBrand.fromManufacturer(peerJson.optString("brand"))
            val senderPubKey = peerJson.getString("pubKey")
            val fingerprint = cryptoManager.fingerprintOf(senderPubKey)
            val sessionKey = cryptoManager.deriveSessionKey(senderPubKey)

            val ourHandshake = JSONObject().apply {
                put("deviceName", localDeviceName)
                put("pubKey", cryptoManager.publicKeyBase64)
            }.toString().toByteArray(Charsets.UTF_8)
            output.writeInt(ourHandshake.size)
            output.write(ourHandshake)
            output.flush()

            val offerBytes = readEncryptedFrame(input, sessionKey)
            val offerJson = JSONObject(String(offerBytes, Charsets.UTF_8))
            val totalBytes = offerJson.getLong("totalBytes")
            val filesArray = offerJson.getJSONArray("files")
            val files = (0 until filesArray.length()).map { i ->
                val obj = filesArray.getJSONObject(i)
                TransferFileSummary(
                    name = obj.getString("name"),
                    sizeBytes = obj.getLong("size"),
                    mimeType = obj.optString("mime", "application/octet-stream"),
                    relativePath = obj.optString("relPath", obj.getString("name"))
                )
            }

            val deferred = CompletableDeferred<Boolean>()
            consentResponses[sessionId] = deferred
            _pendingConsent.value = IncomingConsentRequest(
                sessionId = sessionId,
                senderName = senderName,
                senderBrand = senderBrand,
                senderFingerprint = fingerprint,
                files = files,
                totalBytes = totalBytes
            )

            val accepted = deferred.await()
            consentResponses.remove(sessionId)

            val consentPayload = JSONObject().apply {
                put("accepted", accepted)
            }.toString().toByteArray(Charsets.UTF_8)
            writeEncryptedFrame(output, sessionKey, consentPayload)

            if (!accepted) {
                return
            }

            val incomingSession = TransferSession(
                sessionId = sessionId,
                deviceName = senderName,
                deviceBrand = senderBrand,
                deviceId = "incoming_$senderName",
                files = files,
                totalBytes = totalBytes,
                state = TransferState.TRANSFERRING,
                direction = TransferDirection.INCOMING
            )
            addSession(incomingSession)

            val openOutputs = mutableMapOf<Int, Pair<OutputStream, String>>()
            val savedPaths = mutableListOf<String>()
            var totalReceived = 0L

            try {
                while (true) {
                    val frameType = input.readByte()
                    when (frameType) {
                        FRAME_FILE_CHUNK -> {
                            val decrypted = readEncryptedFrame(input, sessionKey)
                            val fileIdx = ((decrypted[0].toInt() and 0xFF) shl 24) or
                                ((decrypted[1].toInt() and 0xFF) shl 16) or
                                ((decrypted[2].toInt() and 0xFF) shl 8) or
                                (decrypted[3].toInt() and 0xFF)
                            val chunkLen = ((decrypted[4].toInt() and 0xFF) shl 24) or
                                ((decrypted[5].toInt() and 0xFF) shl 16) or
                                ((decrypted[6].toInt() and 0xFF) shl 8) or
                                (decrypted[7].toInt() and 0xFF)

                            val outPair = openOutputs.getOrPut(fileIdx) {
                                createOutputStreamForReceivedFile(files[fileIdx])
                            }
                            outPair.first.write(decrypted, 8, chunkLen)
                            totalReceived += chunkLen
                            updateSession(sessionId) {
                                it.copy(transferredBytes = totalReceived)
                            }
                        }

                        FRAME_COMPLETE -> {
                            openOutputs.values.forEach { (os, path) ->
                                os.flush()
                                os.close()
                                savedPaths.add(path)
                            }
                            val done = incomingSession.copy(
                                state = TransferState.COMPLETED,
                                transferredBytes = totalBytes,
                                savedPaths = savedPaths
                            )
                            replaceSession(done)
                            onSessionFinished(done)
                            break
                        }

                        FRAME_CANCEL -> {
                            openOutputs.values.forEach { (os, _) -> os.close() }
                            updateSession(sessionId) { it.copy(state = TransferState.CANCELLED) }
                            break
                        }
                    }
                }
            } finally {
                openOutputs.values.forEach { (os, _) ->
                    try { os.close() } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Incoming transfer failed", e)
            if (sessionId.isNotBlank()) {
                updateSession(sessionId) {
                    it.copy(state = TransferState.FAILED, errorMessage = e.localizedMessage)
                }
            }
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun createOutputStreamForReceivedFile(file: TransferFileSummary): Pair<OutputStream, String> {
        val safeRelative = file.relativePath.replace("..", "").trimStart('/')
        val subFolder = safeRelative.substringBeforeLast('/', "")
        val fileName = safeRelative.substringAfterLast('/')

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relDir = if (subFolder.isNotBlank()) {
                "${Environment.DIRECTORY_DOWNLOADS}/AIRLINK/$subFolder"
            } else {
                "${Environment.DIRECTORY_DOWNLOADS}/AIRLINK"
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, file.mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, relDir)
            }
            val uri: Uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Cannot create download entry")
            val os = context.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Cannot open download stream")
            os to uri.toString()
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                if (subFolder.isNotBlank()) "AIRLINK/$subFolder" else "AIRLINK"
            )
            dir.mkdirs()
            val outFile = File(dir, fileName)
            FileOutputStream(outFile) to outFile.absolutePath
        }
    }

    private fun writeEncryptedFrame(output: DataOutputStream, key: SecretKey, plain: ByteArray) {
        val encrypted = cryptoManager.encrypt(key, plain)
        output.writeInt(encrypted.size)
        output.write(encrypted)
        output.flush()
    }

    private fun readEncryptedFrame(input: DataInputStream, key: SecretKey): ByteArray {
        val len = input.readInt()
        require(len in 1..(4 * 1024 * 1024)) { "Invalid frame size: $len" }
        val buf = ByteArray(len)
        input.readFully(buf)
        return cryptoManager.decrypt(key, buf)
    }

    private fun addSession(session: TransferSession) {
        _activeSessions.update { listOf(session) + it }
    }

    private fun replaceSession(session: TransferSession) {
        _activeSessions.update { list ->
            list.map { if (it.sessionId == session.sessionId) session else it }
        }
    }

    private fun updateSession(sessionId: String, transform: (TransferSession) -> TransferSession) {
        _activeSessions.update { list ->
            list.map { if (it.sessionId == sessionId) transform(it) else it }
        }
    }
}
