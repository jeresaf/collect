package org.odk.collect.android.entrymanagement;

import org.apache.commons.io.IOUtils;
import org.odk.collect.android.utilities.EntryNameUtils;
import org.odk.collect.forms.entries.EntriesRepository;
import org.odk.collect.forms.entries.Entry;
import org.odk.collect.forms.entries.EntrySource;
import org.odk.collect.forms.entries.EntrySourceException;
import org.odk.collect.shared.files.DirectoryUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import javax.annotation.Nullable;

public class ServerEntryDownloader implements EntryDownloader {

    private final EntriesRepository entriesRepository;
    private final EntrySource entrySource;
    private final String entriesDirPath;

    public ServerEntryDownloader(EntrySource entrySource, EntriesRepository entriesRepository, String entriesDirPath) {
        this.entrySource = entrySource;
        this.entriesDirPath = entriesDirPath;
        this.entriesRepository = entriesRepository;
    }

    @Override
    public void downloadEntry(ServerEntryDetails entry, @Nullable Supplier<Boolean> isCancelled) throws EntryDownloadException {
        if (entry.getHash() == null || entry.getHash().isEmpty()) {
            throw new EntryDownloadException.EntryWithNoHash();
        }

        File entryDir = new File(entriesDirPath, UUID.randomUUID().toString());
        File entryFile = new File(entryDir, EntryNameUtils.formatFilenameFromEntryName(entry.getDisplayName()) + ".xml");
        boolean saved = false;

        try {
            assertNotCancelled(isCancelled);
            if (!entryDir.mkdirs()) {
                throw new EntryDownloadException.DiskError();
            }

            try (InputStream input = entrySource.fetchEntry(entry.getDownloadUrl());
                 FileOutputStream output = new FileOutputStream(entryFile)) {
                IOUtils.copy(input, output);
            }
            assertNotCancelled(isCancelled);
            if (entryFile.length() == 0) {
                throw new EntryDownloadException.InvalidSubmission();
            }

            synchronized (ServerEntryDownloader.class) {
                List<Entry> previousEntries = entriesRepository.getAllByInstanceId(entry.getInstanceId());
                Entry sameVersion = entriesRepository.getOneByMd5Hash(entry.getHash());
                if (sameVersion != null) {
                    if (!entry.getInstanceId().equals(sameVersion.getInstanceId())) {
                        throw new EntryDownloadException.InvalidSubmission();
                    }
                    File existingFile = new File(sameVersion.getEntryFilePath());
                    if (!sameVersion.isDeleted() && existingFile.isFile() && existingFile.length() > 0) {
                        return;
                    }
                }
                Long existingId = sameVersion == null ? null : sameVersion.getDbId();
                if (saveEntry(entry, entryFile, existingId) == null) {
                    throw new EntryDownloadException.DiskError();
                }
                saved = true;
                for (Entry previousEntry : previousEntries) {
                    if (!previousEntry.getDbId().equals(existingId)) {
                        entriesRepository.delete(previousEntry.getDbId());
                    }
                }
            }
        } catch (EntrySourceException e) {
            throw new EntryDownloadException.EntrySourceError(e);
        } catch (IOException e) {
            throw new EntryDownloadException.DiskError();
        } finally {
            if (!saved) {
                DirectoryUtils.deleteDirectory(entryDir);
            }
        }
    }

    private void assertNotCancelled(@Nullable Supplier<Boolean> isCancelled) throws EntryDownloadException.DownloadingInterrupted {
        if (Thread.currentThread().isInterrupted() || (isCancelled != null && isCancelled.get())) {
            throw new EntryDownloadException.DownloadingInterrupted();
        }
    }

    private Entry saveEntry(ServerEntryDetails fd, File entryFile, @Nullable Long existingId) {
        Entry entry = new Entry.Builder()
                .dbId(existingId)
                .entryFilePath(entryFile.getAbsolutePath())
                .date(fd.getDate())
                .start(fd.getStart())
                .end(fd.getEnd())
                .formType(fd.getFormType())
                .issue(fd.getIssue())
                .deviceId(fd.getDeviceId())
                .instanceId(fd.getInstanceId())
                .status(Entry.STATUS_INCOMPLETE)
                .md5Hash(fd.getHash())
                .displayName(fd.getDisplayName())
                .formVersion(fd.getVersion())
                .formId(fd.getFormId())
                .build();

        return entriesRepository.save(entry);
    }
}
