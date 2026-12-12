package io.github.josuegalre.mando.features.filetransfer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import io.github.josuegalre.mando.crypto.TrustedDevicesStore
import io.github.josuegalre.mando.transport.TransportManagerHolder
import io.github.josuegalre.mando.ui.MainActivity
import io.github.josuegalre.mando.ui.SettingsIcon
import io.github.josuegalre.mando.ui.icon
import io.github.josuegalre.mando.ui.theme.ConnectTheme

/** Share → Mando → pick a connected device. */
class ShareToDeviceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = sharedUris(intent)
        if (uris.isEmpty()) {
            Toast.makeText(this, "Choose a file to share with Mando.", Toast.LENGTH_LONG).show()
            finish(); return
        }
        val store = TrustedDevicesStore.getInstance(applicationContext)
        val transport = TransportManagerHolder.instance
        setContent {
            ConnectTheme {
                val paired by store.devices.collectAsState()
                val connected = transport?.connectedDeviceIds?.collectAsState()?.value.orEmpty()
                val devices = paired.filter { it.deviceId in connected && !store.isProvisional(it.deviceId) }
                val unavailable = FileTransferHolder.sendUri == null || devices.isEmpty()
                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text(when {
                        unavailable -> "No connected devices"
                        uris.size == 1 -> "Send file to"
                        else -> "Send ${uris.size} files to"
                    }, style = MaterialTheme.typography.headlineSmallEmphasized) },
                    text = {
                        if (unavailable) {
                            Text("Open Mando to check sync and reconnect, then share again.")
                        } else LazyColumn(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                            itemsIndexed(devices, key = { _, device -> device.deviceId }) { index, device ->
                                SegmentedListItem(
                                    shapes = ListItemDefaults.segmentedShapes(index, devices.size),
                                    modifier = Modifier.semantics { onClick(label = "Send", action = null) },
                                    leadingContent = { SettingsIcon(device.deviceType.icon) },
                                    onClick = {
                                        val send = FileTransferHolder.sendUri
                                        if (send == null || transport?.connectedDeviceIds?.value?.contains(device.deviceId) != true ||
                                            !store.isTrusted(device.deviceId)) {
                                            Toast.makeText(this@ShareToDeviceActivity, "Device disconnected", Toast.LENGTH_SHORT).show()
                                        } else {
                                            uris.forEach { send(device.deviceId, it) }
                                            Toast.makeText(this@ShareToDeviceActivity, "Offered to ${device.deviceName}", Toast.LENGTH_SHORT).show()
                                        }
                                        finish()
                                    }
                                ) {
                                    Text(device.deviceName, style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        }
                    },
                    confirmButton = {
                        if (unavailable) TextButton(onClick = {
                            startActivity(Intent(this@ShareToDeviceActivity, MainActivity::class.java))
                            finish()
                        }) { Text("Open Mando") }
                    },
                    dismissButton = { TextButton(onClick = { finish() }) { Text("Cancel") } }
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun sharedUris(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> emptyList()
    }
}
