package com.airlink.share

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.airlink.share.model.TransferState
import com.airlink.share.model.formatByteSize
import com.airlink.share.ui.components.GrabAndSendStage
import com.airlink.share.ui.components.RadarView
import com.airlink.share.ui.screens.HistoryScreen
import com.airlink.share.ui.screens.QrPairScreen
import com.airlink.share.ui.theme.AirLinkTheme
import com.airlink.share.ui.theme.EmeraldGlow
import com.airlink.share.viewmodel.AirLinkViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: AirLinkViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingShareIntent(intent)

        setContent {
            val isDark by viewModel.isDarkTheme.collectAsState()
            AirLinkTheme(darkTheme = isDark) {
                AirLinkRootScreen(viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (uri != null) viewModel.addPickedUris(listOf(uri))
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                val uris = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                if (!uris.isNullOrEmpty()) viewModel.addPickedUris(uris)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AirLinkRootScreen(viewModel: AirLinkViewModel) {
    val nearbyDevices by viewModel.nearbyDevices.collectAsState()
    val selectedFiles by viewModel.selectedFiles.collectAsState()
    val activeSessions by viewModel.activeSessions.collectAsState()
    val pendingConsent by viewModel.pendingConsent.collectAsState()
    val history by viewModel.transferHistory.collectAsState()
    val bleActive by viewModel.bleActive.collectAsState()
    val wifiActive by viewModel.wifiNsdActive.collectAsState()
    val isDark by viewModel.isDarkTheme.collectAsState()
    val statusBanner by viewModel.statusBanner.collectAsState()

    var currentTab by remember { mutableIntStateOf(0) }
    val deviceBounds = remember { mutableStateMapOf<String, Rect>() }
    var hoveredDeviceId by remember { mutableStateOf<String?>(null) }

    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }.toTypedArray()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.startServices()
    }

    LaunchedEffect(Unit) {
        permissionLauncher.launch(requiredPermissions)
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.addPickedUris(uris)
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) viewModel.addPickedFolder(uri)
    }

    pendingConsent?.let { req ->
        AlertDialog(
            onDismissRequest = { viewModel.respondToIncomingConsent(req.sessionId, false) },
            icon = { Icon(Icons.Rounded.Lock, contentDescription = null, tint = EmeraldGlow) },
            title = { Text("Incoming Encrypted Transfer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${req.senderName} (${req.senderBrand.displayLabel}) wants to send you " +
                            "${req.files.size} file(s) (${formatByteSize(req.totalBytes)})."
                    )
                    Text(
                        "Verify Key: ${req.senderFingerprint}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.respondToIncomingConsent(req.sessionId, true) }) {
                    Text("Accept")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { viewModel.respondToIncomingConsent(req.sessionId, false) }) {
                    Text("Decline")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("AIRLINK", fontWeight = FontWeight.ExtraBold)
                        Text(
                            "${viewModel.localDeviceName} · Key ${viewModel.localFingerprint}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshDiscovery() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Rescan")
                    }
                    IconButton(onClick = { viewModel.toggleTheme() }) {
                        Icon(
                            imageVector = if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                            contentDescription = "Toggle Theme"
                        )
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = currentTab == 0,
                    onClick = { currentTab = 0 },
                    icon = { Icon(Icons.Rounded.Radar, contentDescription = null) },
                    label = { Text("Radar") }
                )
                NavigationBarItem(
                    selected = currentTab == 1,
                    onClick = { currentTab = 1 },
                    icon = { Icon(Icons.Rounded.QrCode2, contentDescription = null) },
                    label = { Text("QR Pair") }
                )
                NavigationBarItem(
                    selected = currentTab == 2,
                    onClick = { currentTab = 2 },
                    icon = { Icon(Icons.Rounded.History, contentDescription = null) },
                    label = { Text("History") }
                )
            }
        },
        snackbarHost = {
            statusBanner?.let { msg ->
                Snackbar(
                    modifier = Modifier.padding(12.dp),
                    action = {
                        OutlinedButton(onClick = { viewModel.clearBanner() }) { Text("OK") }
                    }
                ) { Text(msg) }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (currentTab) {
                0 -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusChip(
                            icon = Icons.Rounded.Bluetooth,
                            label = if (bleActive) "BLE Active" else "BLE Off",
                            active = bleActive
                        )
                        StatusChip(
                            icon = Icons.Rounded.Wifi,
                            label = if (wifiActive) "Local Wi-Fi Ready" else "Wi-Fi Scanning",
                            active = wifiActive
                        )
                    }

                    val running = activeSessions.filter {
                        it.state == TransferState.TRANSFERRING ||
                            it.state == TransferState.PAUSED ||
                            it.state == TransferState.RECOVERING ||
                            it.state == TransferState.PENDING_CONSENT
                    }
                    AnimatedVisibility(visible = running.isNotEmpty()) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            running.forEach { session ->
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "${session.deviceName} · ${session.state.label}",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Row {
                                                IconButton(
                                                    onClick = { viewModel.togglePause(session.sessionId) },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = if (session.state == TransferState.PAUSED) {
                                                            Icons.Rounded.PlayArrow
                                                        } else {
                                                            Icons.Rounded.Pause
                                                        },
                                                        contentDescription = "Pause or Resume"
                                                    )
                                                }
                                                IconButton(
                                                    onClick = { viewModel.cancelTransfer(session.sessionId) },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(Icons.Rounded.Cancel, contentDescription = "Cancel")
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        LinearProgressIndicator(
                                            progress = { session.progress },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            "${formatByteSize(session.transferredBytes)} / ${formatByteSize(session.totalBytes)} · ${formatByteSize(session.speedBytesPerSec)}/s",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            }
                        }
                    }

                    RadarView(
                        devices = nearbyDevices,
                        hoveredDeviceId = hoveredDeviceId,
                        onDeviceBoundsUpdated = { id, rect -> deviceBounds[id] = rect },
                        onDeviceClick = { device -> viewModel.sendToDevice(device) },
                        modifier = Modifier.weight(1f)
                    )

                    GrabAndSendStage(
                        selectedFiles = selectedFiles,
                        readyDeviceCount = nearbyDevices.count { it.canTransferDirectly },
                        onPickFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                        onPickFolder = { folderPickerLauncher.launch(null) },
                        onRemoveFile = { viewModel.removeFile(it) },
                        onClearFiles = { viewModel.clearSelectedFiles() },
                        onDragMoved = { pointerRoot ->
                            hoveredDeviceId = deviceBounds.entries
                                .firstOrNull { (_, rect) -> rect.inflate(24f).contains(pointerRoot) }
                                ?.key
                        },
                        onDragReleased = {
                            val targetId = hoveredDeviceId
                            hoveredDeviceId = null
                            if (targetId != null) {
                                nearbyDevices.firstOrNull { it.id == targetId }?.let {
                                    viewModel.sendToDevice(it)
                                }
                            }
                        },
                        onBroadcastAll = { viewModel.sendToAllReadyDevices() }
                    )
                }

                1 -> QrPairScreen(
                    localDeviceName = viewModel.localDeviceName,
                    localFingerprint = viewModel.localFingerprint,
                    qrPayloadJson = viewModel.buildLocalQrPayload(),
                    onQrScanned = { viewModel.handleScannedQr(it) },
                    onDone = { currentTab = 0 }
                )

                2 -> HistoryScreen(
                    history = history,
                    onClearHistory = { viewModel.clearHistory() }
                )
            }
        }
    }
}

@Composable
private fun StatusChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (active) EmeraldGlow.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) EmeraldGlow else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) EmeraldGlow else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
