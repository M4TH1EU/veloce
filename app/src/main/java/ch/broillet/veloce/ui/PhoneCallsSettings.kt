package ch.broillet.veloce.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.R
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.calls.CarCalls

@Composable
internal fun PhoneCallsSettings() {
    val context = LocalContext.current
    val calls = (context.applicationContext as VeloceApplication).carCalls
    val phone by calls.phoneAccess.collectAsStateWithLifecycle()
    val contacts by calls.contactsAccess.collectAsStateWithLifecycle()
    val hasRole by calls.dialerRole.collectAsStateWithLifecycle()
    val history by calls.historyAccess.collectAsStateWithLifecycle()
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { calls.refreshPermissions() }
    val openPermissions = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
    val accessGranted = phone && contacts
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { calls.refreshPermissions() }
    Text(stringResource(R.string.phone_calls_detail), Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    SettingsRow(stringResource(if (accessGranted) R.string.manage_access else R.string.enable_access),
        stringResource(R.string.call_permission_status,
            stringResource(if (phone) R.string.access_granted else R.string.access_missing),
            stringResource(if (contacts) R.string.access_granted else R.string.access_missing)),
        onClick = {
            if (accessGranted) openPermissions()
            else request.launch(CarCalls.PHONE_PERMISSIONS + Manifest.permission.READ_CONTACTS)
        })
    if (!accessGranted) {
        PanelDivider()
        SettingsRow(stringResource(R.string.app_permissions), stringResource(R.string.settings_android_permissions_detail),
            onClick = openPermissions)
    }
    if (hasRole && !history) {
        PanelDivider()
        SettingsRow(stringResource(R.string.settings_call_history_access), stringResource(R.string.settings_call_history_detail),
            onClick = { request.launch(arrayOf(Manifest.permission.READ_CALL_LOG)) })
    }
}
