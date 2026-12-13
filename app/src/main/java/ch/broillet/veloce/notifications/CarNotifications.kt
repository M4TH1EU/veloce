package ch.broillet.veloce.notifications

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.core.os.BundleCompat
import androidx.car.app.notification.CarAppExtender
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class NoticeKind { MESSAGE, MISSED_CALL, ALARM, REMINDER, OTHER }

data class CarNotice(val key: String, val app: String, val title: String, val text: String, val postedAt: Long,
    val packageName: String = "", val kind: NoticeKind = NoticeKind.OTHER,
    val reply: Notification.Action? = null, val markRead: PendingIntent? = null, val messageTime: Long = 0)
data class NoticeAlert(val notice: CarNotice, val sequence: Long, val createdAt: Long = SystemClock.elapsedRealtime())

class CarNotifications(private val context: Context, private val bannerAllowed: (NoticeKind) -> Boolean = { true }) {
    private val current = MutableStateFlow<List<CarNotice>>(emptyList())
    val notices = current.asStateFlow()
    private val latest = MutableStateFlow<NoticeAlert?>(null)
    val alert = latest.asStateFlow()
    private val available = MutableStateFlow(false)
    val connected = available.asStateFlow()
    private val navigationNotice = MutableStateFlow<CarNotice?>(null)
    val navigation = navigationNotice.asStateFlow()
    private var sequence = 0L
    private val pending = ArrayDeque<NoticeAlert>()

    fun connect(notifications: Array<StatusBarNotification>) {
        navigationNotice.value = notifications.filter(::isNavigation).maxByOrNull { it.postTime }?.let { read(it, navigation = true) }
        current.value = notifications.mapNotNull(::read).sortedByDescending { it.postedAt }.take(50)
        latest.value = null
        pending.clear()
        available.value = true
    }

    fun posted(notification: StatusBarNotification, interrupt: Boolean) {
        if (isNavigation(notification)) {
            navigationNotice.value = read(notification, navigation = true)
            return
        }
        val notice = read(notification)
        val previous = current.value.firstOrNull { it.key == notification.key }
        if (notice == null) { remove(notification.key); return }
        current.value = (listOf(notice) + current.value.filterNot { it.key == notice.key }).sortedByDescending { it.postedAt }.take(50)
        val changed = previous == null || previous.title != notice.title || previous.text != notice.text ||
            previous.messageTime != notice.messageTime
        if (interrupt && changed && bannerAllowed(notice.kind) &&
            (previous == null || notice.kind == NoticeKind.MESSAGE || notification.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0)) {
            val alert = NoticeAlert(notice, ++sequence)
            if (latest.value == null) latest.value = alert
            else {
                if (pending.size >= 10) pending.removeFirst()
                pending.addLast(alert)
            }
        }
    }

    fun remove(key: String) {
        if (navigationNotice.value?.key == key) navigationNotice.value = null
        current.value = current.value.filterNot { it.key == key }
        pending.removeAll { it.notice.key == key }
        if (latest.value?.notice?.key == key) advance()
    }

    fun dismissAlert(sequence: Long) {
        if (latest.value?.sequence == sequence) advance()
    }

    private fun advance() {
        val now = SystemClock.elapsedRealtime()
        while (pending.isNotEmpty()) {
            val next = pending.removeFirst()
            if (now - next.createdAt <= 60_000 && bannerAllowed(next.notice.kind)) {
                latest.value = next.copy(createdAt = now)
                return
            }
        }
        latest.value = null
    }

    fun disconnect() {
        current.value = emptyList()
        latest.value = null
        pending.clear()
        available.value = false
        navigationNotice.value = null
    }

    fun markRead(key: String): Boolean = runCatching {
        val intent = current.value.firstOrNull { it.key == key }?.markRead ?: return false
        intent.send()
        remove(key)
        true
    }.getOrDefault(false)

    fun reply(key: String, text: String): Boolean = runCatching {
        if (text.isBlank()) return false
        val action = current.value.firstOrNull { it.key == key }?.reply ?: return false
        val input = action.remoteInputs.firstOrNull { it.allowFreeFormInput } ?: return false
        val intent = Intent()
        RemoteInput.addResultsToIntent(arrayOf(input), intent, Bundle().apply { putCharSequence(input.resultKey, text.trim().take(200)) })
        action.actionIntent.send(context, 0, intent)
        true
    }.getOrDefault(false)

    private fun isNavigation(sbn: StatusBarNotification): Boolean =
        sbn.isOngoing && sbn.packageName in setOf("com.google.android.apps.maps", "com.waze") &&
            sbn.notification.category == Notification.CATEGORY_NAVIGATION

    @Suppress("DEPRECATION")
    private fun read(sbn: StatusBarNotification, navigation: Boolean = false): CarNotice? {
        val notification = sbn.notification
        if (sbn.packageName == context.packageName || (sbn.isOngoing && !navigation) || notification.visibility == Notification.VISIBILITY_SECRET ||
            notification.category == Notification.CATEGORY_CALL ||
            notification.extras.getString(Notification.EXTRA_TEMPLATE) == Notification.CallStyle::class.java.name ||
            notification.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_LOCAL_ONLY) != 0 ||
            notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return null
        val extras = notification.extras
        val extended = if (navigation) runCatching { CarAppExtender(notification) }.getOrNull() else null
        val message = Notification.MessagingStyle.Message.getMessagesFromBundleArray(
            BundleCompat.getParcelableArray(extras, Notification.EXTRA_MESSAGES, Bundle::class.java)).lastOrNull()
        val title = (extended?.contentTitle ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty()
        val text = extended?.contentText?.toString() ?: if (message != null) listOfNotNull(message.senderPerson?.name, message.text).joinToString(": ") else
            (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT)
                ?: extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull())?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return null
        val app = try {
            context.packageManager.getApplicationInfo(sbn.packageName, 0).loadLabel(context.packageManager).toString()
        } catch (_: PackageManager.NameNotFoundException) { sbn.packageName }
        val kind = when {
            message != null || notification.category == Notification.CATEGORY_MESSAGE -> NoticeKind.MESSAGE
            notification.category == Notification.CATEGORY_MISSED_CALL -> NoticeKind.MISSED_CALL
            notification.category == Notification.CATEGORY_ALARM -> NoticeKind.ALARM
            notification.category in setOf(Notification.CATEGORY_REMINDER, Notification.CATEGORY_EVENT) -> NoticeKind.REMINDER
            else -> NoticeKind.OTHER
        }
        val actions = notification.actions.orEmpty().filter { it.actionIntent?.creatorPackage == sbn.packageName && !it.isAuthenticationRequired }
        return CarNotice(sbn.key, app.take(100), title.take(200), text.take(1000), sbn.postTime, sbn.packageName, kind,
            reply = actions.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY &&
                it.remoteInputs?.any { input -> input.allowFreeFormInput } == true },
            markRead = actions.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ }?.actionIntent,
            messageTime = message?.timestamp ?: 0)
    }
}
