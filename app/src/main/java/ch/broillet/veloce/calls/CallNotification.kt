package ch.broillet.veloce.calls

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.StatusBarNotification
import androidx.core.os.BundleCompat

enum class CallPhase { RINGING, ONGOING, UNKNOWN }
enum class CallCommand { ANSWER, DECLINE, END, OTHER }

data class CallControl(val command: CallCommand, val intent: PendingIntent? = null, val label: String? = null,
    val authenticationRequired: Boolean = false)

internal data class CarCall(val key: String, val packageName: String, val app: String, val caller: String,
    val detail: String, val phase: CallPhase, val controls: List<CallControl>, val connectedAt: Long? = null,
    val video: Boolean = false, val telecomCall: CallView? = null)

@Suppress("DEPRECATION")
internal fun readCallNotification(context: Context, sbn: StatusBarNotification): CarCall? {
    val notification = sbn.notification
    val styled = notification.extras.getString(Notification.EXTRA_TEMPLATE) == Notification.CallStyle::class.java.name
    if (sbn.packageName == context.packageName || (!styled && notification.category != Notification.CATEGORY_CALL) ||
        notification.visibility == Notification.VISIBILITY_SECRET || notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
    val extras = notification.extras
    // This CallStyle bundle key has been written since Android 12, before its public constant.
    @SuppressLint("InlinedApi")
    val phase = when (extras.getInt(Notification.EXTRA_CALL_TYPE)) {
        Notification.CallStyle.CALL_TYPE_INCOMING, Notification.CallStyle.CALL_TYPE_SCREENING -> CallPhase.RINGING
        Notification.CallStyle.CALL_TYPE_ONGOING -> CallPhase.ONGOING
        else -> CallPhase.UNKNOWN
    }
    val controls = buildList {
        fun addIntent(key: String, command: CallCommand) {
            val intent = BundleCompat.getParcelable(extras, key, PendingIntent::class.java) ?: return
            val action = notification.actions?.firstOrNull { it.actionIntent == intent }
            add(CallControl(command, intent, authenticationRequired = action?.isAuthenticationRequired == true))
        }
        if (phase == CallPhase.RINGING) {
            addIntent(Notification.EXTRA_DECLINE_INTENT, CallCommand.DECLINE)
            addIntent(Notification.EXTRA_HANG_UP_INTENT, CallCommand.DECLINE)
            addIntent(Notification.EXTRA_ANSWER_INTENT, CallCommand.ANSWER)
        } else if (phase == CallPhase.ONGOING) addIntent(Notification.EXTRA_HANG_UP_INTENT, CallCommand.END)
        notification.actions.orEmpty().forEach { action ->
            val intent = action.actionIntent ?: return@forEach
            if (none { it.intent == intent } && action.remoteInputs.isNullOrEmpty() && !action.title.isNullOrBlank()) {
                add(CallControl(CallCommand.OTHER, intent, action.title.toString().take(80), action.isAuthenticationRequired))
            }
        }
    }
    if (!styled && controls.isEmpty() && !sbn.isOngoing) return null
    val person = BundleCompat.getParcelable(extras, Notification.EXTRA_CALL_PERSON, Person::class.java)
    val caller = (person?.name ?: extras.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty().take(200)
    val app = try {
        context.packageManager.getApplicationInfo(sbn.packageName, 0)
            .loadLabel(context.packageManager).toString().take(100)
    } catch (_: PackageManager.NameNotFoundException) { sbn.packageName }
    val connectedAt = notification.`when`.takeIf {
        phase != CallPhase.RINGING && extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) && it in 1..System.currentTimeMillis()
    }
    return CarCall(sbn.key, sbn.packageName, app, caller,
        extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().take(300), phase, controls,
        connectedAt, extras.getBoolean(Notification.EXTRA_CALL_IS_VIDEO))
}
