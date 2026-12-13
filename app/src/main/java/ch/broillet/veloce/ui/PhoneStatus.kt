package ch.broillet.veloce.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

private data class PhoneState(val battery: Int? = null, val charging: Boolean = false, val powerSave: Boolean = false, val wifi: Boolean = false,
    val connected: Boolean = false, val networkLevel: Int? = null)

@Composable
private fun rememberPhoneState(): State<PhoneState> {
    val context = LocalContext.current.applicationContext
    return produceState(PhoneState(), context) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val telephony = context.getSystemService(TelephonyManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        var capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        var cellular: Int? = runCatching { telephony?.signalStrength?.level }.getOrNull()
        fun publishNetwork() {
            val wifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val rssi = capabilities?.signalStrength?.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED }
            val level = if (wifi) rssi?.let { ((it + 95) / 10).coerceIn(0, 4) } else cellular
            value = value.copy(wifi = wifi, connected = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
                networkLevel = level)
        }
        val battery = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null) return
                if (intent.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) {
                    value = value.copy(powerSave = power.isPowerSaveMode)
                    return
                }
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                value = value.copy(battery = level.takeIf { it >= 0 && scale > 0 }?.let { it * 100 / scale },
                    charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0, powerSave = power.isPowerSaveMode)
            }
        }
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply { addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) }
        ContextCompat.registerReceiver(context, battery, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            ?.let { battery.onReceive(context, it) }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                context.mainExecutor.execute { capabilities = caps; publishNetwork() }
            }
            override fun onLost(network: Network) {
                context.mainExecutor.execute { capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork); publishNetwork() }
            }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        val signal = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
            override fun onSignalStrengthsChanged(strength: SignalStrength) { cellular = strength.level; publishNetwork() }
        }
        val registered = runCatching { telephony?.registerTelephonyCallback(context.mainExecutor, signal); telephony != null }.getOrDefault(false)
        publishNetwork()
        awaitDispose {
            context.unregisterReceiver(battery)
            connectivity.unregisterNetworkCallback(callback)
            if (registered) telephony?.unregisterTelephonyCallback(signal)
        }
    }
}

@Composable
private fun BatteryIndicator(level: Int?, charging: Boolean, powerSave: Boolean) {
    val outline = LocalContentColor.current
    val fill = when {
        charging -> Color(0xFF34C759)
        powerSave -> Color(0xFFFFCC00)
        level != null && level <= 20 -> Color(0xFFFF453A)
        else -> outline
    }
    Canvas(Modifier.size(30.dp, 16.dp)) {
        scale(size.width / 30f, size.height / 16f, Offset.Zero) {
            drawRoundRect(outline.copy(alpha = .45f), Offset(.7f, 1.2f), Size(25.8f, 13.6f), CornerRadius(4.2f), style = Stroke(1.1f))
            drawRoundRect(outline.copy(alpha = .45f), Offset(28f, 5.7f), Size(1.8f, 4.6f), CornerRadius(.9f))
            drawRoundRect(outline.copy(alpha = .1f), Offset(2.4f, 2.9f), Size(22.4f, 10.2f), CornerRadius(2.6f))
            val width = 22.4f * ((level ?: 0).coerceIn(0, 100) / 100f)
            if (width > 0) drawRoundRect(fill, Offset(2.4f, 2.9f), Size(width.coerceAtLeast(2f), 10.2f), CornerRadius(minOf(2.6f, width / 2)))
            if (charging) {
                val bolt = Path().apply {
                    moveTo(15.5f, 1.8f); lineTo(9.7f, 8.8f); lineTo(13.5f, 8.8f)
                    lineTo(12.7f, 14.2f); lineTo(19f, 6.5f); lineTo(15.1f, 6.5f); close()
                }
                drawPath(bolt, Color.Black.copy(alpha = .55f), style = Stroke(1.3f, join = StrokeJoin.Round))
                drawPath(bolt, Color.White)
            }
        }
    }
}

@Composable
private fun NetworkIndicator(wifi: Boolean, connected: Boolean, level: Int?) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(22.dp, 18.dp)) {
        scale(size.width / 24f, size.height / 20f, Offset.Zero) {
            if (wifi) {
                repeat(2) { ring ->
                    val radius = if (ring == 0) 14.5f else 9.3f
                    val threshold = if (ring == 0) 3 else 2
                    drawArc(color.copy(alpha = if (connected && (level == null || level >= threshold)) 1f else .22f), 225f, 90f, false,
                        Offset(12f - radius, 19f - radius), Size(radius * 2, radius * 2), style = Stroke(3.2f, cap = StrokeCap.Round))
                }
                drawCircle(color.copy(alpha = if (connected) 1f else .22f), 2.1f, Offset(12f, 17f))
            } else repeat(4) { bar ->
                val height = 4f + bar * 4f
                val alpha = if (!connected) .22f else if (level == null) .5f else if (level > bar) 1f else .22f
                drawRoundRect(color.copy(alpha = alpha), Offset(2f + bar * 5.2f, 18f - height), Size(3.8f, height), CornerRadius(1.2f))
            }
        }
    }
}

@Composable
internal fun CarSidebarStatus(compact: Boolean) {
    val status by rememberPhoneState()
    val clock by rememberClock()
    val is24Hour = LocalAppSettings.current.clockFormat.is24Hour(LocalContext.current)
    val label = buildString {
        append(DateFormat.format(if (is24Hour) "HH:mm" else "h:mm a", clock))
        append(status.battery?.let { ", battery $it percent" } ?: ", battery")
        if (status.charging) append(", charging")
        append(if (status.connected) if (status.wifi) ", Wi-Fi" else ", cellular" else ", offline")
        status.networkLevel?.let { append(", signal $it of 4") }
    }
    val level = if (status.connected) status.networkLevel?.coerceIn(0, 4) else 0
    Column(Modifier.clearAndSetSemantics { contentDescription = label }, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp)) {
        Text(DateFormat.format(if (is24Hour) "HH:mm" else "h:mm", clock).toString(),
            style = MaterialTheme.typography.titleMedium.copy(fontSize = if (compact) 18.sp else 20.sp,
                lineHeight = if (compact) 22.sp else 24.sp, fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.sp, fontFeatureSettings = "tnum"), maxLines = 1, softWrap = false)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            NetworkIndicator(status.wifi, status.connected, level)
            BatteryIndicator(status.battery, status.charging, status.powerSave)
        }
    }
}
