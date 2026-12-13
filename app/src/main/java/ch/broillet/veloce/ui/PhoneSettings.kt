package ch.broillet.veloce.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.HomeModel
import ch.broillet.veloce.R
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.calls.DialerActivity
import ch.broillet.veloce.settings.AppPalette
import ch.broillet.veloce.settings.ClockFormat
import ch.broillet.veloce.settings.ThemeMode
import ch.broillet.veloce.settings.SidePlayerSize
import ch.broillet.veloce.connection.ConnectionPriority
import ch.broillet.veloce.notifications.NoticeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class SettingsSection(@param:StringRes val title: Int, @param:StringRes val summary: Int, val symbol: CarSymbol) {
    CONNECTION(R.string.connection_and_audio, R.string.settings_connection_summary, CarSymbol.Connection),
    APPEARANCE(R.string.appearance, R.string.settings_appearance_summary, CarSymbol.Palette),
    DISPLAY(R.string.car_display, R.string.settings_display_summary, CarSymbol.SplitScreen),
    NAVIGATION(R.string.navigation, R.string.settings_navigation_summary, CarSymbol.Navigation),
    CALLS(R.string.phone_calls, R.string.settings_calls_summary, CarSymbol.Phone),
    MEDIA(R.string.notifications_and_media, R.string.settings_media_summary, CarSymbol.Bell),
    TODAY(R.string.day_overview, R.string.settings_today_summary, CarSymbol.Home),
    SUPPORT(R.string.tools_and_support, R.string.settings_support_summary, CarSymbol.Info),
}

@Composable
internal fun PhoneSettings(model: HomeModel, section: SettingsSection?, openSection: (SettingsSection?) -> Unit,
    mediaAccess: Boolean, openMediaAccess: () -> Unit, openBluetooth: () -> Unit,
    configureAutoConnect: () -> Unit, shareDiagnostics: () -> Unit, preview: () -> Unit, setup: () -> Unit,
    message: (String) -> Unit, modifier: Modifier) {
    val settings = LocalAppSettings.current
    val connection by model.connections.state.collectAsStateWithLifecycle()
    val forwardAudio by model.connections.forwardAudio.collectAsStateWithLifecycle()
    val routes by model.connections.options.collectAsStateWithLifecycle()
    val persistLogs by model.connections.persistLogs.collectAsStateWithLifecycle()
    val approvedCars by model.wirelessAuto.cars.collectAsStateWithLifecycle()
    val cache by model.lyricsCache.collectAsStateWithLifecycle()
    val clearing by model.clearingLyrics.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = context.applicationContext as VeloceApplication
    val wallpaper by app.wallpaper.version.collectAsStateWithLifecycle()
    val persistLyrics by app.lyrics.persistLyrics.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val photoError = stringResource(R.string.wallpaper_failed)
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val installed = withContext(Dispatchers.IO) { runCatching { app.wallpaper.set(uri) }.isSuccess }
            if (!installed) message(photoError)
        }
    }
    var backgroundLocation by remember { mutableStateOf(context.hasBackgroundLocation()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        backgroundLocation = context.hasBackgroundLocation()
    }
    val clearedMessage = stringResource(R.string.lyrics_cache_cleared)
    val failedMessage = stringResource(R.string.lyrics_cache_failed)
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    var phoneAddress by rememberSaveable { mutableStateOf("") }
    var invalidAddress by rememberSaveable { mutableStateOf(false) }
    val bluetoothPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var manageApps by rememberSaveable { mutableStateOf(false) }
    @Suppress("DEPRECATION")
    val version = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    LaunchedEffect(section) { if (section == SettingsSection.MEDIA) model.refreshLyricsCache() }

    val scrollStateHolder = rememberSaveableStateHolder()
    Column(modifier) {
        if (section != null) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 8.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { openSection(null) }) {
                    Icon(painterResource(R.drawable.ic_rounded_back), stringResource(R.string.back))
                }
                Text(stringResource(section.title), Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
            }
        }
        scrollStateHolder.SaveableStateProvider(section?.name ?: "index") {
            LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = if (section == null) 20.dp else 0.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (section) {
                    null -> settingsIndex(openSection)
                    SettingsSection.CONNECTION -> {
                        settingsGroup(R.string.usb_and_wireless) {
                            connection.route?.let { route ->
                                SettingsRow(stringResource(R.string.connection_status),
                                    stringResource(R.string.connection_route, route, connection.detail))
                                PanelDivider()
                            }
                            SettingsToggle(stringResource(R.string.settings_usb), stringResource(R.string.settings_usb_detail), routes.cable,
                                { checked -> model.connections.updateOptions { it.copy(cable = checked) } }, enabled = !connection.active)
                            PanelDivider()
                            SettingsToggle(stringResource(R.string.settings_wireless), stringResource(R.string.settings_wireless_detail), routes.wireless,
                                { checked -> model.connections.updateOptions { it.copy(wireless = checked) } }, enabled = !connection.active)
                            PanelDivider()
                            OptionMenu(stringResource(R.string.connection_priority), ConnectionPriority.entries, routes.priority,
                                { if (it == ConnectionPriority.CABLE) R.string.settings_usb else R.string.settings_wireless },
                                { priority -> model.connections.updateOptions { it.copy(priority = priority) } },
                                enabled = routes.cable && routes.wireless && !connection.active)
                            PanelDivider()
                            SettingsRow(stringResource(R.string.wireless_auto_connect),
                                stringResource(R.string.companion_summary, approvedCars.size),
                                onClick = configureAutoConnect, enabled = routes.wireless)
                            PanelDivider()
                            SettingsRow(stringResource(R.string.bluetooth_settings), stringResource(R.string.settings_bluetooth_detail),
                                onClick = openBluetooth)
                        }
                        settingsGroup(R.string.car_audio) {
                            SettingsToggle(stringResource(R.string.forward_audio), stringResource(when {
                                connection.active -> R.string.audio_change_disconnected
                                forwardAudio -> R.string.settings_forward_audio_detail
                                else -> R.string.settings_bluetooth_audio_detail
                            }), forwardAudio, model.connections::setForwardAudio, enabled = !connection.active)
                            if (connection.lastCarKey != null) {
                                PanelDivider()
                                OptionMenu(stringResource(R.string.last_car_audio), listOf(null, true, false), connection.carAudioOverride, {
                                    when (it) {
                                        true -> R.string.forward_audio
                                        false -> R.string.settings_phone_audio
                                        null -> R.string.use_default
                                    }
                                }, model.connections::setCarAudio, enabled = !connection.active)
                            }
                            if (connection.audioRoute.isNotBlank()) {
                                PanelDivider()
                                SettingsRow(stringResource(R.string.settings_audio_output), connection.audioRoute)
                            }
                            PanelDivider()
                            SettingsRow(stringResource(R.string.audio_reset), stringResource(R.string.audio_reset_detail),
                                onClick = { dialog = "audio_reset" }, enabled = !connection.active)
                        }
                        settingsGroup(R.string.settings_advanced) {
                            SettingsRow(stringResource(R.string.setup_certificate_title), stringResource(R.string.settings_certificate_detail),
                                onClick = { dialog = "identity" })
                            PanelDivider()
                            SettingsRow(stringResource(R.string.phone_bluetooth_address), stringResource(R.string.phone_bluetooth_address_detail),
                                onClick = {
                                    phoneAddress = model.connections.phoneBluetoothAddress.orEmpty()
                                    invalidAddress = false
                                    dialog = "bluetooth_address"
                                })
                            PanelDivider()
                            SettingsRow(stringResource(R.string.audio_adb_setup), stringResource(R.string.advanced_audio_detail),
                                onClick = { dialog = "audio_adb" })
                        }
                    }
                    SettingsSection.APPEARANCE -> {
                        settingsGroup(R.string.settings_theme_and_clock) {
                            SettingsRow(stringResource(R.string.phone_theme), stringResource(settings.theme.label()), onClick = { dialog = "theme" })
                            PanelDivider()
                            OptionMenu(stringResource(R.string.car_theme), ThemeMode.entries, settings.carTheme, ThemeMode::carLabel,
                                { mode -> model.settings.update { it.copy(carTheme = mode) } })
                            PanelDivider()
                            SettingsRow(stringResource(R.string.clock_format), stringResource(settings.clockFormat.label()), onClick = { dialog = "clock" })
                        }
                        settingsGroup(R.string.background_colors) {
                            Text(stringResource(R.string.palette_description), Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LazyRow(Modifier.selectableGroup().padding(vertical = 8.dp), contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                AppPalette.entries.forEach { palette ->
                                    item(key = palette.name) {
                                        PaletteOption(palette, settings.palette == palette) { model.settings.update { it.copy(palette = palette) } }
                                    }
                                }
                            }
                            CabinIllustration(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 380.dp)
                                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp))
                        }
                        settingsGroup(R.string.settings_car_backgrounds) {
                            SettingsRow(stringResource(R.string.car_wallpaper), stringResource(R.string.car_wallpaper_detail),
                                onClick = { photo.launch(arrayOf("image/*")) })
                            if (wallpaper > 0) {
                                PanelDivider()
                                SettingsRow(stringResource(R.string.remove_wallpaper),
                                    onClick = { scope.launch { withContext(Dispatchers.IO) { app.wallpaper.clear() } } })
                            }
                            PanelDivider()
                            SettingsToggle(stringResource(R.string.artwork_background), stringResource(R.string.artwork_background_detail),
                                settings.artworkBackground, { checked -> model.settings.update { it.copy(artworkBackground = checked) } })
                        }
                    }
                    SettingsSection.DISPLAY -> {
                        settingsGroup(R.string.settings_layout) {
                            SettingsRow(stringResource(R.string.display_overrides), stringResource(R.string.settings_display_overrides_detail),
                                onClick = { dialog = "display" })
                            PanelDivider()
                            OptionMenu(stringResource(R.string.side_player_size), SidePlayerSize.entries, settings.sidePlayerSize, {
                                when (it) {
                                    SidePlayerSize.COMPACT -> R.string.side_player_compact
                                    SidePlayerSize.BALANCED -> R.string.side_player_balanced
                                    SidePlayerSize.WIDE -> R.string.side_player_wide
                                }
                            }, { size -> model.settings.update { it.copy(sidePlayerSize = size) } })
                            PanelDivider()
                            SettingsToggle(stringResource(R.string.side_player_left), stringResource(R.string.side_player_left_detail),
                                settings.sidePlayerLeft, { left -> model.settings.update { it.copy(sidePlayerLeft = left) } })
                        }
                        settingsGroup(R.string.settings_apps_and_preview) {
                            SettingsRow(stringResource(R.string.car_apps), stringResource(R.string.manage_car_apps_detail), onClick = { manageApps = true })
                            PanelDivider()
                            SettingsRow(stringResource(R.string.car_preview), stringResource(R.string.preview_home_detail), onClick = preview)
                            PanelDivider()
                            SettingsRow(stringResource(R.string.cockpit_home), stringResource(R.string.cockpit_home_detail), onClick = {
                                runCatching { context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
                            })
                        }
                    }
                    SettingsSection.NAVIGATION -> {
                        settingsGroup(R.string.settings_location) {
                            VehicleGpsSetting(model)
                            if (connection.active && !backgroundLocation) {
                                PanelDivider()
                                val option = context.packageManager.backgroundPermissionOptionLabel.toString()
                                SettingsRow(stringResource(R.string.background_navigation), stringResource(R.string.background_navigation_detail, option),
                                    onClick = {
                                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null)))
                                    })
                            }
                        }
                        settingsGroup(R.string.settings_maps_and_guidance) {
                            SettingsToggle(stringResource(R.string.map_rotary), stringResource(R.string.map_rotary_detail), settings.mapRotary,
                                { checked -> model.settings.update { it.copy(mapRotary = checked) } })
                            PanelDivider()
                            SettingsToggle(stringResource(R.string.turn_edge), stringResource(R.string.turn_edge_detail), settings.turnEdge,
                                { checked -> model.settings.update { it.copy(turnEdge = checked) } })
                            PanelDivider()
                            SettingsToggle(stringResource(R.string.phone_navigation), stringResource(R.string.phone_navigation_detail), settings.phoneNavigation,
                                { checked -> model.settings.update { it.copy(phoneNavigation = checked) } })
                            PanelDivider()
                            SettingsToggle(stringResource(R.string.place_tiles), stringResource(R.string.place_tiles_detail), settings.placeTiles,
                                { checked -> model.settings.update { it.copy(placeTiles = checked) } })
                            PanelDivider()
                            SettingsToggle(stringResource(R.string.cluster_maps), stringResource(R.string.cluster_maps_detail), settings.clusterMaps,
                                { checked -> model.settings.update { it.copy(clusterMaps = checked) } })
                        }
                    }
                    SettingsSection.CALLS -> {
                        settingsGroup(R.string.settings_call_access) { PhoneCallsSettings() }
                        settingsGroup(R.string.calls) {
                            SettingsRow(stringResource(R.string.settings_open_phone), stringResource(R.string.call_settings_detail), onClick = {
                                context.startActivity(Intent(context, DialerActivity::class.java))
                            })
                        }
                    }
                    SettingsSection.MEDIA -> {
                        settingsGroup(R.string.notifications) {
                            SettingsRow(stringResource(R.string.notification_access), stringResource(
                                if (mediaAccess) R.string.settings_notification_access_on else R.string.setup_access_detail), onClick = openMediaAccess)
                            PanelDivider()
                            SettingsToggle(stringResource(R.string.notification_banners), stringResource(R.string.notification_banners_detail),
                                settings.notificationBanners, { checked -> model.settings.update { it.copy(notificationBanners = checked) } })
                            PanelDivider()
                            SettingsRow(stringResource(R.string.notice_filters), stringResource(R.string.settings_notice_filters_detail),
                                onClick = { dialog = "notice_filters" })
                        }
                        settingsGroup(R.string.settings_playback) {
                            SettingsToggle(stringResource(R.string.media_autoplay), stringResource(R.string.media_autoplay_detail), settings.autoplay,
                                { checked -> model.settings.update { it.copy(autoplay = checked) } })
                        }
                        settingsGroup(R.string.lyrics) {
                            SettingsToggle(stringResource(R.string.persist_lyrics), stringResource(R.string.persist_lyrics_detail), persistLyrics, { checked ->
                                scope.launch {
                                    val changed = withContext(Dispatchers.IO) { runCatching { app.lyrics.setPersistLyrics(checked) }.isSuccess }
                                    model.refreshLyricsCache()
                                    if (!changed) message(failedMessage)
                                }
                            })
                            PanelDivider()
                            SettingsRow(stringResource(R.string.lyrics_cache), pluralStringResource(R.plurals.lyrics_cache_size,
                                cache.count, cache.count, Formatter.formatShortFileSize(context, cache.bytes)),
                                onClick = { dialog = "cache" }, enabled = !clearing, trailing = if (clearing) ({
                                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                }) else null)
                        }
                    }
                    SettingsSection.TODAY -> settingsGroup(R.string.settings_weather_and_calendar) { OverviewSettings(model) }
                    SettingsSection.SUPPORT -> {
                        settingsGroup(R.string.settings_setup) {
                            SettingsRow(stringResource(R.string.setup_help), stringResource(R.string.settings_setup_help_detail),
                                onClick = { dialog = "help" })
                            PanelDivider()
                            SettingsRow(stringResource(R.string.review_setup), stringResource(R.string.settings_review_setup_detail), onClick = setup)
                        }
                        settingsGroup(R.string.settings_diagnostics) {
                            SettingsRow(stringResource(R.string.share_diagnostics), stringResource(R.string.diagnostics_description), onClick = shareDiagnostics)
                            PanelDivider()
                            SettingsToggle(stringResource(R.string.persist_logs), stringResource(R.string.persist_logs_detail), persistLogs, model.connections::setPersistLogs)
                            PanelDivider()
                            SettingsRow(stringResource(R.string.clear_logs), stringResource(R.string.clear_logs_detail), onClick = { dialog = "clear_logs" })
                        }
                        item {
                            Column(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                CarGlyph(CarSymbol.Veloce, Modifier.size(28.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(stringResource(R.string.app_version, version), style = MaterialTheme.typography.labelLarge)
                                Text(stringResource(R.string.about_veloce), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
        }
    }
    if (manageApps) CarAppsSheet(model) { manageApps = false }
    when (dialog) {
        "identity" -> ProjectionIdentityDialog(model) { dialog = null }
        "help" -> LocalHelpDialog(openBluetooth, openMediaAccess) { dialog = null }
        "audio_adb" -> AlertDialog(onDismissRequest = { dialog = null }, title = { Text(stringResource(R.string.audio_adb_setup)) },
            text = {
                Box(Modifier.verticalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(stringResource(R.string.audio_adb_commands), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }, confirmButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.done)) } })
        "display" -> CarDisplayDialog(settings.carDisplay, { dialog = null }) { display ->
            model.settings.update { it.copy(carDisplay = display) }
            dialog = null
        }
        "notice_filters" -> AlertDialog(onDismissRequest = { dialog = null }, title = { Text(stringResource(R.string.notice_filters)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                NoticeKind.entries.forEach { kind ->
                    val title = when (kind) {
                        NoticeKind.MESSAGE -> R.string.notice_messages
                        NoticeKind.MISSED_CALL -> R.string.notice_missed_calls
                        NoticeKind.ALARM -> R.string.notice_alarms
                        NoticeKind.REMINDER -> R.string.notice_reminders
                        NoticeKind.OTHER -> R.string.notice_other
                    }
                    SettingsToggle(stringResource(title), null, kind in settings.noticeKinds, { enabled ->
                        model.settings.update { it.copy(noticeKinds = if (enabled) it.noticeKinds + kind else it.noticeKinds - kind) }
                    })
                }
            } }, confirmButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.done)) } })
        "audio_reset", "clear_logs" -> {
            val reset = dialog == "audio_reset"
            AlertDialog(onDismissRequest = { dialog = null }, title = { Text(stringResource(if (reset) R.string.audio_reset else R.string.clear_logs)) },
                text = { Text(stringResource(if (reset) R.string.audio_reset_detail else R.string.clear_logs_detail)) },
                confirmButton = { TextButton(onClick = {
                    if (reset) model.connections.resetAudioModes() else model.connections.clearLogs()
                    dialog = null
                }) { Text(stringResource(if (reset) R.string.apply else R.string.clear_logs)) } },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } })
        }
        "bluetooth_address" -> AlertDialog(onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.phone_bluetooth_address)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.phone_bluetooth_address_help))
                    OutlinedTextField(phoneAddress, { phoneAddress = it.take(24); invalidAddress = false },
                        label = { Text("AA:BB:CC:DD:EE:FF") }, singleLine = true, isError = invalidAddress,
                        supportingText = { if (invalidAddress) Text(stringResource(R.string.invalid_bluetooth_address)) })
                }
            },
            confirmButton = { TextButton(onClick = {
                if (model.connections.savePhoneBluetoothAddress(phoneAddress)) {
                    dialog = null
                    if (phoneAddress.isNotBlank() && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                        bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                } else invalidAddress = true
            }) { Text(stringResource(R.string.save_address)) } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } })
        "theme" -> ChoiceDialog(stringResource(R.string.phone_theme), stringResource(R.string.phone_theme_detail),
            ThemeMode.entries.map { it to stringResource(it.label()) }, settings.theme, { dialog = null }) { choice ->
            model.settings.update { it.copy(theme = choice) }; dialog = null
        }
        "clock" -> ChoiceDialog(stringResource(R.string.clock_format), stringResource(R.string.clock_format_detail),
            ClockFormat.entries.map { it to stringResource(it.label()) }, settings.clockFormat, { dialog = null }) { choice ->
            model.settings.update { it.copy(clockFormat = choice) }; dialog = null
        }
        "cache" -> AlertDialog(onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.clear_lyrics_cache)) },
            text = { Text(stringResource(R.string.clear_lyrics_cache_detail)) },
            confirmButton = { TextButton(onClick = {
                dialog = null
                model.clearLyricsCache { success ->
                    message(if (success) clearedMessage else failedMessage)
                }
            }) { Text(stringResource(R.string.clear_cache)) } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } })
    }
}

private fun Context.hasBackgroundLocation(): Boolean =
    checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun LazyListScope.settingsIndex(openSection: (SettingsSection) -> Unit) {
    item {
        Column(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.settings), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(R.string.settings_description), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    item {
        PhonePanel {
            SettingsSection.entries.forEachIndexed { index, section ->
                if (index > 0) PanelDivider()
                SettingsRow(stringResource(section.title), stringResource(section.summary), section.symbol, onClick = { openSection(section) })
            }
        }
    }
}

private fun LazyListScope.settingsGroup(@StringRes title: Int, content: @Composable ColumnScope.() -> Unit) {
    item(key = title) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SectionLabel(stringResource(title))
            PhonePanel(content = content)
        }
    }
}

@Composable
private fun PaletteOption(palette: AppPalette, selected: Boolean, select: () -> Unit) {
    val preview = paletteColors(palette, dark = true)
    val scale by animateFloatAsState(if (selected) 1f else .9f, spring(.8f, 450f), label = "Palette selection")
    Column(Modifier.width(76.dp).clip(MaterialTheme.shapes.medium)
        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
        .selectable(selected, role = Role.RadioButton, onClick = select).padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(40.dp).graphicsLayer { scaleX = scale; scaleY = scale }.clip(CircleShape), contentAlignment = Alignment.Center) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().weight(1f).background(preview.primary))
                Row(Modifier.weight(1f)) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(preview.secondaryContainer))
                    Box(Modifier.weight(1f).fillMaxHeight().background(preview.tertiary))
                }
            }
            if (selected) Box(Modifier.size(22.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                CarGlyph(CarSymbol.Check, Modifier.size(14.dp), MaterialTheme.colorScheme.onPrimary)
            }
        }
        Text(stringResource(palette.label()), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun <T> ChoiceDialog(title: String, detail: String, choices: List<Pair<T, String>>, selected: T,
    dismiss: () -> Unit, choose: (T) -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(detail, Modifier.padding(bottom = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.selectableGroup()) {
                choices.forEach { (value, label) ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).selectable(value == selected, role = Role.RadioButton,
                        onClick = { choose(value) }).background(if (value == selected) MaterialTheme.colorScheme.secondaryContainer
                            else androidx.compose.ui.graphics.Color.Transparent).padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(value == selected, onClick = null)
                        Text(label, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } })
}

private fun ThemeMode.label(): Int = when (this) {
    ThemeMode.SYSTEM -> R.string.follow_system
    ThemeMode.DARK -> R.string.theme_dark
    ThemeMode.LIGHT -> R.string.theme_light
}

private fun ClockFormat.label(): Int = when (this) {
    ClockFormat.SYSTEM -> R.string.follow_system
    ClockFormat.TWELVE_HOUR -> R.string.clock_12
    ClockFormat.TWENTY_FOUR_HOUR -> R.string.clock_24
}

private fun AppPalette.label(): Int = when (this) {
    AppPalette.GRAPHITE -> R.string.palette_graphite
    AppPalette.DYNAMIC -> R.string.palette_dynamic
    AppPalette.SAGE -> R.string.palette_sage
    AppPalette.OCEAN -> R.string.palette_ocean
    AppPalette.EMBER -> R.string.palette_ember
}
