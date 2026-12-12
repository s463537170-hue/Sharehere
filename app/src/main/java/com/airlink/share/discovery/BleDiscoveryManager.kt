package com.airlink.share.discovery

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import com.airlink.share.model.ConnectionStatus
import com.airlink.share.model.DeviceBrand
import com.airlink.share.model.NearbyDevice
import com.airlink.share.model.TransportType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

class BleDiscoveryManager(
    private val context: Context,
    private val localFingerprint: String
) {
    companion object {
        private const val TAG = "AirLinkDiscovery"
        val AIRLINK_SERVICE_UUID: ParcelUuid =
            ParcelUuid(UUID.fromString("0000A121-0000-1000-8000-00805F9B34FB"))
        const val NSD_SERVICE_TYPE = "_airlink._tcp."
    }

    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager

    private val _devices = MutableStateFlow<List<NearbyDevice>>(emptyList())
    val devices: StateFlow<List<NearbyDevice>> = _devices.asStateFlow()

    private val _bleActive = MutableStateFlow(false)
    val bleActive: StateFlow<Boolean> = _bleActive.asStateFlow()

    private val _wifiNsdActive = MutableStateFlow(false)
    val wifiNsdActive: StateFlow<Boolean> = _wifiNsdActive.asStateFlow()

    private var scanner: BluetoothLeScanner? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var localServiceName: String = ""

    val localDeviceName: String
        get() = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            val recordName = result.scanRecord?.deviceName ?: device.name ?: "AIRLINK Device"
            val serviceData = result.scanRecord?.getServiceData(AIRLINK_SERVICE_UUID)
            val brandCode = serviceData?.getOrNull(0)?.toInt() ?: 0
            val brand = DeviceBrand.entries.getOrElse(brandCode) { DeviceBrand.ANDROID }

            upsertDevice(
                NearbyDevice(
                    id = "ble_$address",
                    name = recordName,
                    brand = brand,
                    bleAddress = address,
                    rssi = result.rssi,
                    status = ConnectionStatus.DISCOVERED,
                    transport = TransportType.BLE_ONLY
                )
            )
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "BLE scan failed with code: $errorCode")
            _bleActive.value = false
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            Log.i(TAG, "BLE advertising started")
        }

        override fun onStartFailure(errorCode: Int) {
            Log.w(TAG, "BLE advertise failed: $errorCode")
        }
    }

    @SuppressLint("MissingPermission")
    fun startDiscovery(serverPort: Int) {
        startBle(serverPort)
        startNsd(serverPort)
    }

    @SuppressLint("MissingPermission")
    private fun startBle(serverPort: Int) {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            _bleActive.value = false
            return
        }

        try {
            scanner = adapter.bluetoothLeScanner
            val filter = ScanFilter.Builder()
                .setServiceUuid(AIRLINK_SERVICE_UUID)
                .build()
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner?.startScan(listOf(filter), settings, scanCallback)
            _bleActive.value = true

            advertiser = adapter.bluetoothLeAdvertiser
            val advSettings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true)
                .build()

            val brandOrdinal = DeviceBrand.currentDeviceBrand().ordinal.toByte()
            val portHigh = ((serverPort shr 8) and 0xFF).toByte()
            val portLow = (serverPort and 0xFF).toByte()

            val advData = AdvertiseData.Builder()
                .setIncludeDeviceName(true)
                .addServiceUuid(AIRLINK_SERVICE_UUID)
                .addServiceData(AIRLINK_SERVICE_UUID, byteArrayOf(brandOrdinal, portHigh, portLow))
                .build()

            advertiser?.startAdvertising(advSettings, advData, advertiseCallback)
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing BLE permission", e)
            _bleActive.value = false
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start BLE", e)
            _bleActive.value = false
        }
    }

    private fun startNsd(serverPort: Int) {
        val manager = nsdManager ?: return
        stopNsd()

        localServiceName = "AIRLINK_${Build.MODEL.take(12)}_${localFingerprint.replace(":", "").take(4)}"
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = localServiceName
            serviceType = NSD_SERVICE_TYPE
            port = serverPort
            setAttribute("brand", Build.MANUFACTURER)
            setAttribute("model", Build.MODEL)
            setAttribute("fp", localFingerprint)
        }

        registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                localServiceName = info.serviceName
                _wifiNsdActive.value = true
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "NSD registration failed: $errorCode")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }

        discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                _wifiNsdActive.value = true
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceName == localServiceName) return
                if (!service.serviceType.contains("_airlink")) return

                manager.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        Log.w(TAG, "NSD resolve failed: $errorCode")
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val hostAddress = serviceInfo.host?.hostAddress ?: return
                        if (hostAddress == getLocalIpAddress()) return

                        val brandRaw = serviceInfo.attributes["brand"]?.toString(Charsets.UTF_8)
                        val modelRaw = serviceInfo.attributes["model"]?.toString(Charsets.UTF_8)
                            ?: serviceInfo.serviceName.removePrefix("AIRLINK_")
                        val fp = serviceInfo.attributes["fp"]?.toString(Charsets.UTF_8) ?: ""
                        val brand = DeviceBrand.fromManufacturer(brandRaw)

                        upsertDevice(
                            NearbyDevice(
                                id = "lan_$hostAddress:${serviceInfo.port}",
                                name = if (brandRaw != null) "$brandRaw $modelRaw" else modelRaw,
                                brand = brand,
                                ipAddress = hostAddress,
                                port = serviceInfo.port,
                                rssi = -42,
                                status = ConnectionStatus.CONNECTED,
                                transport = TransportType.BLE_AND_WIFI,
                                publicKeyFingerprint = fp
                            )
                        )
                    }
                })
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                _devices.update { list ->
                    list.filterNot { it.name.contains(service.serviceName.removePrefix("AIRLINK_")) }
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                _wifiNsdActive.value = false
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                _wifiNsdActive.value = false
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }

        try {
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)
            manager.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (e: Exception) {
            Log.e(TAG, "NSD error", e)
        }
    }

    fun upsertDevice(device: NearbyDevice) {
        _devices.update { current ->
            val filtered = current.filterNot { existing ->
                existing.id == device.id ||
                    (!device.ipAddress.isNullOrBlank() && existing.ipAddress == device.ipAddress) ||
                    (!device.wifiDirectAddress.isNullOrBlank() && existing.wifiDirectAddress == device.wifiDirectAddress)
            }
            filtered + device.copy(lastSeenMs = System.currentTimeMillis())
        }
    }

    @SuppressLint("MissingPermission")
    fun stopDiscovery() {
        try {
            scanner?.stopScan(scanCallback)
            advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: Exception) {
        }
        _bleActive.value = false
        stopNsd()
    }

    private fun stopNsd() {
        val manager = nsdManager ?: return
        try {
            registrationListener?.let { manager.unregisterService(it) }
            discoveryListener?.let { manager.stopServiceDiscovery(it) }
        } catch (_: Exception) {
        }
        registrationListener = null
        discoveryListener = null
        _wifiNsdActive.value = false
    }

    fun getLocalIpAddress(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        if (!ip.startsWith("169.254")) return ip
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }
}
