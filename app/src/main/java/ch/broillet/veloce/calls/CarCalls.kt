package ch.broillet.veloce.calls

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.telecom.Call
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.telephony.PhoneNumberUtils
import android.view.KeyEvent
import ch.broillet.veloce.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.Closeable

internal class CarCalls(private val context: Context, internal val phone: PhoneCalls? = null, private val log: (String) -> Unit) {
    private val current = MutableStateFlow<List<CarCall>>(emptyList())
    val calls = current.asStateFlow()
    private val failure = MutableStateFlow<Int?>(null)
    val error = failure.asStateFlow()
    private val access = MutableStateFlow(false)
    val phoneAccess = access.asStateFlow()
    private val contacts = MutableStateFlow(false)
    val contactsAccess = contacts.asStateFlow()
    private val history = MutableStateFlow(false)
    val historyAccess = history.asStateFlow()
    private val role = MutableStateFlow(false)
    val dialerRole = role.asStateFlow()
    private val notifications = linkedMapOf<String, CarCall>()
    private val telecom get() = context.getSystemService(TelecomManager::class.java)
    private var monitor: CarrierCallMonitor? = null
    private var carrier = CarrierState()
    private var observers = 0
    private var telecomObserver: Job? = null
    private var dialers = emptySet<String>()

    fun observe(): Closeable {
        observers++
        if (observers == 1 && phone != null) {
            telecomObserver = CoroutineScope(Dispatchers.Main.immediate).launch { phone.active.collect { publish() } }
        }
        refreshPermissions()
        var closed = false
        return Closeable {
            if (!closed) {
                closed = true
                if (--observers == 0) {
                    telecomObserver?.cancel()
                    telecomObserver = null
                    stopMonitoring()
                    publish()
                }
            }
        }
    }

    fun refreshPermissions() {
        access.value = PHONE_PERMISSIONS.all(::granted)
        contacts.value = granted(Manifest.permission.READ_CONTACTS)
        role.value = phone?.hasRole == true
        history.value = role.value && granted(Manifest.permission.READ_CALL_LOG)
        dialers = runCatching { telecom?.let { setOfNotNull(it.defaultDialerPackage, it.systemDialerPackage) }.orEmpty() }.getOrDefault(emptySet())
        if (role.value || !granted(Manifest.permission.READ_PHONE_STATE)) {
            stopMonitoring()
        } else if (observers > 0 && monitor == null && context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) {
            try { monitor = CarrierCallMonitor(context, { carrier = it; publish() }, log) }
            catch (error: RuntimeException) { log("Call state monitoring unavailable: ${error.javaClass.simpleName}") }
        }
        publish()
    }

    private fun stopMonitoring() {
        monitor?.close()
        monitor = null
        carrier = CarrierState()
    }

    fun connect(notices: Array<StatusBarNotification>) {
        notifications.clear()
        notices.forEach { sbn -> read(sbn)?.let { notifications[it.key] = it } }
        publish()
    }

    fun posted(sbn: StatusBarNotification) {
        val call = read(sbn)
        if (call == null) notifications.remove(sbn.key) else notifications[sbn.key] = call
        publish()
    }

    fun remove(key: String) { notifications.remove(key); publish() }
    fun disconnect() { notifications.clear(); publish() }
    fun dismissError() { failure.value = null }

    fun key(code: Int): Boolean {
        val call = current.value.firstOrNull() ?: return false
        val command = when (code) {
            KeyEvent.KEYCODE_CALL -> if (call.phase == CallPhase.RINGING) CallCommand.ANSWER else return false
            KeyEvent.KEYCODE_ENDCALL -> if (call.phase == CallPhase.RINGING) CallCommand.DECLINE else CallCommand.END
            KeyEvent.KEYCODE_HEADSETHOOK -> if (call.phase == CallPhase.RINGING) CallCommand.ANSWER else CallCommand.END
            else -> return false
        }
        val control = call.controls.firstOrNull { it.command == command } ?: return false
        return perform(call.key, control)
    }

    private fun read(sbn: StatusBarNotification): CarCall? = try { readCallNotification(context, sbn) }
    catch (error: RuntimeException) { log("Could not read call notification: ${error.javaClass.simpleName}"); null }

    private fun publish() {
        val native = phone?.active?.value.orEmpty()
        val calls = native.mapTo(mutableListOf()) { call ->
            val controls = if (call.ringing) listOf(CallControl(CallCommand.ANSWER), CallControl(CallCommand.DECLINE))
                else listOf(CallControl(CallCommand.END))
            CarCall("telecom/${call.id}", context.packageName, "", call.name ?: call.number.orEmpty(), "",
                if (call.ringing) CallPhase.RINGING else CallPhase.ONGOING, controls,
                call.connectedAt.takeIf { it > 0 && call.state != Call.STATE_DIALING }, telecomCall = call)
        }
        calls += notifications.values.filter { native.isEmpty() || it.packageName !in dialers }
        if (native.isEmpty() && (carrier.ringing || carrier.offHook) && calls.none { it.packageName in dialers }) {
            val controls = if (!granted(Manifest.permission.ANSWER_PHONE_CALLS)) emptyList() else buildList {
                if (carrier.ringing) {
                    if (carrier.canReject) add(CallControl(CallCommand.DECLINE))
                    add(CallControl(CallCommand.ANSWER))
                } else add(CallControl(CallCommand.END))
            }
            calls.add(CarCall(CARRIER_KEY, "", "", "", "",
                if (carrier.ringing) CallPhase.RINGING else CallPhase.ONGOING, controls))
        }
        current.value = calls.sortedBy { if (it.phase == CallPhase.RINGING) 0 else 1 }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun perform(key: String, control: CallControl): Boolean {
        val call = current.value.firstOrNull { it.key == key } ?: return false
        if (control !in call.controls) return false
        return try {
            if (control.authenticationRequired && context.getSystemService(KeyguardManager::class.java).isDeviceLocked) {
                failure.value = R.string.call_unlock_required
                return false
            }
            val telecomCall = call.telecomCall
            if (control.intent != null) control.intent.send()
            else if (telecomCall != null) {
                val handled = when (control.command) {
                    CallCommand.ANSWER -> phone?.answer(telecomCall.id)
                    CallCommand.DECLINE, CallCommand.END -> phone?.end(telecomCall.id)
                    CallCommand.OTHER -> false
                }
                if (handled != true) return failed()
            } else {
                if (key != CARRIER_KEY || !granted(Manifest.permission.ANSWER_PHONE_CALLS)) return failed()
                val manager = telecom ?: return failed()
                when (control.command) {
                    CallCommand.ANSWER -> manager.acceptRingingCall(VideoProfile.STATE_AUDIO_ONLY)
                    CallCommand.DECLINE, CallCommand.END -> if (!manager.endCall()) return failed()
                    CallCommand.OTHER -> return false
                }
            }
            failure.value = null
            true
        } catch (error: Exception) {
            log("Call control failed: ${error.javaClass.simpleName}")
            failed()
        }
    }

    @SuppressLint("MissingPermission")
    fun dial(number: String): Boolean {
        if (!granted(Manifest.permission.CALL_PHONE)) {
            failure.value = R.string.call_permissions_needed
            return false
        }
        if (number.length > 100) return failed()
        val cleaned = PhoneNumberUtils.stripSeparators(PhoneNumberUtils.convertKeypadLettersToDigits(number)).orEmpty()
        if (cleaned.none { it.isDigit() || it == '*' || it == '#' } || cleaned.any { it !in "+0123456789*#,;" }) return failed()
        return try {
            val manager = telecom ?: return failed()
            manager.placeCall(Uri.fromParts("tel", cleaned, null), Bundle())
            failure.value = null
            true
        } catch (error: RuntimeException) {
            log("Could not place call: ${error.javaClass.simpleName}")
            failed()
        }
    }

    private fun failed(): Boolean { failure.value = R.string.call_action_failed; return false }
    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        internal const val CARRIER_KEY = "carrier"
        val PHONE_PERMISSIONS = arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS)
    }
}
