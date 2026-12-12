package com.airlink.share.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.airlink.share.data.TransferHistoryRepository
import com.airlink.share.discovery.BleDiscoveryManager
import com.airlink.share.model.FileCategory
import com.airlink.share.model.IncomingConsentRequest
import com.airlink.share.model.NearbyDevice
import com.airlink.share.model.QrPairingPayload
import com.airlink.share.model.ShareableFile
import com.airlink.share.model.TransferSession
import com.airlink.share.qr.QrPairingManager
import com.airlink.share.security.CryptoManager
import com.airlink.share.transfer.TransferEngine
import com.airlink.share.transfer.WifiDirectManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class AirLinkViewModel(application: Application) : AndroidViewModel(application) {

    private val cryptoManager = CryptoManager()
    private val historyRepo = TransferHistoryRepository(application)
    private val discoveryManager = BleDiscoveryManager(application, cryptoManager.publicKeyFingerprint)
    private val transferEngine = TransferEngine(
        context = application,
        cryptoManager = cryptoManager,
        localDeviceName = discoveryManager.localDeviceName,
        onSessionFinished = { session -> historyRepo.record(session) }
    )
    private val wifiDirectManager = WifiDirectManager(
        context = application,
        onPeerDiscovered = { device -> discoveryManager.upsertDevice(device) },
        onGroupFormed = { ownerIp, isGroupOwner ->
            if (!isGroupOwner) {
                discoveryManager.upsertDevice(
                    NearbyDevice(
                        id = "p2p_owner_$ownerIp",
                        name = "Wi-Fi Direct Group Owner",
                        brand = com.airlink.share.model.DeviceBrand.ANDROID,
                        ipAddress = ownerIp,
                        port = transferEngine.listeningPort,
                        status = com.airlink.share.model.ConnectionStatus.CONNECTED,
                        transport = com.airlink.share.model.TransportType.WIFI_DIRECT
                    )
                )
            }
        }
    )

    val nearbyDevices: StateFlow<List<NearbyDevice>> = discoveryManager.devices
    val bleActive: StateFlow<Boolean> = discoveryManager.bleActive
    val wifiNsdActive: StateFlow<Boolean> = discoveryManager.wifiNsdActive
    val wifiDirectEnabled: StateFlow<Boolean> = wifiDirectManager.isP2pEnabled
    val activeSessions: StateFlow<List<TransferSession>> = transferEngine.activeSessions
    val pendingConsent: StateFlow<IncomingConsentRequest?> = transferEngine.pendingConsent
    val transferHistory: StateFlow<List<TransferSession>> = historyRepo.history

    private val _selectedFiles = MutableStateFlow<List<ShareableFile>>(emptyList())
    val selectedFiles: StateFlow<List<ShareableFile>> = _selectedFiles.asStateFlow()

    private val _isDarkTheme = MutableStateFlow(true)
    val isDarkTheme: StateFlow<Boolean> = _isDarkTheme.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    val localDeviceName: String get() = discoveryManager.localDeviceName
    val localFingerprint: String get() = cryptoManager.publicKeyFingerprint

    fun startServices() {
        val port = transferEngine.startServer()
        discoveryManager.startDiscovery(port)
        wifiDirectManager.start()
    }

    fun refreshDiscovery() {
        val port = transferEngine.startServer()
        discoveryManager.stopDiscovery()
        discoveryManager.startDiscovery(port)
        wifiDirectManager.discoverPeers()
        _statusBanner.value = "Scanning nearby devices via BLE & Wi-Fi..."
    }

    fun toggleTheme() {
        _isDarkTheme.value = !_isDarkTheme.value
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    fun addPickedUris(uris: List<Uri>) {
        viewModelScope.launch(Dispatchers.IO) {
            val resolver = getApplication<Application>().contentResolver
            val newFiles = uris.mapNotNull { uri ->
                try {
                    resolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {}

                var name = "file_${System.currentTimeMillis()}"
                var size = 0L
                resolver.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (cursor.moveToFirst()) {
                        if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                        if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                    }
                }
                val mime = resolver.getType(uri) ?: guessMimeFromName(name)
                ShareableFile(
                    uri = uri,
                    name = name,
                    sizeBytes = size,
                    mimeType = mime,
                    category = categorize(name, mime)
                )
            }
            _selectedFiles.update { existing ->
                (existing + newFiles).distinctBy { it.uri }
            }
        }
    }

    fun addPickedFolder(treeUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val root = DocumentFile.fromTreeUri(getApplication(), treeUri) ?: return@launch
            val collected = mutableListOf<ShareableFile>()
            collectFolderRecursive(root, root.name ?: "SharedFolder", collected)
            _selectedFiles.update { existing ->
                (existing + collected).distinctBy { it.uri }
            }
            _statusBanner.value = "Added ${collected.size} files from folder"
        }
    }

    private fun collectFolderRecursive(
        dir: DocumentFile,
        prefix: String,
        out: MutableList<ShareableFile>
    ) {
        dir.listFiles().forEach { child ->
            val childName = child.name ?: return@forEach
            if (child.isDirectory) {
                collectFolderRecursive(child, "$prefix/$childName", out)
            } else if (child.isFile) {
                val mime = child.type ?: guessMimeFromName(childName)
                out.add(
                    ShareableFile(
                        uri = child.uri,
                        name = childName,
                        sizeBytes = child.length(),
                        mimeType = mime,
                        category = categorize(childName, mime),
                        relativePath = "$prefix/$childName"
                    )
                )
            }
        }
    }

    fun removeFile(fileId: String) {
        _selectedFiles.update { list -> list.filterNot { it.id == fileId } }
    }

    fun clearSelectedFiles() {
        _selectedFiles.value = emptyList()
    }

    fun sendToDevice(device: NearbyDevice) {
        val files = _selectedFiles.value
        if (files.isEmpty()) {
            _statusBanner.value = "Select files in Grab & Send first"
            return
        }
        if (device.ipAddress.isNullOrBlank() && !device.wifiDirectAddress.isNullOrBlank()) {
            _statusBanner.value = "Connecting via Wi-Fi Direct to ${device.name}..."
            wifiDirectManager.connectToPeer(device.wifiDirectAddress) { ok ->
                if (ok) {
                    transferEngine.sendFilesToDevices(listOf(device), files)
                } else {
                    _statusBanner.value = "Wi-Fi Direct connection failed. Try QR Pairing."
                }
            }
        } else {
            transferEngine.sendFilesToDevices(listOf(device), files)
            _statusBanner.value = "Sending ${files.size} item(s) to ${device.name}"
        }
    }

    fun sendToAllReadyDevices() {
        val ready = nearbyDevices.value.filter { it.canTransferDirectly }
        val files = _selectedFiles.value
        if (files.isEmpty() || ready.isEmpty()) {
            _statusBanner.value = "Need selected files and at least 1 ready device"
            return
        }
        transferEngine.sendFilesToDevices(ready, files)
        _statusBanner.value = "Broadcasting to ${ready.size} devices"
    }

    fun respondToIncomingConsent(sessionId: String, accepted: Boolean) {
        transferEngine.respondToConsent(sessionId, accepted)
    }

    fun togglePause(sessionId: String) = transferEngine.togglePause(sessionId)

    fun cancelTransfer(sessionId: String) = transferEngine.cancelTransfer(sessionId)

    fun clearHistory() = historyRepo.clear()

    fun buildLocalQrPayload(): String {
        val ip = discoveryManager.getLocalIpAddress() ?: "0.0.0.0"
        val port = transferEngine.startServer()
        return QrPairingManager.encodePayload(
            QrPairingPayload(
                deviceName = localDeviceName,
                brand = android.os.Build.MANUFACTURER,
                ipAddress = ip,
                port = port,
                wifiDirectAddress = null,
                publicKeyBase64 = cryptoManager.publicKeyBase64,
                fingerprint = cryptoManager.publicKeyFingerprint
            )
        )
    }

    fun handleScannedQr(raw: String): Boolean {
        val device = QrPairingManager.decodeToDevice(raw) ?: return false
        discoveryManager.upsertDevice(device)
        _statusBanner.value = "Paired with ${device.name} via QR"
        return true
    }

    private fun guessMimeFromName(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".apk") -> "application/vnd.android.package-archive"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".mp4") -> "video/mp4"
            lower.endsWith(".mp3") -> "audio/mpeg"
            lower.endsWith(".pdf") -> "application/pdf"
            else -> "application/octet-stream"
        }
    }

    private fun categorize(name: String, mime: String): FileCategory {
        val lowerName = name.lowercase()
        return when {
            lowerName.endsWith(".apk") || mime == "application/vnd.android.package-archive" -> FileCategory.APK
            mime.startsWith("image/") -> FileCategory.IMAGE
            mime.startsWith("video/") -> FileCategory.VIDEO
            mime.startsWith("audio/") -> FileCategory.AUDIO
            mime.startsWith("application/pdf") || mime.startsWith("text/") ||
                lowerName.endsWith(".docx") || lowerName.endsWith(".xlsx") -> FileCategory.DOCUMENT
            else -> FileCategory.OTHER
        }
    }

    override fun onCleared() {
        super.onCleared()
        discoveryManager.stopDiscovery()
        wifiDirectManager.stop()
        transferEngine.stopServer()
    }
}
