package org.odk.collect.android.entrymanagement

import org.odk.collect.forms.Form
import org.odk.collect.forms.FormsRepository

/**
 * Picks the blank form that a downloaded entry should be opened and saved with.
 *
 * Entries returned for correction often reference a form version that is no longer on the
 * device, so this falls back to the newest form with the same form ID. It also tries legacy IDs
 * that differ only by spaces/underscores, and IDs published with a date suffix
 * (e.g. `Community_statistics_module_20_02_2026` -> `Community_statistics_module`), since later
 * versions of a form keep the same field names. Opening and saving must use the same lookup so
 * the saved instance records the form version that was actually used to fill it.
 */
object EntryFormResolver {

    private val DATE_SUFFIX = Regex("_\\d{1,2}_\\d{1,2}_\\d{4}$")

    @JvmStatic
    fun resolve(formsRepository: FormsRepository, formId: String?, formVersion: String?): Form? {
        if (formId.isNullOrEmpty()) {
            return null
        }

        formsRepository.getLatestByFormIdAndVersion(formId, formVersion)?.let { return it }

        return candidateFormIds(formId)
            .firstNotNullOfOrNull { formsRepository.getLatestByFormId(it) }
    }

    private fun candidateFormIds(formId: String): List<String> {
        val ids = listOf(formId, formId.replace(DATE_SUFFIX, ""))
        return ids
            .flatMap { listOf(it, it.replace(" ", "_"), it.replace("_", " ")) }
            .filter { it.isNotEmpty() }
            .distinct()
    }
}
