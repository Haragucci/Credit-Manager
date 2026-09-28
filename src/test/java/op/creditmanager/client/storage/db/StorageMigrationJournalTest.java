package op.creditmanager.client.storage.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class StorageMigrationJournalTest {
    @TempDir Path temporary;

    @Test
    void publishedTargetCanBeReusedOnlyWithUnchangedSidecarAndSamePaths() throws Exception {
        Path source = Files.createDirectory(temporary.resolve("source"));
        Path target = Files.createDirectory(temporary.resolve("target"));
        Files.writeString(source.resolve("creditmanager.mv.db"), "source");
        Files.writeString(target.resolve("creditmanager.mv.db"), "target");
        Path sidecar = target.resolve("storage_identity.json");
        Files.writeString(sidecar, "identity");
        StorageMigrationJournal journal = new StorageMigrationJournal(source);

        StorageMigrationJournal.State prepared = journal.begin(source, target);
        assertFalse(journal.reusable(prepared, source, target));
        StorageMigrationJournal.State published = journal.markPublished(prepared, source, target);
        assertTrue(journal.reusable(published, source, target));
        assertFalse(journal.reusable(published, source, temporary.resolve("other")));
        Files.writeString(sidecar, "different-identity");
        assertFalse(journal.reusable(published, source, target));
        assertThrows(IOException.class, () -> journal.markCommitted(source, target));
        assertEquals(StorageMigrationJournal.Phase.TARGET_PUBLISHED, journal.read().phase());
    }

    @Test
    void corruptJournalCannotBeReplacedByNewMigration() throws Exception {
        Path source = Files.createDirectory(temporary.resolve("source"));
        Path target = temporary.resolve("target");
        Files.writeString(source.resolve("creditmanager.mv.db"), "source");
        Path journalPath = source.resolve("recovery/storage-path-migration-journal.json");
        Files.createDirectories(journalPath.getParent());
        Files.writeString(journalPath, "{broken");
        StorageMigrationJournal journal = new StorageMigrationJournal(source);

        assertThrows(IOException.class, () -> journal.begin(source, target));
        assertEquals("{broken", Files.readString(journalPath));
    }
}
