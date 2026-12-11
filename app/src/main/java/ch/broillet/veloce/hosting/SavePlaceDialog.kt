package ch.broillet.veloce.hosting

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import ch.broillet.veloce.R

@Composable
internal fun SavePlaceDialog(title: String, latitude: Double, longitude: Double, places: SavedPlaces, dismiss: () -> Unit) {
    var name by remember { mutableStateOf(title) }
    var slot by remember { mutableStateOf(PlaceSlot.CUSTOM) }
    ch.broillet.veloce.ui.CarOverlay(dismiss) {
      Surface(Modifier.padding(16.dp).widthIn(max = 460.dp).fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.save_place), style = MaterialTheme.typography.titleLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PlaceSlot.entries.forEach { type ->
                    FilterChip(selected = slot == type, onClick = { slot = type }, label = { Text(stringResource(type.label())) })
                }
            }
            if (slot == PlaceSlot.CUSTOM) {
                val keyboard = ch.broillet.veloce.ui.LocalCarKeyboard.current
                val hint = stringResource(R.string.place_name)
                FilledTonalButton(onClick = {
                    keyboard(ch.broillet.veloce.ui.CarKeyboardRequest(name, hint, { name = it.take(100) }, { name = it.take(100) }, R.string.done))
                }) { Text(name.ifBlank { hint }) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) }
                TextButton(onClick = { places.save(name, latitude, longitude, slot); dismiss() }) { Text(stringResource(R.string.apply)) }
            }
        }
      }
    }
}

internal fun PlaceSlot.label() = when (this) {
    PlaceSlot.HOME -> R.string.home
    PlaceSlot.WORK -> R.string.place_work
    PlaceSlot.CUSTOM -> R.string.place_custom
}
