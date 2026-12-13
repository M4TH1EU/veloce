package ch.broillet.veloce.calls

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.os.Process
import android.service.notification.StatusBarNotification
import android.telephony.TelephonyManager
import ch.broillet.veloce.R
import ch.broillet.veloce.notifications.CarNotifications
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarCallsTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private fun intent(action: String): PendingIntent = PendingIntent.getBroadcast(context, action.hashCode(),
        Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    @Suppress("DEPRECATION")
    private fun notification(id: Int = 1, configure: Notification.Builder.() -> Unit): StatusBarNotification {
        val notification = Notification.Builder(context, "calls").setSmallIcon(android.R.drawable.ic_dialog_info)
            .setCategory(Notification.CATEGORY_CALL).apply(configure).build()
        return StatusBarNotification("calling.app", "calling.app", id, null, 1000, 0, 0, notification, Process.myUserHandle(), id.toLong())
    }

    private fun incoming(id: Int = 1, localOnly: Boolean = false) = notification(id) {
        setStyle(Notification.CallStyle.forIncomingCall(Person.Builder().setName("Alice").build(), intent("decline/$id"), intent("answer/$id")))
        setLocalOnly(localOnly)
    }

    @Test fun callStyleActionsAreForwardedToTheirAppAndStateOnlyChangesWithNotifications() {
        val calls = CarCalls(context) { fail(it) }
        calls.connect(arrayOf(incoming(localOnly = true)))
        val call = calls.calls.value.single()
        assertEquals("Alice", call.caller)
        assertEquals(CallPhase.RINGING, call.phase)
        val answer = call.controls.single { it.command == CallCommand.ANSWER }
        assertTrue(calls.perform(call.key, answer))
        assertEquals("answer/1", shadowOf(context).broadcastIntents.last().action)
        assertEquals(CallPhase.RINGING, calls.calls.value.single().phase)
        val connectedAt = System.currentTimeMillis() - 65_000
        calls.posted(notification {
            setStyle(Notification.CallStyle.forOngoingCall(Person.Builder().setName("Alice").build(), intent("hangup")))
            setUsesChronometer(true); setWhen(connectedAt); setOngoing(true)
        })
        val ongoing = calls.calls.value.single()
        assertEquals(CallPhase.ONGOING, ongoing.phase)
        assertEquals(connectedAt, ongoing.connectedAt)
        assertFalse(calls.key(android.view.KeyEvent.KEYCODE_CALL))
        assertEquals("answer/1", shadowOf(context).broadcastIntents.last().action)
        assertFalse(calls.perform(call.key, answer))
        assertTrue(calls.perform(ongoing.key, ongoing.controls.single()))
        assertEquals("hangup", shadowOf(context).broadcastIntents.last().action)
        calls.remove(ongoing.key)
        assertTrue(calls.calls.value.isEmpty())
    }

    @Test fun legacyVoipActionsKeepTheirLabelsWithoutGuessingTheirMeaningOrInvokingReplies() {
        val calls = CarCalls(context) { fail(it) }
        calls.posted(notification {
            setContentTitle("Bob"); setContentText("Appel entrant"); setOngoing(true)
            addAction(Notification.Action.Builder(null, "Répondre", intent("legacy/answer")).build())
            addAction(Notification.Action.Builder(null, "Refuser", intent("legacy/decline")).build())
            addAction(Notification.Action.Builder(null, "Reply", intent("reply"))
                .addRemoteInput(android.app.RemoteInput.Builder("reply").setLabel("Reply").build()).build())
        })
        val call = calls.calls.value.single()
        assertEquals(CallPhase.UNKNOWN, call.phase)
        assertEquals(listOf("Répondre", "Refuser"), call.controls.map { it.label })
        assertTrue(call.controls.all { it.command == CallCommand.OTHER })
        assertTrue(calls.perform(call.key, call.controls.first()))
        assertEquals("legacy/answer", shadowOf(context).broadcastIntents.last().action)
    }

    @Test fun canceledAndLockedActionsShowAnErrorWithoutChangingCallState() {
        val calls = CarCalls(context) {}
        calls.posted(incoming())
        val call = calls.calls.value.single()
        val answer = call.controls.single { it.command == CallCommand.ANSWER }
        answer.intent!!.cancel()
        assertFalse(calls.perform(call.key, answer))
        assertEquals(R.string.call_action_failed, calls.error.value)
        calls.dismissError()
        assertNull(calls.error.value)
        calls.posted(notification {
            setOngoing(true)
            addAction(Notification.Action.Builder(null, "Answer", intent("locked")).setAuthenticationRequired(true).build())
        })
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(true)
        val locked = calls.calls.value.single()
        assertFalse(calls.perform(locked.key, locked.controls.single()))
        assertEquals(R.string.call_unlock_required, calls.error.value)
        assertTrue(calls.calls.value.isNotEmpty())
    }

    @Test fun reconnectRestoresCallsAndPrivacyAndRemovalClearTheirActions() {
        val calls = CarCalls(context) { fail(it) }
        calls.connect(arrayOf(incoming(1), incoming(2), notification(3) { setCategory(Notification.CATEGORY_MESSAGE); setContentTitle("Message") }))
        assertEquals(2, calls.calls.value.size)
        calls.posted(notification(1) { setVisibility(Notification.VISIBILITY_SECRET); setStyle(
            Notification.CallStyle.forIncomingCall(Person.Builder().setName("Private").build(), intent("private/decline"), intent("private/answer"))) })
        assertEquals(incoming(2).key, calls.calls.value.single().key)
        calls.disconnect()
        assertTrue(calls.calls.value.isEmpty())
        calls.connect(arrayOf(incoming()))
        val old = calls.calls.value.single()
        calls.remove(old.key)
        assertFalse(calls.perform(old.key, old.controls.first()))
        assertTrue(shadowOf(context).broadcastIntents.isEmpty())
    }

    @Test fun callNotificationsDoNotAlsoAppearAsOrdinaryBanners() {
        val notifications = CarNotifications(context)
        notifications.connect(emptyArray())
        notifications.posted(incoming(), true)
        assertTrue(notifications.notices.value.isEmpty())
        assertNull(notifications.alert.value)
    }

    @Test fun carrierCallsAppearWithoutNotificationAccessAndMonitoringStopsWithTheDisplay() {
        shadowOf(context).grantPermissions(Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS)
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        val calls = CarCalls(context) { fail(it) }
        val observer = calls.observe()
        val manager = context.getSystemService(TelephonyManager::class.java)
        shadowOf(manager).setCallState(TelephonyManager.CALL_STATE_RINGING)
        shadowOf(Looper.getMainLooper()).idle()
        val ringing = calls.calls.value.single()
        assertEquals(CallPhase.RINGING, ringing.phase)
        assertEquals(setOf(CallCommand.ANSWER, CallCommand.DECLINE), ringing.controls.map { it.command }.toSet())
        shadowOf(manager).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        shadowOf(Looper.getMainLooper()).idle()
        val ongoing = calls.calls.value.single()
        assertEquals(CallPhase.ONGOING, ongoing.phase)
        assertNull(ongoing.connectedAt)
        shadowOf(manager).setCallState(TelephonyManager.CALL_STATE_RINGING)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(CallCommand.ANSWER), calls.calls.value.single().controls.map { it.command })
        observer.close()
        shadowOf(manager).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(calls.calls.value.isEmpty())
    }
}
