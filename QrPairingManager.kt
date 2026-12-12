package com.airlink.share.qr

import android.graphics.Bitmap
import android.graphics.Color
import com.airlink.share.model.ConnectionStatus
import com.airlink.share.model.DeviceBrand
import com.airlink.share.model.NearbyDevice
import com.airlink.share.model.QrPairingPayload
import com.airlink.share.model.TransportType
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.json.JSONObject

object QrPairingManager {

    fun encodePayload(payload: QrPairingPayload): String {
        return JSONObject().apply {
            put("app", "AIRLINK")
            put("v", 1)
            put("name", payload.deviceName)
            put("brand", payload.brand)
            put("ip", payload.ipAddress)
            put("port", payload.port)
            put("p2p", payload.wifiDirectAddress ?: "")
            put("pk", payload.publicKeyBase64)
            put("fp", payload.fingerprint)
        }.toString()
    }

    fun decodeToDevice(rawQr: String): NearbyDevice? {
        return try {
            val obj = JSONObject(rawQr)
            if (obj.optString("app") != "AIRLINK") return null
            val ip = obj.optString("ip")
            val port = obj.optInt("port", 0)
            val name = obj.optString("name", "AIRLINK Device")
            val brand = DeviceBrand.fromManufacturer(obj.optString("brand"))
            val p2p = obj.optString("p2p").ifBlank { null }
            val fp = obj.optString("fp", "")

            NearbyDevice(
                id = "qr_${ip}_$port",
                name = name,
                brand = brand,
                ipAddress = ip.ifBlank { null },
                port = port,
                wifiDirectAddress = p2p,
                rssi = -38,
                status = ConnectionStatus.CONNECTED,
                transport = TransportType.QR_PAIRED,
                publicKeyFingerprint = fp
            )
        } catch (_: Exception) {
            null
        }
    }

    fun generateQrBitmap(content: String, sizePx: Int = 640): Bitmap {
        val bitMatrix = MultiFormatWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bitmap.setPixel(x, y, if (bitMatrix[x, y]) Color.BLACK else Color.WHITE)
            }
        }
        return bitmap
    }
}
