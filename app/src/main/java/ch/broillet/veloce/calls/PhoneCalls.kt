package ch.broillet.veloce.calls

import android.Manifest
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telecom.Call
import android.telecom.CallEndpoint
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class CallView(val id: Int, val name: String?, val number: String?, val state: Int, val connectedAt: Long, val canMute: Boolean) {
    val ringing: Boolean get() = state == Call.STATE_RINGING
}

internal data class DialEntry(val number: String, val name: String?, val missed: Boolean = false)

internal class PhoneCalls(private val context: Context) {
    private val telecom = context.getSystemService(TelecomManager::class.java)
    private val roles = context.getSystemService(RoleManager::class.java)
    private val saved = context.getSharedPreferences("dialer", Context.MODE_PRIVATE)
    private val current = MutableStateFlow<List<CallView>>(emptyList())
    val active = current.asStateFlow()
    val muted = MutableStateFlow(false)
    val bluetooth = MutableStateFlow(false)
    val hasBluetooth = MutableStateFlow(false)
    val favorites = MutableStateFlow(saved.getStringSet("favorites", emptySet()).orEmpty().toSet())
    private val calls = linkedMapOf<Call, Int>()
    private var nextId = 0
    var service: VeloceInCallService? = null
    val hasRole: Boolean get() = roles.isRoleAvailable(RoleManager.ROLE_DIALER) && roles.isRoleHeld(RoleManager.ROLE_DIALER)
    val canRequestRole: Boolean get() = roles.isRoleAvailable(RoleManager.ROLE_DIALER)
    fun roleIntent() = roles.createRequestRoleIntent(RoleManager.ROLE_DIALER)

    fun allowed(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun dial(number: String): Boolean {
        val address = number.filter { it.isDigit() || it in "+*#" }.take(64)
        if (!hasRole || !allowed(Manifest.permission.CALL_PHONE) || address.isEmpty()) return false
        return runCatching { telecom.placeCall(Uri.fromParts("tel", address, null), Bundle()); true }.getOrDefault(false)
    }

    fun add(call: Call) { calls[call] = ++nextId; publish() }
    fun remove(call: Call) { calls.remove(call); publish() }
    fun publish() {
        current.value = calls.mapNotNull { (call, id) ->
            val details = call.details
            if (details.state in setOf(Call.STATE_DISCONNECTED, Call.STATE_DISCONNECTING)) null
            else CallView(id, details.contactDisplayName ?: details.callerDisplayName,
                details.handle?.takeIf { it.scheme == "tel" }?.schemeSpecificPart, details.state,
                details.connectTimeMillis, details.can(Call.Details.CAPABILITY_MUTE))
        }.sortedBy { if (it.ringing) 0 else if (it.state == Call.STATE_ACTIVE) 1 else 2 }
        service?.updateNotification(current.value.firstOrNull())
    }

    fun answer(id: Int? = current.value.firstOrNull { it.ringing }?.id): Boolean = withCall(id) { call ->
        if (call.details.state != Call.STATE_RINGING) return false
        call.answer(VideoProfile.STATE_AUDIO_ONLY)
    }

    fun end(id: Int? = current.value.firstOrNull()?.id) = withCall(id) { call ->
        if (call.details.state == Call.STATE_RINGING) call.reject(false, null) else call.disconnect()
    }

    fun tone(id: Int, digit: Char): Boolean = withCall(id) { call ->
        if (call.details.state != Call.STATE_ACTIVE) return false
        call.playDtmfTone(digit)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ call.stopDtmfTone() }, 140)
    }

    fun toggleMute() { service?.setMuted(!muted.value) }
    fun toggleBluetooth() { service?.selectBluetooth(!bluetooth.value) }

    private inline fun withCall(id: Int?, action: (Call) -> Unit): Boolean {
        val call = calls.entries.firstOrNull { it.value == id }?.key ?: return false
        return runCatching { action(call); true }.getOrDefault(false)
    }

    fun favorite(number: String) {
        val next = if (number in favorites.value) favorites.value - number else favorites.value + number
        saved.edit { putStringSet("favorites", next) }
        favorites.value = next
    }

    fun entries(contacts: Boolean, filter: String = ""): List<DialEntry> {
        val permission = if (contacts) Manifest.permission.READ_CONTACTS else Manifest.permission.READ_CALL_LOG
        if (!allowed(permission)) return emptyList()
        val uri = if (contacts && filter.isNotBlank()) Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(filter))
            else if (contacts) Phone.CONTENT_URI else CallLog.Calls.CONTENT_URI
        val columns = if (contacts) arrayOf(Phone.NUMBER, Phone.DISPLAY_NAME) else
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE)
        val sort = if (contacts) "${Phone.DISPLAY_NAME} COLLATE LOCALIZED ASC" else CallLog.Calls.DEFAULT_SORT_ORDER
        return runCatching {
            context.contentResolver.query(uri, columns, null, null, sort)?.use { cursor ->
                buildList {
                    while (size < 150 && cursor.moveToNext()) {
                        val number = cursor.getString(0)?.takeIf { it.any(Char::isDigit) } ?: continue
                        add(DialEntry(number, cursor.getString(1), !contacts && cursor.getInt(2) == CallLog.Calls.MISSED_TYPE))
                    }
                }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }
}
