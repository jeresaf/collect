package org.odk.collect.android.entrymanagement

import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.nullValue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.odk.collect.formstest.FormUtils
import org.odk.collect.formstest.InMemFormsRepository

class EntryFormResolverTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private var now = 0L
    private val repository = InMemFormsRepository { now }

    private fun save(formId: String, version: String?, date: Long) {
        now = date
        repository.save(FormUtils.buildForm(formId, version, temporaryFolder.root.absolutePath).build())
    }

    @Test
    fun exactVersionIsPreferred() {
        save("community_stats", "1", 1)
        save("community_stats", "2", 2)

        assertThat(EntryFormResolver.resolve(repository, "community_stats", "1")!!.version, equalTo("1"))
    }

    @Test
    fun missingVersionFallsBackToNewestFormWithSameId() {
        save("community_stats", "2", 1)
        save("community_stats", "3", 2)

        assertThat(EntryFormResolver.resolve(repository, "community_stats", "1")!!.version, equalTo("3"))
    }

    @Test
    fun legacyIdWithSpacesMatchesUnderscoreId() {
        save("community_stats", "2", 1)

        assertThat(EntryFormResolver.resolve(repository, "community stats", "1")!!.formId, equalTo("community_stats"))
    }

    @Test
    fun dateSuffixedIdFallsBackToBaseForm() {
        save("Community_statistics_module", "17", 1)

        val form = EntryFormResolver.resolve(repository, "Community_statistics_module_20_02_2026", "13")
        assertThat(form!!.formId, equalTo("Community_statistics_module"))
    }

    @Test
    fun dateSuffixedFormIsPreferredWhenPresent() {
        save("Community_statistics_module", "17", 1)
        save("Community_statistics_module_20_02_2026", "13", 2)

        val form = EntryFormResolver.resolve(repository, "Community_statistics_module_20_02_2026", "12")
        assertThat(form!!.formId, equalTo("Community_statistics_module_20_02_2026"))
    }

    @Test
    fun unknownFormReturnsNull() {
        assertThat(EntryFormResolver.resolve(repository, "other", "1"), nullValue())
    }
}
