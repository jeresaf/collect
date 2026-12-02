package org.odk.collect.android.entrymanagement

import android.util.Xml
import com.opencsv.CSVReader
import org.xmlpull.v1.XmlPullParser
import timber.log.Timber
import java.io.File
import java.io.FileReader

/**
 * Builds a short "village · parish" label for a downloaded entry so data collectors can tell
 * which village a rejected record belongs to before opening it.
 *
 * The village answer is stored as a code (the `name` column of the form's `villages.csv`), so
 * the readable label is looked up in that media file. Field names follow the LG Statistics forms.
 */
object EntryLocationReader {

    private val VILLAGE_FIELDS = setOf("villages", "village")
    private const val PARISH_FIELD = "parish_name"
    private const val VILLAGES_CSV = "villages.csv"

    private val labelCache = mutableMapOf<String, Pair<Long, String?>>()
    private val villageNamesCache = mutableMapOf<String, Pair<Long, Map<String, String>>>()

    @JvmStatic
    @Synchronized
    fun describe(entryFilePath: String?, formMediaPath: String?): String? {
        if (entryFilePath == null) {
            return null
        }

        val entryFile = File(entryFilePath)
        if (!entryFile.isFile) {
            return null
        }

        val cacheKey = "$entryFilePath|$formMediaPath"
        labelCache[cacheKey]?.let { (modified, label) ->
            if (modified == entryFile.lastModified()) {
                return label
            }
        }

        val label = try {
            val (villageCode, parish) = readLocation(entryFile)
            val village = villageCode?.let { code -> villageNames(formMediaPath)[code] ?: code }
            listOfNotNull(village, parish).joinToString(" · ").ifEmpty { null }
        } catch (e: Exception) {
            Timber.w(e, "Could not read location of entry %s", entryFilePath)
            null
        }

        labelCache[cacheKey] = entryFile.lastModified() to label
        return label
    }

    private fun readLocation(entryFile: File): Pair<String?, String?> {
        var village: String? = null
        var parish: String? = null

        entryFile.inputStream().use { input ->
            val parser = Xml.newPullParser()
            parser.setInput(input, null)

            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT && (village == null || parish == null)) {
                if (event == XmlPullParser.START_TAG) {
                    val name = parser.name
                    if ((village == null && name in VILLAGE_FIELDS) || (parish == null && name == PARISH_FIELD)) {
                        val value = parser.nextText().trim().ifEmpty { null }
                        if (name == PARISH_FIELD) parish = value else village = value
                    }
                }
                event = parser.next()
            }
        }

        return village to parish
    }

    private fun villageNames(formMediaPath: String?): Map<String, String> {
        val csv = formMediaPath?.let { File(it, VILLAGES_CSV) } ?: return emptyMap()
        if (!csv.isFile) {
            return emptyMap()
        }

        villageNamesCache[csv.path]?.let { (modified, names) ->
            if (modified == csv.lastModified()) {
                return names
            }
        }

        val names = mutableMapOf<String, String>()
        CSVReader(FileReader(csv)).use { reader ->
            val header = reader.readNext()?.map { it.trim() } ?: return emptyMap()
            val nameIndex = header.indexOf("name")
            val labelIndex = header.indexOfFirst { it == "label" || it.startsWith("label::") }
            if (nameIndex < 0 || labelIndex < 0) {
                return emptyMap()
            }

            reader.forEach { row ->
                if (row.size > maxOf(nameIndex, labelIndex)) {
                    names[row[nameIndex].trim()] = row[labelIndex].trim()
                }
            }
        }

        villageNamesCache[csv.path] = csv.lastModified() to names
        return names
    }
}
