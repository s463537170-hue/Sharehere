package com.airlink.share.transfer

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pDeviceList
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.util.Log
import com.airlink.share.model.ConnectionStatus
import com.airlink.share.model.DeviceBrand
import com.airlink.share.model.NearbyDevice
import com.airlink.share.model.TransportType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class WifiDirectManager(
    private val context: Context,
    private val onPeerDiscovered: (NearbyDevice) -> Unit,
    private val onGroupFormed: (groupOwnerIp: String, isGroupOwner: Boolean) -> Unit
) {
    companion object {
        private const val TAG = "AirLinkWifiDirect"
    }

    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null

    private val _isP2pEnabled = MutableStateFlow(false)
    val isP2pEnabled: StateFlow<Boolean> = _isP2pEnabled.asStateFlow()

    private val _connectedGroupOwnerIp = MutableStateFlow<String?>(null)
    val connectedGroupOwnerIp: StateFlow<String?> = _connectedGroupOwnerIp.asStateFlow()

    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    _isP2pEnabled.value = state == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                }

                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    val ch = channel ?: return
                    manager?.requestPeers(ch) { peers: WifiP2pDeviceList ->
                        peers.deviceList.forEach { p2pDevice: WifiP2pDevice ->
                            onPeerDiscovered(
                                NearbyDevice(
                                    id = "p2p_${p2pDevice.deviceAddress}",
                                    name = p2pDevice.deviceName.ifBlank { "Wi-Fi Direct Device" },
                                    brand = DeviceBrand.fromManufacturer(p2pDevice.deviceName),
                                    wifiDirectAddress = p2pDevice.deviceAddress,
                                    rssi = -48,
                                    status = when (p2pDevice.status) {
                                        WifiP2pDevice.CONNECTED -> ConnectionStatus.CONNECTED
                                        WifiP2pDevice.INVITED -> ConnectionStatus.CONNECTING
                                        else -> ConnectionStatus.DISCOVERED
                                    },
                                    transport = TransportType.WIFI_DIRECT
                                )
                            )
                        }
                    }
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val ch = channel ?: return
                    @Suppress("DEPRECATION")
                    val networkInfo = intent.getParcelableExtra<NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
                    if (networkInfo?.isConnected == true) {
                        manager?.requestConnectionInfo(ch) { info: WifiP2pInfo ->
                            val ownerIp = info.groupOwnerAddress?.hostAddress
                            if (info.groupFormed && ownerIp != null) {
                                _connectedGroupOwnerIp.value = ownerIp
                                onGroupFormed(ownerIp, info.isGroupOwner)
                            }
                        }
                    } else {
                        _connectedGroupOwnerIp.value = null
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        val mgr = manager ?: return
        if (channel == null) {
            channel = mgr.initialize(context, Looper.getMainLooper(), null)
        }
        if (!registered) {
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
            registered = true
        }
        discoverPeers()
    }

    @SuppressLint("MissingPermission")
    fun discoverPeers() {
        val ch = channel ?: return
        try {
            manager?.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    Log.i(TAG, "Wi-Fi Direct peer discovery started")
                }

                override fun onFailure(reason: Int) {
                    Log.w(TAG, "Wi-Fi Direct discovery failed: $reason")
                }
            })
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing permission for Wi-Fi Direct", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun connectToPeer(deviceAddress: String, onResult: (Boolean) -> Unit) {
        val ch = channel ?: run {
            onResult(false)
            return
        }
        val config = WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
        }
        try {
            manager?.connect(ch, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = onResult(true)
                override fun onFailure(reason: Int) {
                    Log.w(TAG, "Wi-Fi Direct connect failed: $reason")
                    onResult(false)
                }
            })
        } catch (e: SecurityException) {
            onResult(false)
        }
    }

    fun stop() {
        if (registered) {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
            registered = false
        }
    }
}
