package ch.broillet.veloce.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.R
import ch.broillet.veloce.notifications.CarNotifications
import ch.broillet.veloce.notifications.CarNotice
import kotlinx.coroutines.delay
import java.util.Date

@Composable
fun CarNotificationsContent(notifications: CarNotifications, modifier: Modifier = Modifier, packageFilter: String? = null) {
    val all by notifications.notices.collectAsStateWithLifecycle()
    val filters = LocalAppSettings.current.noticeKinds
    val notices = all.filter { it.kind in filters && (packageFilter == null || it.packageName == packageFilter) }
    val connected by notifications.connected.collectAsStateWithLifecycle()
    val keyboard = LocalCarKeyboard.current
    val replyHint = stringResource(R.string.reply)
    var failed by remember { mutableStateOf(false) }
    if (!connected || notices.isEmpty()) {
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            GlassSurface(Modifier.size(96.dp), RoundedCornerShape(32.dp), containerColor = MaterialTheme.colorScheme.primaryContainer) {
                CarGlyph(CarSymbol.Bell, Modifier.size(44.dp).align(Alignment.Center), MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Spacer(Modifier.height(20.dp))
            Text(stringResource(if (connected) R.string.all_caught_up else R.string.notifications), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(if (connected) R.string.notifications_empty_detail else R.string.notification_access_needed),
                Modifier.widthIn(max = 480.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        return
    }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
        if (failed) item { Text(stringResource(R.string.notice_action_failed), color = MaterialTheme.colorScheme.error) }
        items(notices, key = { it.key }) { notice ->
            CarNotificationCard(notice, { notifications.remove(notice.key) },
                reply = { keyboard(CarKeyboardRequest("", replyHint, {}, { if (it.isNotBlank()) failed = !notifications.reply(notice.key, it) }, R.string.send)) },
                markRead = { failed = !notifications.markRead(notice.key) })
        }
    }
}

@Composable
private fun CarNotificationCard(notice: CarNotice, hide: () -> Unit, reply: () -> Unit, markRead: () -> Unit) {
    val is24Hour = LocalAppSettings.current.clockFormat.is24Hour(LocalContext.current)
    val time = android.text.format.DateFormat.format(if (is24Hour) "HH:mm" else "h:mm a", Date(notice.postedAt)).toString()
    GlassSurface {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PackageIcon(notice.packageName, Modifier.size(36.dp))
                Text(notice.app, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(time, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                GlassIconButton(CarSymbol.Close, stringResource(R.string.hide_notification), hide, size = 48.dp, iconSize = 24.dp, opacity = 0f)
            }
            if (notice.title.isNotBlank()) Text(notice.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (notice.text.isNotBlank()) Text(notice.text, style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (notice.reply != null || notice.markRead != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (notice.reply != null) FilledTonalButton(onClick = reply) { Text(stringResource(R.string.reply)) }
                if (notice.markRead != null) TextButton(onClick = markRead) { Text(stringResource(R.string.mark_as_read)) }
            }
        }
    }
}

@Composable
fun CarNotificationBanner(notifications: CarNotifications, open: () -> Unit, modifier: Modifier = Modifier) {
    val alert by notifications.alert.collectAsStateWithLifecycle()
    val current = alert ?: return
    if (current.notice.kind !in LocalAppSettings.current.noticeKinds) {
        LaunchedEffect(current.sequence) { notifications.dismissAlert(current.sequence) }
        return
    }
    var remaining by remember(current.sequence) { mutableLongStateOf(7_000 - (SystemClock.elapsedRealtime() - current.createdAt)) }
    LaunchedEffect(current.sequence) {
        while (remaining > 0) {
            delay(minOf(100, remaining))
            remaining = 7_000 - (SystemClock.elapsedRealtime() - current.createdAt)
        }
        notifications.dismissAlert(current.sequence)
    }
    if (remaining <= 0) return
    AnimatedContent(current, modifier = modifier.widthIn(max = 600.dp).fillMaxWidth(),
        transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(100)) },
        contentKey = { it.sequence }, label = "Notification banner") { shown ->
        GlassSurface(onClick = { notifications.dismissAlert(shown.sequence); open() },
            modifier = Modifier.fillMaxWidth(), selected = true, opacity = 1f) {
            Column {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    PackageIcon(shown.notice.packageName, Modifier.size(48.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(shown.notice.app, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.primary)
                        Text(shown.notice.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(shown.notice.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    GlassIconButton(CarSymbol.Close, stringResource(R.string.hide_notification), { notifications.dismissAlert(shown.sequence) },
                        size = 48.dp, iconSize = 24.dp, opacity = 0f)
                }
                LinearProgressIndicator(progress = { if (shown.sequence == current.sequence) (remaining / 7_000f).coerceIn(0f, 1f) else 0f },
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
