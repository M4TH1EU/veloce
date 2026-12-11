package ch.broillet.veloce.overview

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Instances
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

internal data class CalendarEntry(val title: String, val at: Long, val allDay: Boolean)

internal suspend fun calendarToday(context: Context, day: LocalDate): List<CalendarEntry>? = withContext(Dispatchers.IO) {
    if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return@withContext null
    val zone = ZoneId.systemDefault()
    val begin = day.atStartOfDay(zone).toInstant().toEpochMilli()
    val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val uri = Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, begin); ContentUris.appendId(it, end - 1) }.build()
    runCatching {
        context.contentResolver.query(uri, arrayOf(Instances.TITLE, Instances.BEGIN, Instances.ALL_DAY),
            "${Instances.VISIBLE}=1", null, "${Instances.BEGIN} ASC")?.use { cursor ->
            buildList {
                while (size < 30 && cursor.moveToNext()) {
                    val name = cursor.getString(0)?.takeIf(String::isNotBlank) ?: continue
                    add(CalendarEntry(name.take(160), cursor.getLong(1), cursor.getInt(2) == 1))
                }
            }
        }.orEmpty()
    }.getOrNull()
}
