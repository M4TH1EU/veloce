package ch.broillet.veloce.media

import android.app.NotificationManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import ch.broillet.veloce.VeloceApplication

class MediaAccessService : NotificationListenerService() {
    private val app get() = application as VeloceApplication

    override fun onListenerConnected() {
        app.media.connect()
        try {
            val notices = activeNotifications ?: emptyArray()
            app.notifications.connect(notices)
            app.carCalls.connect(notices)
        } catch (_: SecurityException) { app.notifications.disconnect(); app.carCalls.disconnect() }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap) {
        val ranking = Ranking()
        val alert = rankingMap.getRanking(sbn.key, ranking) && ranking.importance >= NotificationManager.IMPORTANCE_DEFAULT &&
            ranking.matchesInterruptionFilter()
        app.notifications.posted(sbn, alert)
        app.carCalls.posted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        app.notifications.remove(sbn.key)
        app.carCalls.remove(sbn.key)
    }

    override fun onListenerDisconnected() {
        app.media.disconnect()
        app.notifications.disconnect()
        app.carCalls.disconnect()
    }

    override fun onDestroy() {
        app.media.disconnect()
        app.notifications.disconnect()
        app.carCalls.disconnect()
        super.onDestroy()
    }
}
