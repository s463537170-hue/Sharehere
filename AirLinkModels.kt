package com.airlink.share.model

import android.net.Uri
import android.os.Build
import java.util.UUID

enum class DeviceBrand(val displayLabel: String) {
    SAMSUNG("Samsung"),
    XIAOMI("Xiaomi / Redmi"),
    GOOGLE("Google Pixel"),
    ONEPLUS("OnePlus"),
    OPPO("OPPO"),
    VIVO("vivo"),
    REALME("realme"),
    MOTOROLA("Motorola"),
    ANDROID("Android");

    companion object {
        fun fromManufacturer(raw: String?): DeviceBrand {
            val m = raw?.trim()?.lowercase().orEmpty()
            return when {
                "samsung" in m -> SAMSUNG
                "xiaomi" in m || "redmi" in m || "poco" in m -> XIAOMI
                "google" in m -> GOOGLE
                "oneplus" in m -> ONEPLUS
                "oppo" in m -> OPPO
                "vivo" in m -> VIVO
                "realme" in m -> REALME
                "motorola" in m -> MOTOROLA
                else -> ANDROID
            }
        }

        fun currentDeviceBrand(): DeviceBrand = fromManufacturer(Build.MANUFACTURER)
    }
}

enum class ConnectionStatus(val label: String) {
    DISCOVERED("Nearby"),
    CONNECTING("Connecting..."),
    CONNECTED("Ready"),
    PAIRING_REQUIRED("Pair Needed"),
    ERROR("Unavailable")
}

enum class TransportType(val label: String) {
    BLE_AND_WIFI("BLE + Local Wi-Fi"),
    WIFI_DIRECT("Wi-Fi Direct"),
    QR_PAIRED("QR Direct Link"),
    BLE_ONLY("BLE Beacon")
}

data class NearbyDevice(
    val id: String,
    val name: String,
    val brand: DeviceBrand,
    val ipAddress: String? = null,
    val port: Int = 0,
    val wifiDirectAddress: String? = null,
    val bleAddress: String? = null,
    val rssi: Int = -60,
    val status: ConnectionStatus = ConnectionStatus.DISCOVERED,
    val transport: TransportType = TransportType.BLE_ONLY,
    val publicKeyFingerprint: String = "",
    val lastSeenMs: Long = System.currentTimeMillis()
) {
    val canTransferDirectly: Boolean
        get() = (!ipAddress.isNullOrBlank() && port > 0) || !wifiDirectAddress.isNullOrBlank()

    val signalStrengthNormalized: Float
        get() = ((rssi.coerceIn(-95, -35) + 95) / 60f).coerceIn(0.15f, 1f)
}

enum class FileCategory(val label: String) {
    IMAGE("Image"),
    VIDEO("Video"),
    DOCUMENT("Document"),
    APK("APK"),
    AUDIO("Audio"),
    OTHER("File")
}

data class ShareableFile(
    val id: String = UUID.randomUUID().toString(),
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
    val category: FileCategory,
    val relativePath: String = name
)

enum class TransferDirection {
    OUTGOING,
    INCOMING
}

enum class TransferState(val label: String) {
    PENDING_CONSENT("Awaiting Approval"),
    QUEUED("Queued"),
    TRANSFERRING("Transferring"),
    PAUSED("Paused"),
    RECOVERING("Reconnecting..."),
    COMPLETED("Completed"),
    DECLINED("Declined"),
    FAILED("Failed"),
    CANCELLED("Cancelled")
}

data class TransferSession(
    val sessionId: String = UUID.randomUUID().toString(),
    val deviceName: String,
    val deviceBrand: DeviceBrand,
    val deviceId: String,
    val files: List<TransferFileSummary>,
    val totalBytes: Long,
    val transferredBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val state: TransferState = TransferState.QUEUED,
    val direction: TransferDirection,
    val encrypted: Boolean = true,
    val timestampMs: Long = System.currentTimeMillis(),
    val errorMessage: String? = null,
    val savedPaths: List<String> = emptyList()
) {
    val progress: Float
        get() = if (totalBytes <= 0L) 0f else (transferredBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

data class TransferFileSummary(
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
    val relativePath: String = name
)

data class IncomingConsentRequest(
    val sessionId: String,
    val senderName: String,
    val senderBrand: DeviceBrand,
    val senderFingerprint: String,
    val files: List<TransferFileSummary>,
    val totalBytes: Long
)

data class QrPairingPayload(
    val deviceName: String,
    val brand: String,
    val ipAddress: String,
    val port: Int,
    val wifiDirectAddress: String?,
    val publicKeyBase64: String,
    val fingerprint: String
)

fun formatByteSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format("%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format("%.2f GB", gb)
}
