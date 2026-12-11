package ch.broillet.veloce.hosting

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal enum class PlaceSlot { HOME, WORK, CUSTOM }
internal data class SavedPlace(val id: String, val label: String, val latitude: Double, val longitude: Double, val slot: PlaceSlot)

internal class SavedPlaces(context: Context) {
    private val preferences = context.getSharedPreferences("saved_places", Context.MODE_PRIVATE)
    private val saved = MutableStateFlow(read())
    val state = saved.asStateFlow()

    @Synchronized fun save(label: String, latitude: Double, longitude: Double, slot: PlaceSlot) {
        if (!latitude.isFinite() || !longitude.isFinite() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return
        val previous = saved.value.filterNot { it.slot == slot && slot != PlaceSlot.CUSTOM }
        if (previous.size >= 100) return
        set(previous + SavedPlace(UUID.randomUUID().toString(), label.trim().take(100), latitude, longitude, slot))
    }

    @Synchronized fun remove(id: String) = set(saved.value.filterNot { it.id == id })

    private fun read(): List<SavedPlace> = runCatching {
        val array = JSONArray(preferences.getString("entries", "[]"))
        (0 until minOf(array.length(), 100)).mapNotNull { i ->
            runCatching {
                val obj = array.getJSONObject(i)
                SavedPlace(obj.getString("id"), obj.getString("label"), obj.getDouble("lat"), obj.getDouble("lon"), PlaceSlot.valueOf(obj.getString("slot")))
            }.getOrNull()
        }
    }.getOrDefault(emptyList())

    private fun set(value: List<SavedPlace>) {
        val array = JSONArray()
        value.forEach {
            array.put(JSONObject().put("id", it.id).put("label", it.label).put("lat", it.latitude).put("lon", it.longitude).put("slot", it.slot.name))
        }
        preferences.edit { putString("entries", array.toString()) }
        saved.value = value
    }
}
