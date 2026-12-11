package ch.broillet.veloce.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.broillet.veloce.R
import ch.broillet.veloce.VeloceApplication
import ch.broillet.veloce.calls.CarCalls

@Composable
internal fun PhoneCallsSettings() {
    val context = LocalContext.current
    val calls = (context.applicationContext as VeloceApplication).calls
    val phone by calls.phoneAccess.collectAsStateWithLifecycle()
    val contacts by calls.contactsAccess.collectAsStateWithLifecycle()
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { calls.refreshPermissions() }
    val openPermissions = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
    val enable = {
        if (phone && contacts) openPermissions()
        else request.launch(CarCalls.PHONE_PERMISSIONS + Manifest.permission.READ_CONTACTS)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { calls.refreshPermissions() }
    PhonePanel {
        SettingsRow(stringResource(R.string.phone_calls), stringResource(R.string.phone_calls_detail), CarSymbol.Phone,
            onClick = enable, trailing = {
                TextButton(onClick = enable) {
                    Text(stringResource(if (phone && contacts) R.string.manage_access else R.string.enable_access))
                }
            })
        PanelDivider()
        SettingsRow(stringResource(R.string.app_permissions), stringResource(R.string.call_permission_status,
            stringResource(if (phone) R.string.access_granted else R.string.access_missing),
            stringResource(if (contacts) R.string.access_granted else R.string.access_missing)),
            onClick = openPermissions)
    }
}
