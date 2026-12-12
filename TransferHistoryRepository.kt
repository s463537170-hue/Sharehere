package com.airlink.share.data

import android.content.Context
import com.airlink.share.model.DeviceBrand
import com.airlink.share.model.TransferDirection
import com.airlink.share.model.TransferFileSummary
import com.airlink.share.model.TransferSession
import com.airlink.share.model.TransferState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class TransferHistoryRepository(context: Context) {

    private val prefs = context.getSharedPreferences("airlink_history", Context.MODE_PRIVATE)
    private val _history = MutableStateFlow<List<TransferSession>>(loadAll())
    val history: StateFlow<List<TransferSession>> = _history.asStateFlow()

    fun record(session: TransferSession) {
        val updated = (listOf(session) + _history.value)
            .distinctBy { it.sessionId }
            .take(50)
        _history.value = updated
        saveAll(updated)
    }

    fun clear() {
        _history.value = emptyList()
        prefs.edit().remove("records").apply()
    }

    private fun saveAll(list: List<TransferSession>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("sessionId", s.sessionId)
                put("deviceName", s.deviceName)
                put("deviceBrand", s.deviceBrand.name)
                put("deviceId", s.deviceId)
                put("totalBytes", s.totalBytes)
                put("transferredBytes", s.transferredBytes)
                put("state", s.state.name)
                put("direction", s.direction.name)
                put("timestampMs", s.timestampMs)
                put("files", JSONArray().apply {
                    s.files.forEach { f ->
                        put(JSONObject().apply {
                            put("name", f.name)
                            put("size", f.sizeBytes)
                            put("mime", f.mimeType)
                        })
                    }
                })
            })
        }
        prefs.edit().putString("records", arr.toString()).apply()
    }

    private fun loadAll(): List<TransferSession> {
        val raw = prefs.getString("records", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val fArr = o.getJSONArray("files")
                val files = (0 until fArr.length()).map { j ->
                    val fo = fArr.getJSONObject(j)
                    TransferFileSummary(
                        name = fo.getString("name"),
                        sizeBytes = fo.getLong("size"),
                        mimeType = fo.optString("mime", "*/*")
                    )
                }
                TransferSession(
                    sessionId = o.getString("sessionId"),
                    deviceName = o.getString("deviceName"),
                    deviceBrand = DeviceBrand.valueOf(o.optString("deviceBrand", DeviceBrand.ANDROID.name)),
                    deviceId = o.optString("deviceId", ""),
                    files = files,
                    totalBytes = o.getLong("totalBytes"),
                    transferredBytes = o.optLong("transferredBytes"),
                    state = TransferState.valueOf(o.optString("state", TransferState.COMPLETED.name)),
                    direction = TransferDirection.valueOf(o.optString("direction", TransferDirection.OUTGOING.name)),
                    timestampMs = o.getLong("timestampMs")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
