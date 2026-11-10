package ch.broillet.veloce.notifications

import android.app.Application
import android.app.Notification
import android.os.Process
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarNotificationsTest {
    @Suppress("DEPRECATION")
    private fun notice(id: Int, text: String = "Hello", configure: Notification.Builder.() -> Unit = {}): StatusBarNotification {
        val context = RuntimeEnvironment.getApplication()
        val notification = Notification.Builder(context, "messages").setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Alice").setContentText(text).apply(configure).build()
        return StatusBarNotification("chat.app", "chat.app", id, null, 1000, 0, 0, notification, Process.myUserHandle(), id.toLong())
    }

    @Test fun privateNotificationsNeverAppearAndAccessLossClearsStoredContents() {
        val context = RuntimeEnvironment.getApplication()
        val store = CarNotifications(context)
        store.connect(arrayOf(
            notice(1) { setOngoing(true) },
            notice(2) { setVisibility(Notification.VISIBILITY_SECRET) },
            notice(3) { setGroup("chat"); setGroupSummary(true) },
            notice(4) { setLocalOnly(true) },
            notice(5) { extras.putParcelable(Notification.EXTRA_MEDIA_SESSION, android.os.Bundle()) },
            notice(6),
        ))
        assertEquals("Hello", store.notices.value.single().text)
        assertNull(store.alert.value)
        store.posted(notice(7), true)
        assertNotNull(store.alert.value)
        store.posted(notice(7) { setVisibility(Notification.VISIBILITY_SECRET) }, true)
        assertNull(store.alert.value)
        assertEquals(notice(6).key, store.notices.value.single().key)
        store.disconnect()
        assertFalse(store.connected.value)
        assertTrue(store.notices.value.isEmpty())
        assertNull(store.alert.value)
    }

    @Test fun burstsAndUpdatedConversationsAreDisplayedInOrderWithoutRestartingTheCurrentBanner() {
        val store = CarNotifications(RuntimeEnvironment.getApplication())
        store.connect(emptyArray())
        store.posted(notice(1, "First") { setCategory(Notification.CATEGORY_MESSAGE); setOnlyAlertOnce(true) }, true)
        val first = store.alert.value!!
        store.posted(notice(1, "Second") { setCategory(Notification.CATEGORY_MESSAGE); setOnlyAlertOnce(true) }, true)
        store.posted(notice(2, "Third"), true)
        store.posted(notice(2, "Third"), true)
        assertEquals(first, store.alert.value)
        SystemClock.sleep(7_000)
        store.dismissAlert(first.sequence)
        val second = store.alert.value!!
        assertEquals("Second", second.notice.text)
        assertEquals(SystemClock.elapsedRealtime(), second.createdAt)
        store.dismissAlert(first.sequence)
        assertEquals(second, store.alert.value)
        store.dismissAlert(second.sequence)
        assertEquals("Third", store.alert.value!!.notice.text)
        store.dismissAlert(store.alert.value!!.sequence)
        assertNull(store.alert.value)
    }

    @Test fun removedAndStaleNotificationsDoNotReturnFromTheQueue() {
        val store = CarNotifications(RuntimeEnvironment.getApplication())
        store.connect(emptyArray())
        store.posted(notice(1), true)
        store.posted(notice(2), true)
        store.posted(notice(3), true)
        store.remove(notice(2).key)
        store.remove(notice(1).key)
        assertEquals(notice(3).key, store.alert.value!!.notice.key)
        store.posted(notice(4), true)
        SystemClock.sleep(61_000)
        store.dismissAlert(store.alert.value!!.sequence)
        assertNull(store.alert.value)
        assertEquals(setOf(notice(3).key, notice(4).key), store.notices.value.map { it.key }.toSet())
    }
}
