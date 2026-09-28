package op.creditmanager.client.storage.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class BackupDirectoryScannerTest {
    @TempDir Path temporary;

    @Test
    void missingDirectoryIsEmptyButAnUnsafeEntryIsNot() throws Exception {
        assertTrue(DatabaseCoordinator.listBackupFiles(temporary.resolve("missing")).isEmpty());
        Path file = Files.createFile(temporary.resolve("backups"));
        assertThrows(IOException.class, () -> DatabaseCoordinator.listBackupFiles(file));
    }

    @Test
    void backupDirectoryScanIsBoundedBeforeValidatingArtifacts() throws Exception {
        Path directory = Files.createDirectory(temporary.resolve("backups"));
        for (int index = 0; index <= 4096; index++) {
            Files.createFile(directory.resolve("unrelated-" + index));
        }
        IOException failure = assertThrows(IOException.class, () -> DatabaseCoordinator.listBackupFiles(directory));
        assertTrue(failure.getMessage().contains("limit"));
        try (var entries = Files.list(directory)) {
            assertEquals(4097L, entries.count());
        }
    }

    @Test
    void backupSymlinkIsRejectedWithoutFollowingItsTarget() throws Exception {
        Path directory = Files.createDirectory(temporary.resolve("backups"));
        Path target = Files.writeString(temporary.resolve("private.txt"), "must remain untouched");
        try {
            Files.createSymbolicLink(directory.resolve("backup.zip"), target);
        } catch (IOException | UnsupportedOperationException | SecurityException exception) {
            assumeTrue(false, "Symbolic links are not available on this platform");
        }
        assertThrows(IOException.class, () -> DatabaseCoordinator.listBackupFiles(directory));
        assertEquals("must remain untouched", Files.readString(target));
    }
}
