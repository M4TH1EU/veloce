package ch.broillet.veloce.calls

import android.annotation.SuppressLint
import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import java.io.Closeable

internal data class CarrierState(val ringing: Boolean = false, val offHook: Boolean = false, val canReject: Boolean = false)

@SuppressLint("MissingPermission")
internal class CarrierCallMonitor(private val context: Context, private val changed: (CarrierState) -> Unit,
    private val log: (String) -> Unit) : Closeable {
    private val subscriptions = context.getSystemService(SubscriptionManager::class.java)
    private val watchers = mutableMapOf<Int, Pair<TelephonyManager, Watcher>>()
    private var closed = false
    private val listener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
        override fun onSubscriptionsChanged() = refresh()
    }

    private inner class Watcher : TelephonyCallback(), TelephonyCallback.CallStateListener {
        var state = TelephonyManager.CALL_STATE_IDLE
        var callWaiting = false
        override fun onCallStateChanged(state: Int) {
            if (closed) return
            callWaiting = state == TelephonyManager.CALL_STATE_RINGING && (callWaiting || this.state == TelephonyManager.CALL_STATE_OFFHOOK)
            this.state = state
            publish()
        }
    }

    init {
        subscriptions?.addOnSubscriptionsChangedListener(context.mainExecutor, listener)
        refresh()
    }

    private fun refresh() {
        if (closed) return
        try {
            val ids = subscriptions?.activeSubscriptionInfoList.orEmpty().map { it.subscriptionId }
                .ifEmpty { listOf(SubscriptionManager.DEFAULT_SUBSCRIPTION_ID) }.toSet()
            watchers.keys.toList().filterNot { it in ids }.forEach { id ->
                watchers.remove(id)?.let { (manager, watcher) -> manager.unregisterTelephonyCallback(watcher) }
            }
            ids.filterNot { it in watchers }.forEach { id ->
                val base = context.getSystemService(TelephonyManager::class.java) ?: return@forEach
                val manager = if (id == SubscriptionManager.DEFAULT_SUBSCRIPTION_ID) base else base.createForSubscriptionId(id)
                val watcher = Watcher()
                watchers[id] = manager to watcher
                try { manager.registerTelephonyCallback(context.mainExecutor, watcher) }
                catch (error: RuntimeException) { watchers.remove(id); throw error }
            }
            publish()
        } catch (error: RuntimeException) { log("Call state monitoring unavailable: ${error.javaClass.simpleName}") }
    }

    private fun publish() {
        val states = watchers.values.map { it.second }
        val ringing = states.any { it.state == TelephonyManager.CALL_STATE_RINGING }
        val offHook = states.any { it.state == TelephonyManager.CALL_STATE_OFFHOOK || it.callWaiting }
        changed(CarrierState(ringing, offHook, ringing && !offHook))
    }

    override fun close() {
        closed = true
        runCatching { subscriptions?.removeOnSubscriptionsChangedListener(listener) }
        watchers.values.forEach { (manager, watcher) -> runCatching { manager.unregisterTelephonyCallback(watcher) } }
        watchers.clear()
    }
}
