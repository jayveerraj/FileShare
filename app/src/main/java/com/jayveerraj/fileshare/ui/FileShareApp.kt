package com.jayveerraj.fileshare.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.jayveerraj.fileshare.FileShare
import com.jayveerraj.fileshare.Format
import com.jayveerraj.fileshare.HotspotStatus
import com.jayveerraj.fileshare.OutgoingFile
import com.jayveerraj.fileshare.PendingOffer
import com.jayveerraj.fileshare.R
import com.jayveerraj.fileshare.ServerStatus
import com.jayveerraj.fileshare.Transfer
import com.jayveerraj.fileshare.WebStatus
import com.jayveerraj.fileshare.WifiQr
import com.jayveerraj.fileshare.net.Device
import com.jayveerraj.fileshare.net.DeviceType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileShareApp(onScanQr: () -> Unit, onOpenReceived: () -> Unit, onStartHotspot: () -> Unit) {
    val devices by FileShare.devices.collectAsStateWithLifecycle()
    val status by FileShare.status.collectAsStateWithLifecycle()
    val transfer by FileShare.transfer.collectAsStateWithLifecycle()
    val offer by FileShare.offer.collectAsStateWithLifecycle()
    val outgoing by FileShare.outgoing.collectAsStateWithLifecycle()
    val alias by FileShare.alias.collectAsStateWithLifecycle()
    val web by FileShare.web.collectAsStateWithLifecycle()
    val hotspot by FileShare.hotspot.collectAsStateWithLifecycle()
    var showWebQr by remember { mutableStateOf(false) }
    var showHotspotQr by remember { mutableStateOf(false) }

    val snackbar = remember { SnackbarHostState() }
    var showQr by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    // A device tapped before any files were chosen gets them as soon as they are picked.
    var pendingTarget by remember { mutableStateOf<Device?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) pendingTarget = null else FileShare.addFiles(uris)
    }

    LaunchedEffect(Unit) { FileShare.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(outgoing, pendingTarget) {
        val target = pendingTarget
        if (target != null && outgoing.isNotEmpty()) {
            pendingTarget = null
            FileShare.send(target)
        }
    }

    val busy = transfer?.isActive == true

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = { showQr = true }) {
                        Icon(painterResource(R.drawable.ic_qr), contentDescription = stringResource(R.string.pair_with_qr))
                    }
                    IconButton(onClick = FileShare::refresh) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh))
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.rename_device)) },
                                onClick = { menuOpen = false; renaming = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.open_received)) },
                                onClick = { menuOpen = false; onOpenReceived() },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { ThisDevice(alias, status) }
            transfer?.let { current -> item { TransferCard(current, onOpenReceived) } }
            item { FilesSection(outgoing, onChoose = { picker.launch(arrayOf("*/*")) }) }
            item {
                OtherWays(
                    web = web,
                    hotspot = hotspot,
                    onStartBrowser = { FileShare.startBrowserLink(); showWebQr = true },
                    onShowBrowser = { showWebQr = true },
                    onStartHotspot = { onStartHotspot(); showHotspotQr = true },
                    onShowHotspot = { showHotspotQr = true },
                )
            }
            item {
                Text(
                    stringResource(R.string.nearby_devices),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (devices.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.searching),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(devices, key = { it.key }) { device ->
                DeviceRow(device, enabled = !busy) {
                    if (outgoing.isEmpty()) {
                        pendingTarget = device
                        picker.launch(arrayOf("*/*"))
                    } else {
                        FileShare.send(device)
                    }
                }
            }
        }
    }

    offer?.let { OfferDialog(it) }
    if (showQr) {
        QrDialog(status, onScan = { showQr = false; onScanQr() }, onDismiss = { showQr = false })
    }
    web?.let { current -> if (showWebQr) WebDialog(current, onDismiss = { showWebQr = false }) }
    hotspot?.let { current -> if (showHotspotQr) HotspotDialog(current, onDismiss = { showHotspotQr = false }) }
    if (renaming) {
        RenameDialog(alias, onDone = { name -> renaming = false; name?.let(FileShare::rename) })
    }
}

@Composable
private fun ThisDevice(alias: String, status: ServerStatus) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.this_device, alias), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            val text = when {
                !status.running -> stringResource(R.string.starting)
                status.ips.isEmpty() -> stringResource(R.string.no_wifi)
                else -> stringResource(R.string.visible_at, status.ips.first())
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (status.running && status.vpn) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.vpn_warning), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun FilesSection(files: List<OutgoingFile>, onChoose: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.files_to_send), style = MaterialTheme.typography.titleMedium)
                    val summary = if (files.isEmpty()) stringResource(R.string.no_files)
                    else pluralStringResource(R.plurals.files_summary, files.size, files.size, Format.size(files.sumOf { it.size }))
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(onClick = onChoose) { Text(stringResource(if (files.isEmpty()) R.string.choose_files else R.string.add_files)) }
            }
            if (files.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                files.take(MAX_LISTED).forEach { file ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            file.name,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(Format.size(file.size), style = MaterialTheme.typography.bodySmall)
                        IconButton(onClick = { FileShare.removeFile(file) }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.remove))
                        }
                    }
                }
                if (files.size > MAX_LISTED) {
                    Text(stringResource(R.string.more_files, files.size - MAX_LISTED), style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.tap_device),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = FileShare::clearFiles) { Text(stringResource(R.string.clear)) }
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(device: Device, enabled: Boolean, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(if (device.info.deviceType == DeviceType.MOBILE) R.drawable.ic_phone else R.drawable.ic_computer),
                contentDescription = null,
                modifier = Modifier.size(32.dp),
            )
            Spacer(Modifier.width(16.dp))
            Column {
                Text(device.info.alias, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val detail = listOfNotNull(device.info.deviceModel, device.ip).joinToString(" · ")
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun TransferCard(transfer: Transfer, onOpenReceived: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            val title = stringResource(if (transfer.sending) R.string.sending_to else R.string.receiving_from, transfer.peer)
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            when (transfer.phase) {
                Transfer.Phase.WAITING -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.waiting_for, transfer.peer))
                }
                Transfer.Phase.TRANSFERRING -> {
                    val fraction = if (transfer.bytesTotal > 0) transfer.bytesDone.toFloat() / transfer.bytesTotal else 0f
                    LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    if (transfer.fileName.isNotEmpty()) {
                        Text(transfer.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(progressText(transfer), style = MaterialTheme.typography.bodySmall)
                }
                Transfer.Phase.DONE -> Text(
                    if (transfer.sending) pluralStringResource(R.plurals.sent_files, transfer.fileCount, transfer.fileCount)
                    else pluralStringResource(R.plurals.saved_files, transfer.fileCount, transfer.fileCount),
                )
                Transfer.Phase.DECLINED -> Text(stringResource(R.string.declined_by, transfer.peer))
                Transfer.Phase.CANCELLED -> Text(transfer.error ?: stringResource(R.string.cancelled))
                Transfer.Phase.FAILED -> Text(transfer.error ?: stringResource(R.string.error_connection))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (transfer.isActive) {
                    TextButton(onClick = FileShare::cancelTransfer) { Text(stringResource(R.string.cancel)) }
                } else {
                    if (!transfer.sending && transfer.phase == Transfer.Phase.DONE) {
                        TextButton(onClick = onOpenReceived) { Text(stringResource(R.string.open)) }
                    }
                    TextButton(onClick = FileShare::dismissTransfer) { Text(stringResource(R.string.close)) }
                }
            }
        }
    }
}

@Composable
private fun progressText(transfer: Transfer): String {
    val parts = mutableListOf(stringResource(R.string.bytes_of, Format.size(transfer.bytesDone), Format.size(transfer.bytesTotal)))
    if (transfer.bytesPerSecond > 0) {
        parts += Format.speed(transfer.bytesPerSecond)
        val left = (transfer.bytesTotal - transfer.bytesDone) / transfer.bytesPerSecond
        parts += stringResource(R.string.time_left, Format.duration(left))
    }
    if (transfer.fileCount > 1) {
        parts += stringResource(R.string.file_n_of, (transfer.filesDone + 1).coerceAtMost(transfer.fileCount), transfer.fileCount)
    }
    return parts.joinToString(" · ")
}

@Composable
private fun OfferDialog(pending: PendingOffer) {
    val offer = pending.offer
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.incoming_title, offer.sender.info.alias)) },
        text = {
            Column {
                Text(pluralStringResource(R.plurals.incoming_text, offer.files.size, offer.files.size, Format.size(offer.totalSize)))
                Spacer(Modifier.height(8.dp))
                offer.files.take(MAX_LISTED).forEach {
                    Text("${it.fileName} · ${Format.size(it.size)}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
                if (offer.files.size > MAX_LISTED) {
                    Text(stringResource(R.string.more_files, offer.files.size - MAX_LISTED), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { Button(onClick = { FileShare.respond(pending, true) }) { Text(stringResource(R.string.accept)) } },
        dismissButton = { OutlinedButton(onClick = { FileShare.respond(pending, false) }) { Text(stringResource(R.string.decline)) } },
    )
}

@Composable
private fun QrDialog(status: ServerStatus, onScan: () -> Unit, onDismiss: () -> Unit) {
    val code = remember(status) { FileShare.pairingCode() }
    val bitmap = remember(code) { code?.let { qrBitmap(it.encode()) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pair_with_qr)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (bitmap != null && code != null) {
                    Text(stringResource(R.string.qr_explain))
                    Spacer(Modifier.height(12.dp))
                    Image(bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.size(220.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.qr_localsend, code.ips.first()), style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(stringResource(R.string.no_wifi))
                }
            }
        },
        confirmButton = { Button(onClick = onScan) { Text(stringResource(R.string.scan_qr)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun RenameDialog(current: String, onDone: (String?) -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(stringResource(R.string.rename_device)) },
        text = {
            Column {
                Text(stringResource(R.string.rename_explain))
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = name, onValueChange = { name = it.take(60) }, singleLine = true)
            }
        },
        confirmButton = { Button(onClick = { onDone(name) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun OtherWays(
    web: WebStatus?,
    hotspot: HotspotStatus?,
    onStartBrowser: () -> Unit,
    onShowBrowser: () -> Unit,
    onStartHotspot: () -> Unit,
    onShowHotspot: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.other_ways), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            if (web == null) {
                Text(stringResource(R.string.browser_explain), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = onStartBrowser, modifier = Modifier.padding(top = 4.dp)) { Text(stringResource(R.string.browser_link)) }
            } else {
                Text(stringResource(R.string.browser_on), style = MaterialTheme.typography.bodyLarge)
                Text(web.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (web.servedBytes > 0) {
                    Text(stringResource(R.string.browser_served, Format.size(web.servedBytes)), style = MaterialTheme.typography.bodySmall)
                }
                Row {
                    TextButton(onClick = onShowBrowser) { Text(stringResource(R.string.show_qr)) }
                    TextButton(onClick = FileShare::stopBrowserLink) { Text(stringResource(R.string.stop)) }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (hotspot == null) {
                Text(stringResource(R.string.hotspot_explain), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = onStartHotspot, modifier = Modifier.padding(top = 4.dp)) { Text(stringResource(R.string.start_hotspot)) }
            } else {
                Text(stringResource(R.string.hotspot_on, hotspot.ssid), style = MaterialTheme.typography.bodyLarge)
                Row {
                    TextButton(onClick = onShowHotspot) { Text(stringResource(R.string.show_qr)) }
                    TextButton(onClick = FileShare::stopHotspot) { Text(stringResource(R.string.stop)) }
                }
            }
        }
    }
}

@Composable
private fun WebDialog(web: WebStatus, onDismiss: () -> Unit) {
    val bitmap = remember(web.url) { qrBitmap(web.url) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_link)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.browser_qr_explain))
                Spacer(Modifier.height(12.dp))
                Image(bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.size(220.dp))
                Spacer(Modifier.height(12.dp))
                Text(web.url, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun HotspotDialog(hotspot: HotspotStatus, onDismiss: () -> Unit) {
    val bitmap = remember(hotspot) { qrBitmap(WifiQr.encode(hotspot.ssid, hotspot.password)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.hotspot_title)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.hotspot_qr_explain))
                Spacer(Modifier.height(12.dp))
                Image(bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.size(220.dp))
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.hotspot_name, hotspot.ssid), style = MaterialTheme.typography.bodyMedium)
                hotspot.password?.let { Text(stringResource(R.string.hotspot_password, it), style = MaterialTheme.typography.bodyMedium) }
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.hotspot_then), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

private fun qrBitmap(text: String): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
    val scale = 8
    val bitmap = Bitmap.createBitmap(matrix.width * scale, matrix.height * scale, Bitmap.Config.RGB_565)
    val pixels = IntArray(bitmap.width * bitmap.height)
    for (y in 0 until bitmap.height) {
        for (x in 0 until bitmap.width) {
            pixels[y * bitmap.width + x] = if (matrix[x / scale, y / scale]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
    }
    bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return bitmap
}

private const val MAX_LISTED = 5
