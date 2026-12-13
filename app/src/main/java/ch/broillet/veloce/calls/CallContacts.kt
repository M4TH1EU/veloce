package ch.broillet.veloce.calls

import android.content.Context
import android.icu.text.AlphabeticIndex
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telephony.PhoneNumberUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.util.Locale

data class CallContact(val id: Long, val name: String, val number: String, val label: String, val favorite: Boolean)
data class ContactSection(val letter: String, val contacts: List<CallContact>)
data class ContactBook(val letters: List<String>, val sections: List<ContactSection>)

internal suspend fun loadCallContacts(context: Context, locale: Locale): ContactBook = withContext(Dispatchers.IO) {
    val index = AlphabeticIndex<CallContact>(locale).addLabels(Locale.ENGLISH)
        .setUnderflowLabel("#").setInflowLabel("#").setOverflowLabel("#")
    val columns = arrayOf(Phone._ID, Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.STARRED)
    val seen = mutableSetOf<Pair<Long, String>>()
    context.contentResolver.query(Phone.CONTENT_URI, columns, null, null, "${Phone.SORT_KEY_PRIMARY} ASC")?.use { cursor ->
        while (cursor.moveToNext()) {
            coroutineContext.ensureActive()
            val number = cursor.getString(3).orEmpty()
            if (number.isBlank() || !seen.add(cursor.getLong(1) to PhoneNumberUtils.stripSeparators(number))) continue
            val name = cursor.getString(2).orEmpty().ifBlank { number }
            index.addRecord(name, CallContact(cursor.getLong(0), name, number,
                Phone.getTypeLabel(context.resources, cursor.getInt(4), cursor.getString(5)).toString(), cursor.getInt(6) != 0))
        }
    }
    coroutineContext.ensureActive()
    val sections = index.filter { it.size() > 0 }.groupBy { it.label }.map { (letter, buckets) ->
        ContactSection(letter, buckets.flatMap { bucket -> bucket.map { it.data } })
    }
    ContactBook(index.bucketLabels.distinct(), sections)
}
