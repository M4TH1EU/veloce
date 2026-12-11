package ch.broillet.veloce.calls

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.OutcomeReceiver
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.telecom.InCallService
import ch.broillet.veloce.R
import ch.broillet.veloce.VeloceApplication
import androidx.annotation.RequiresApi

class VeloceInCallService : InCallService() {
    private val phone get() = (application as VeloceApplication).calls
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var endpoints = emptyList<CallEndpoint>()
    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) = phone.publish()
        override fun onDetailsChanged(call: Call, details: Call.Details) = phone.publish()
    }

    override fun onCreate() {
        super.onCreate()
        phone.service = this
        notifications.createNotificationChannels(listOf(
            NotificationChannel("incoming_call", getString(R.string.incoming_call), NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) },
            NotificationChannel("active_call", getString(R.string.call_in_progress), NotificationManager.IMPORTANCE_LOW)))
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        call.registerCallback(callback)
        phone.add(call)
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(callback)
        phone.remove(call)
        super.onCallRemoved(call)
    }

    override fun onMuteStateChanged(isMuted: Boolean) { phone.muted.value = isMuted }
    @RequiresApi(34)
    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) { phone.bluetooth.value = callEndpoint.endpointType == CallEndpoint.TYPE_BLUETOOTH }
    @RequiresApi(34)
    override fun onAvailableCallEndpointsChanged(availableEndpoints: MutableList<CallEndpoint>) {
        endpoints = availableEndpoints.toList()
        phone.hasBluetooth.value = endpoints.any { it.endpointType == CallEndpoint.TYPE_BLUETOOTH }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        if (Build.VERSION.SDK_INT >= 34) return
        phone.muted.value = audioState.isMuted
        phone.bluetooth.value = audioState.route == CallAudioState.ROUTE_BLUETOOTH
        phone.hasBluetooth.value = audioState.supportedRouteMask and CallAudioState.ROUTE_BLUETOOTH != 0
    }

    @Suppress("DEPRECATION")
    internal fun selectBluetooth(bluetooth: Boolean) {
        if (Build.VERSION.SDK_INT >= 34) selectRoute(if (bluetooth) CallEndpoint.TYPE_BLUETOOTH else CallEndpoint.TYPE_EARPIECE)
        else setAudioRoute(if (bluetooth) CallAudioState.ROUTE_BLUETOOTH else CallAudioState.ROUTE_WIRED_OR_EARPIECE)
    }

    @RequiresApi(34)
    private fun selectRoute(type: Int) {
        val endpoint = endpoints.firstOrNull { it.endpointType == type } ?: return
        requestCallEndpointChange(endpoint, mainExecutor, object : OutcomeReceiver<Void?, CallEndpointException> {
            override fun onResult(result: Void?) = Unit
            override fun onError(error: CallEndpointException) = Unit
        })
    }

    @SuppressLint("MissingPermission")
    internal fun updateNotification(call: CallView?) {
        if (call == null) { notifications.cancel(71); return }
        fun action(which: String) = PendingIntent.getBroadcast(this, call.id,
            Intent(this, CallActionReceiver::class.java).setAction(which).putExtra("id", call.id), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 71, Intent(this, DialerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val person = Person.Builder().setName(call.name ?: call.number ?: getString(R.string.unknown_caller)).build()
        val style = if (call.ringing) Notification.CallStyle.forIncomingCall(person, action("end"), action("answer"))
            else Notification.CallStyle.forOngoingCall(person, action("end"))
        val builder = Notification.Builder(this, if (call.ringing) "incoming_call" else "active_call")
            .setSmallIcon(R.drawable.ic_veloce_mark).setContentIntent(open).setStyle(style)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(true).setOnlyAlertOnce(!call.ringing)
        if (call.ringing) builder.setFullScreenIntent(open, true)
        runCatching { notifications.notify(71, builder.build()) }
    }

    override fun onDestroy() {
        calls.toList().forEach { it.unregisterCallback(callback); phone.remove(it) }
        phone.service = null
        notifications.cancel(71)
        super.onDestroy()
    }
}

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val phone = (context.applicationContext as VeloceApplication).calls
        val id = intent.getIntExtra("id", -1)
        when (intent.action) {
            "answer" -> phone.answer(id)
            "end" -> phone.end(id)
        }
    }
}
