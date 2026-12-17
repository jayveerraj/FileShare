package com.jayveerraj.fileshare.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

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

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) pendingTarget = null else FileShare.addFiles(uris)
    }
    val chooseFiles = { picker.launch(arrayOf("*/*")) }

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
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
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
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
    ) { padding ->
        val direction = LocalLayoutDirection.current
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(direction) + 16.dp,
                end = padding.calculateEndPadding(direction) + 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "device") { DeviceHeader(alias, status, onRename = { renaming = true }) }
            item(key = "actions") {
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ActionTile(
                            icon = painterResource(R.drawable.ic_upload),
                            title = stringResource(R.string.send),
                            subtitle = if (outgoing.isEmpty()) stringResource(R.string.send_hint) else filesSummary(outgoing),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                chooseFiles()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        ActionTile(
                            icon = painterResource(R.drawable.ic_download),
                            title = stringResource(R.string.receive),
                            subtitle = stringResource(R.string.receive_hint),
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                FileShare.refresh()
                                scope.launch { listState.animateScrollToItem(if (transfer == null) 2 else 3) }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    AnimatedVisibility(
                        visible = outgoing.isNotEmpty(),
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        FilesCard(outgoing, onAdd = chooseFiles, modifier = Modifier.padding(top = 12.dp))
                    }
                }
            }
            transfer?.let { current ->
                item(key = "transfer") { TransferCard(current, onOpenReceived, Modifier.animateItem()) }
            }
            item(key = "nearby") {
                Text(
                    stringResource(R.string.nearby_devices),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                )
            }
            if (devices.isEmpty()) {
                item(key = "nearby-empty") { NearbyEmpty(status, Modifier.animateItem()) }
            }
            items(devices, key = { it.key }) { device ->
                DeviceCard(device, enabled = !busy, modifier = Modifier.animateItem()) {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (outgoing.isEmpty()) {
                        pendingTarget = device
                        chooseFiles()
                    } else {
                        FileShare.send(device)
                    }
                }
            }
            item(key = "more") {
                MoreWays(
                    web = web,
                    hotspot = hotspot,
                    onStartBrowser = { FileShare.startBrowserLink(); showWebQr = true },
                    onShowBrowser = { showWebQr = true },
                    onStartHotspot = { onStartHotspot(); showHotspotQr = true },
                    onShowHotspot = { showHotspotQr = true },
                    modifier = Modifier.padding(top = 8.dp),
                )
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
private fun Modifier.pressScale(interactionSource: InteractionSource): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, label = "press-scale")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
private fun IconBadge(icon: Painter, containerColor: Color, contentColor: Color, size: Dp = 40.dp) {
    Box(Modifier.size(size).background(containerColor, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(size / 2))
    }
}

@DrawableRes
private fun deviceIcon(type: DeviceType) = if (type == DeviceType.MOBILE) R.drawable.ic_phone else R.drawable.ic_computer

@Composable
private fun filesSummary(files: List<OutgoingFile>) =
    pluralStringResource(R.plurals.files_summary, files.size, files.size, Format.size(files.sumOf { it.size }))

@Composable
private fun DeviceHeader(alias: String, status: ServerStatus, onRename: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.animateContentSize().padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(painterResource(R.drawable.ic_phone), MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.this_device),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(alias, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onRename) {
                    Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.rename_device))
                }
            }
            Spacer(Modifier.height(12.dp))
            StatusChip(status)
            val notes = Modifier.padding(top = 8.dp, end = 12.dp)
            if (status.running && status.ips.isEmpty()) {
                Text(
                    stringResource(R.string.no_wifi),
                    modifier = notes,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (status.running && status.vpn) {
                Text(
                    stringResource(R.string.vpn_warning),
                    modifier = notes,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun StatusChip(status: ServerStatus) {
    val (label, color) = when {
        !status.running -> stringResource(R.string.starting) to MaterialTheme.colorScheme.outline
        status.ips.isEmpty() -> stringResource(R.string.status_offline) to MaterialTheme.colorScheme.error
        status.vpn -> stringResource(R.string.status_vpn, status.ips.first()) to Warning
        else -> stringResource(R.string.visible_at, status.ips.first()) to Online
    }
    val dot by animateColorAsState(color, animationSpec = tween(400), label = "status-dot")
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(8.dp)) { drawCircle(dot) }
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ActionTile(
    icon: Painter,
    title: String,
    subtitle: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    Card(
        onClick = onClick,
        modifier = modifier.pressScale(interaction),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor),
        interactionSource = interaction,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            IconBadge(icon, contentColor.copy(alpha = 0.12f), contentColor, size = 48.dp)
            Spacer(Modifier.height(20.dp))
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor.copy(alpha = 0.8f),
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FilesCard(files: List<OutgoingFile>, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.animateContentSize().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.files_to_send), style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (files.isEmpty()) stringResource(R.string.no_files) else filesSummary(files),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FilledTonalButton(onClick = onAdd) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.add_files))
                }
            }
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                files.take(MAX_LISTED).forEach { file -> FileRow(file) }
            }
            if (files.size > MAX_LISTED) {
                Text(
                    stringResource(R.string.more_files, files.size - MAX_LISTED),
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.tap_device),
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = FileShare::clearFiles) { Text(stringResource(R.string.clear)) }
            }
        }
    }
}

@Composable
private fun FileRow(file: OutgoingFile) {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(R.drawable.ic_file),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                Text(
                    Format.size(file.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { FileShare.removeFile(file) }) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.remove))
            }
        }
    }
}

@Composable
private fun NearbyEmpty(status: ServerStatus, modifier: Modifier = Modifier) {
    val searching = status.running && status.ips.isNotEmpty()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(horizontal = 24.dp, vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (searching) {
                Radar()
            } else {
                IconBadge(
                    painterResource(if (status.running) R.drawable.ic_wifi_off else R.drawable.ic_wifi),
                    MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.onSecondaryContainer,
                    size = 64.dp,
                )
            }
            Spacer(Modifier.height(12.dp))
            val text = when {
                searching -> R.string.searching
                status.running -> R.string.nearby_offline
                else -> R.string.starting
            }
            Text(
                stringResource(text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun Radar() {
    val transition = rememberInfiniteTransition(label = "radar")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing)),
        label = "radar-phase",
    )
    val color = MaterialTheme.colorScheme.primary
    Box(Modifier.size(112.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val maxRadius = size.minDimension / 2
            val minRadius = 24.dp.toPx()
            repeat(RADAR_RINGS) { ring ->
                val t = (phase.value + ring.toFloat() / RADAR_RINGS) % 1f
                drawCircle(color, radius = minRadius + (maxRadius - minRadius) * t, alpha = (1f - t) * 0.3f)
            }
        }
        IconBadge(painterResource(R.drawable.ic_phone), color, MaterialTheme.colorScheme.onPrimary, size = 48.dp)
    }
}

@Composable
private fun DeviceCard(device: Device, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().pressScale(interaction),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        interactionSource = interaction,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).background(MaterialTheme.colorScheme.secondary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    device.info.alias.trim().firstOrNull()?.uppercase() ?: "?",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSecondary,
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(device.info.alias, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val muted = LocalContentColor.current.copy(alpha = 0.75f)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(deviceIcon(device.info.deviceType)), contentDescription = null, tint = muted, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    val detail = listOfNotNull(device.info.deviceModel, device.ip).joinToString(" · ")
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun TransferCard(transfer: Transfer, onOpenReceived: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.animateContentSize().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TransferIndicator(transfer)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    val title = stringResource(if (transfer.sending) R.string.sending_to else R.string.receiving_from, transfer.peer)
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    val body = MaterialTheme.typography.bodyMedium
                    when (transfer.phase) {
                        Transfer.Phase.WAITING -> Text(stringResource(R.string.waiting_for, transfer.peer), style = body)
                        Transfer.Phase.TRANSFERRING -> {
                            if (transfer.fileName.isNotEmpty()) {
                                Text(transfer.fileName, style = body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(
                                progressText(transfer),
                                style = MaterialTheme.typography.bodySmall,
                                color = LocalContentColor.current.copy(alpha = 0.8f),
                            )
                        }
                        Transfer.Phase.DONE -> Text(
                            if (transfer.sending) pluralStringResource(R.plurals.sent_files, transfer.fileCount, transfer.fileCount)
                            else pluralStringResource(R.plurals.saved_files, transfer.fileCount, transfer.fileCount),
                            style = body,
                        )
                        Transfer.Phase.DECLINED -> Text(stringResource(R.string.declined_by, transfer.peer), style = body)
                        Transfer.Phase.CANCELLED -> Text(transfer.error ?: stringResource(R.string.cancelled), style = body)
                        Transfer.Phase.FAILED -> Text(transfer.error ?: stringResource(R.string.error_connection), style = body)
                    }
                }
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

private enum class TransferVisual { WAITING, PROGRESS, DONE, PROBLEM }

@Composable
private fun TransferIndicator(transfer: Transfer) {
    val visual = when (transfer.phase) {
        Transfer.Phase.WAITING -> TransferVisual.WAITING
        Transfer.Phase.TRANSFERRING -> TransferVisual.PROGRESS
        Transfer.Phase.DONE -> TransferVisual.DONE
        else -> TransferVisual.PROBLEM
    }
    val fraction = if (transfer.bytesTotal > 0) (transfer.bytesDone.toFloat() / transfer.bytesTotal).coerceIn(0f, 1f) else 0f
    val progress by animateFloatAsState(fraction, label = "transfer-progress")
    val primary = MaterialTheme.colorScheme.primary
    AnimatedContent(
        targetState = visual,
        transitionSpec = {
            (fadeIn(tween(220)) + scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy), initialScale = 0.5f)) togetherWith
                fadeOut(tween(120))
        },
        contentAlignment = Alignment.Center,
        label = "transfer-indicator",
    ) { state ->
        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
            when (state) {
                TransferVisual.WAITING -> CircularProgressIndicator(
                    modifier = Modifier.fillMaxSize(),
                    strokeWidth = 5.dp,
                    trackColor = primary.copy(alpha = 0.15f),
                    strokeCap = StrokeCap.Round,
                )
                TransferVisual.PROGRESS -> {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxSize(),
                        strokeWidth = 5.dp,
                        trackColor = primary.copy(alpha = 0.15f),
                        strokeCap = StrokeCap.Round,
                    )
                    Text(stringResource(R.string.percent, (progress * 100).roundToInt()), style = MaterialTheme.typography.labelLarge)
                }
                TransferVisual.DONE -> IconBadge(
                    rememberVectorPainter(Icons.Default.Check),
                    primary,
                    MaterialTheme.colorScheme.onPrimary,
                    size = 64.dp,
                )
                TransferVisual.PROBLEM -> IconBadge(
                    rememberVectorPainter(Icons.Default.Close),
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer,
                    size = 64.dp,
                )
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
private fun MoreWays(
    web: WebStatus?,
    hotspot: HotspotStatus?,
    onStartBrowser: () -> Unit,
    onShowBrowser: () -> Unit,
    onStartHotspot: () -> Unit,
    onShowHotspot: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(web != null || hotspot != null) }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "chevron")
    val interaction = remember { MutableInteractionSource() }
    Card(modifier = modifier.fillMaxWidth().pressScale(interaction)) {
        Column(Modifier.animateContentSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Button) {
                        expanded = !expanded
                    }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBadge(
                    rememberVectorPainter(Icons.Default.Share),
                    MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.more_ways), style = MaterialTheme.typography.titleMedium)
                    val active = listOfNotNull(
                        web?.let { stringResource(R.string.browser_on) },
                        hotspot?.let { stringResource(R.string.hotspot_on, it.ssid) },
                    )
                    Text(
                        if (active.isEmpty()) stringResource(R.string.other_ways) else active.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.graphicsLayer { rotationZ = rotation },
                )
            }
            if (expanded) {
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ShareOption(
                        icon = painterResource(R.drawable.ic_link),
                        title = stringResource(if (web == null) R.string.browser_link else R.string.browser_on),
                        active = web != null,
                    ) {
                        if (web == null) {
                            OptionText(stringResource(R.string.browser_explain))
                            FilledTonalButton(onClick = onStartBrowser, modifier = Modifier.padding(top = 8.dp)) {
                                Text(stringResource(R.string.start_browser_link))
                            }
                        } else {
                            OptionText(web.url)
                            if (web.servedBytes > 0) OptionText(stringResource(R.string.browser_served, Format.size(web.servedBytes)))
                            Row {
                                TextButton(onClick = onShowBrowser) { Text(stringResource(R.string.show_qr)) }
                                TextButton(onClick = FileShare::stopBrowserLink) { Text(stringResource(R.string.stop)) }
                            }
                        }
                    }
                    ShareOption(
                        icon = painterResource(R.drawable.ic_hotspot),
                        title = if (hotspot == null) stringResource(R.string.hotspot) else stringResource(R.string.hotspot_on, hotspot.ssid),
                        active = hotspot != null,
                    ) {
                        if (hotspot == null) {
                            OptionText(stringResource(R.string.hotspot_explain))
                            FilledTonalButton(onClick = onStartHotspot, modifier = Modifier.padding(top = 8.dp)) {
                                Text(stringResource(R.string.start_hotspot))
                            }
                        } else {
                            Row {
                                TextButton(onClick = onShowHotspot) { Text(stringResource(R.string.show_qr)) }
                                TextButton(onClick = FileShare::stopHotspot) { Text(stringResource(R.string.stop)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShareOption(icon: Painter, title: String, active: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().padding(16.dp)) {
            val badge by animateColorAsState(
                if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                label = "option-badge",
            )
            IconBadge(
                icon,
                badge,
                if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                content()
            }
        }
    }
}

@Composable
private fun OptionText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun QrImage(bitmap: Bitmap) {
    Image(
        bitmap.asImageBitmap(),
        contentDescription = null,
        modifier = Modifier.size(220.dp).clip(MaterialTheme.shapes.medium),
    )
}

@Composable
private fun OfferDialog(pending: PendingOffer) {
    val offer = pending.offer
    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(painterResource(deviceIcon(offer.sender.info.deviceType)), contentDescription = null) },
        title = { Text(stringResource(R.string.incoming_title, offer.sender.info.alias), textAlign = TextAlign.Center) },
        text = {
            Column {
                Text(pluralStringResource(R.plurals.incoming_text, offer.files.size, offer.files.size, Format.size(offer.totalSize)))
                Spacer(Modifier.height(12.dp))
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        offer.files.take(MAX_LISTED).forEach {
                            Text(
                                "${it.fileName} · ${Format.size(it.size)}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (offer.files.size > MAX_LISTED) {
                            Text(stringResource(R.string.more_files, offer.files.size - MAX_LISTED), style = MaterialTheme.typography.bodySmall)
                        }
                    }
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
        icon = { Icon(painterResource(R.drawable.ic_qr), contentDescription = null) },
        title = { Text(stringResource(R.string.pair_with_qr)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (bitmap != null && code != null) {
                    Text(stringResource(R.string.qr_explain))
                    Spacer(Modifier.height(12.dp))
                    QrImage(bitmap)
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
        icon = { Icon(Icons.Default.Edit, contentDescription = null) },
        title = { Text(stringResource(R.string.rename_device)) },
        text = {
            Column {
                Text(stringResource(R.string.rename_explain))
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(60) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                )
            }
        },
        confirmButton = { Button(onClick = { onDone(name) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun WebDialog(web: WebStatus, onDismiss: () -> Unit) {
    val bitmap = remember(web.url) { qrBitmap(web.url) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_link), contentDescription = null) },
        title = { Text(stringResource(R.string.browser_link)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.browser_qr_explain))
                Spacer(Modifier.height(12.dp))
                QrImage(bitmap)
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
        icon = { Icon(painterResource(R.drawable.ic_hotspot), contentDescription = null) },
        title = { Text(stringResource(R.string.hotspot_title)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.hotspot_qr_explain))
                Spacer(Modifier.height(12.dp))
                QrImage(bitmap)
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

private val Online = Color(0xFF34A853)
private val Warning = Color(0xFFF9AB00)
private const val RADAR_RINGS = 3
private const val MAX_LISTED = 5
