package org.odk.collect.android.entrymanagement

import android.util.Xml
import org.odk.collect.forms.entries.EntriesRepository
import org.odk.collect.forms.entries.Entry
import org.odk.collect.forms.instances.Instance
import org.xmlpull.v1.XmlPullParser
import timber.log.Timber
import java.io.File

/**
 * Finalizing a correction marks its downloaded entry complete, which hides it from "Entries with
 * issues". If that correction is deleted before it is sent, the entry must be listed again or the
 * record could never be corrected. A correction keeps the record's `meta/instanceID`, which is the
 * entry's instance ID, so that is how the two are matched.
 */
class EntryCorrectionReopener(private val entriesRepository: EntriesRepository) {

    fun reopenEntryFor(instance: Instance) {
        if (instance.status == Instance.STATUS_SUBMITTED) {
            return
        }

        val instanceId = readInstanceId(File(instance.instanceFilePath)) ?: return
        entriesRepository.getAllByInstanceId(instanceId)
            .filter { !it.isDeleted && it.status == Entry.STATUS_COMPLETE }
            .forEach { entriesRepository.save(Entry.Builder(it).status(Entry.STATUS_INCOMPLETE).build()) }
    }

    private fun readInstanceId(file: File): String? {
        if (!file.isFile) {
            return null
        }

        return try {
            file.inputStream().use { input ->
                val parser = Xml.newPullParser()
                parser.setInput(input, null)
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG && parser.name == "instanceID") {
                        return parser.nextText().trim().ifEmpty { null }
                    }
                    event = parser.next()
                }
                null
            }
        } catch (e: Exception) {
            Timber.w(e, "Could not read instanceID from %s", file)
            null
        }
    }
}
