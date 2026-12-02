package org.odk.collect.android.entrymanagement

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers.equalTo
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import org.odk.collect.android.database.entries.DatabaseEntriesRepository
import org.odk.collect.forms.entries.Entry
import org.odk.collect.forms.entries.EntrySource
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class ServerEntryDownloaderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun replacingLegacyEntryKeepsOtherDownloadedAnswers() {
        val entriesDir = temporaryFolder.newFolder()
        val repository = createRepository(entriesDir)
        val oldEntry = File(entriesDir, "old.xml").apply { writeText("<data/>") }
        val otherEntry = File(entriesDir, "other.xml").apply { writeText("<data><answer>other</answer></data>") }
        repository.save(legacyEntry(oldEntry, "replace", "old-hash"))
        repository.save(legacyEntry(otherEntry, "keep", "other-hash"))

        val serverAnswers = "<data><answer>from server</answer></data>"
        download(repository, entriesDir, serverAnswers)

        val replaced = repository.getAllByInstanceId("replace").single()
        assertThat(File(replaced.entryFilePath).readText(), equalTo(serverAnswers))
        assertThat(oldEntry.exists(), equalTo(false))
        assertThat(otherEntry.readText(), equalTo("<data><answer>other</answer></data>"))
    }

    @Test
    fun downloadingSameVersionRestoresMissingXml() {
        val entriesDir = temporaryFolder.newFolder()
        val repository = createRepository(entriesDir)
        repository.save(legacyEntry(File(entriesDir, "missing.xml"), "replace", "entry-hash"))

        val serverAnswers = "<data><answer>restored</answer></data>"
        download(repository, entriesDir, serverAnswers)

        val restored = repository.getAllByInstanceId("replace").single()
        assertThat(File(restored.entryFilePath).readText(), equalTo(serverAnswers))
    }

    private fun createRepository(entriesDir: File): DatabaseEntriesRepository {
        return DatabaseEntriesRepository(
            ApplicationProvider.getApplicationContext(),
            temporaryFolder.newFolder().absolutePath,
            entriesDir.absolutePath,
            System::currentTimeMillis
        )
    }

    private fun legacyEntry(file: File, instanceId: String, hash: String): Entry {
        return Entry.Builder()
            .entryFilePath(file.absolutePath)
            .displayName(instanceId)
            .instanceId(instanceId)
            .formId("form")
            .formVersion("1")
            .formType("")
            .issue("")
            .start("")
            .end("")
            .deviceId("")
            .md5Hash(hash)
            .build()
    }

    private fun download(repository: DatabaseEntriesRepository, entriesDir: File, answers: String) {
        val details = ServerEntryDetails(
            "Entry", "", "", "", "", null, "", "replace",
            "https://example.org/entry", "form", "1", "entry-hash", false, false
        )
        val source = mock(EntrySource::class.java)
        `when`(source.fetchEntry(details.downloadUrl)).thenReturn(answers.byteInputStream())
        ServerEntryDownloader(source, repository, entriesDir.absolutePath).downloadEntry(details, null)
    }
}
