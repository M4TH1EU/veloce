package ch.broillet.veloce.ui

import android.os.SystemClock
import android.telecom.Call
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.R
import ch.broillet.veloce.calls.CarCall
import ch.broillet.veloce.calls.CarCalls
import ch.broillet.veloce.calls.CallCommand
import ch.broillet.veloce.calls.CallControl
import ch.broillet.veloce.calls.CallPhase
import kotlinx.coroutines.delay

private val callGreen: Color
    @Composable get() = if (LocalCarDark.current) Color(0xFF79D9AA) else Color(0xFF196845)

@Composable
internal fun FullscreenCall(current: List<CarCall>, calls: CarCalls, modifier: Modifier, openTones: (Int) -> Unit) {
    var selected by remember { mutableStateOf<String?>(null) }
    val incoming = current.firstOrNull { it.phase == CallPhase.RINGING }
    LaunchedEffect(incoming?.key) { if (incoming != null) selected = incoming.key }
    val call = current.firstOrNull { it.key == selected } ?: current.first()
    BoxWithConstraints(modifier) {
        val compact = maxHeight < 280.dp
        val showAvatar = maxHeight >= if (current.size > 1) 280.dp else 220.dp
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (current.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                current.forEach { item ->
                    CarTextButton(item.caller.ifBlank { stringResource(R.string.unknown_caller) }, { selected = item.key },
                        Modifier.widthIn(max = 240.dp), selected = item.key == call.key, size = 48.dp)
                }
            }
            Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (showAvatar) Box(Modifier.size(if (compact) 64.dp else 88.dp).background(callGreen.copy(alpha = .12f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    CarGlyph(CarSymbol.Phone, Modifier.size(if (compact) 32.dp else 40.dp), callGreen)
                }
                Text(call.caller.ifBlank { stringResource(R.string.unknown_caller) }, Modifier.fillMaxWidth(),
                    style = if (compact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOf(call.app, callStatus(call)).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.titleLarge, color = callGreen, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if ((!compact || current.size == 1) && call.phase == CallPhase.UNKNOWN && call.detail.isNotBlank()) Text(call.detail, style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (call.controls.isEmpty()) Text(stringResource(R.string.call_controls_unavailable), Modifier.padding(16.dp),
                textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                call.controls.forEach { control -> CallAction(call, control) { calls.perform(call.key, control) } }
                val native = call.telecomCall
                val phone = calls.phone
                if (native != null && !native.ringing && phone != null) {
                    val muted by phone.muted.collectAsStateWithLifecycle()
                    val bluetooth by phone.bluetooth.collectAsStateWithLifecycle()
                    val hasBluetooth by phone.hasBluetooth.collectAsStateWithLifecycle()
                    if (native.canMute) CarTextButton(stringResource(if (muted) R.string.call_unmute else R.string.call_mute),
                        phone::toggleMute, size = 64.dp)
                    if (hasBluetooth) CarTextButton(stringResource(if (bluetooth) R.string.call_handset else R.string.call_bluetooth),
                        phone::toggleBluetooth, size = 64.dp)
                    if (native.state == Call.STATE_ACTIVE) CarTextButton(stringResource(R.string.call_keypad), { openTones(native.id) }, size = 64.dp)
                }
            }
        }
    }
}

@Composable
internal fun CallPill(call: CarCall, calls: CarCalls, open: () -> Unit, modifier: Modifier, opacity: Float) {
    GlassSurface(modifier.widthIn(max = 440.dp).fillMaxWidth().height(68.dp), CircleShape, onClick = open, opacity = opacity,
        containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(44.dp).background(callGreen.copy(alpha = .12f), CircleShape), contentAlignment = Alignment.Center) {
                CarGlyph(CarSymbol.Phone, Modifier.size(24.dp), callGreen)
            }
            Column(Modifier.weight(1f)) {
                Text(call.caller.ifBlank { stringResource(R.string.unknown_caller) }, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(callStatus(call), style = MaterialTheme.typography.labelLarge, color = callGreen,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (call.phase == CallPhase.RINGING) call.controls.firstOrNull { it.command == CallCommand.ANSWER }?.let { control ->
                CallPillAction(call, control) { calls.perform(call.key, control) }
            }
            val end = call.controls.firstOrNull { it.command == CallCommand.END || it.command == CallCommand.DECLINE }
            if (end != null) CallPillAction(call, end) { calls.perform(call.key, end) }
            else GlassIconButton(CarSymbol.ChevronRight, stringResource(R.string.expand_call), open, size = 56.dp, opacity = 0f)
        }
    }
}

@Composable
private fun CallPillAction(call: CarCall, control: CallControl, click: () -> Unit) {
    val answer = control.command == CallCommand.ANSWER
    val label = callActionLabel(call, control)
    Surface(click, Modifier.size(56.dp).semantics { contentDescription = label }, shape = CircleShape,
        color = if (answer) callGreen.copy(alpha = .2f) else MaterialTheme.colorScheme.errorContainer,
        contentColor = if (answer) callGreen else MaterialTheme.colorScheme.onErrorContainer) {
        Box(contentAlignment = Alignment.Center) { CarGlyph(if (answer) CarSymbol.Phone else CarSymbol.CallEnd, Modifier.size(28.dp), LocalContentColor.current) }
    }
}

@Composable
private fun CallAction(call: CarCall, control: CallControl, click: () -> Unit) {
    val destructive = control.command == CallCommand.DECLINE || control.command == CallCommand.END
    val answer = control.command == CallCommand.ANSWER
    FilledTonalButton(click, Modifier.height(64.dp).widthIn(min = 144.dp), colors = ButtonDefaults.filledTonalButtonColors(
        containerColor = when {
            destructive -> MaterialTheme.colorScheme.errorContainer
            answer -> callGreen.copy(alpha = .2f)
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        }, contentColor = when {
            destructive -> MaterialTheme.colorScheme.onErrorContainer
            answer -> callGreen
            else -> MaterialTheme.colorScheme.onSurface
        })) {
        if (control.command != CallCommand.OTHER) {
            CarGlyph(if (destructive) CarSymbol.CallEnd else CarSymbol.Phone, Modifier.size(28.dp), LocalContentColor.current)
            Spacer(Modifier.width(12.dp))
        }
        Text(callActionLabel(call, control), style = MaterialTheme.typography.titleMedium, maxLines = 1)
    }
}

@Composable
private fun callActionLabel(call: CarCall, control: CallControl): String = control.label ?: stringResource(when (control.command) {
    CallCommand.ANSWER -> if (call.video) R.string.answer_video_call else R.string.answer_call
    CallCommand.DECLINE -> R.string.decline_call
    CallCommand.END -> R.string.end_call
    CallCommand.OTHER -> R.string.call_status
})

@Composable
private fun callStatus(call: CarCall): String {
    val status = stringResource(when (call.phase) {
        CallPhase.RINGING -> R.string.incoming_call
        CallPhase.ONGOING -> if (call.connectedAt != null) R.string.connected_call else R.string.ongoing_call
        CallPhase.UNKNOWN -> R.string.call_status
    })
    val duration = call.connectedAt?.let { connectedAt ->
        val start = remember(connectedAt) { SystemClock.elapsedRealtime() - (System.currentTimeMillis() - connectedAt).coerceAtLeast(0) }
        val seconds by produceState((SystemClock.elapsedRealtime() - start).coerceAtLeast(0) / 1000, start) {
            while (true) { value = (SystemClock.elapsedRealtime() - start).coerceAtLeast(0) / 1000; delay(1000) }
        }
        DateUtils.formatElapsedTime(seconds)
    }
    return listOfNotNull(status, duration).joinToString(" · ")
}
