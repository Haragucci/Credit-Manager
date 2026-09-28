package op.creditmanager.client.storage.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class StorageMigrationSpaceCheckTest {
    @TempDir Path temporary;

    @Test
    void insufficientTargetSpaceFailsBeforeAnyFileOperation() {
        Path source = temporary.resolve("source");
        Path target = temporary.resolve("target");
        StorageMigrationSpaceCheck check = new StorageMigrationSpaceCheck(path -> path.equals(source)
                ? new StorageMigrationSpaceCheck.Space("source", "ntfs", 1_000_000_000L)
                : new StorageMigrationSpaceCheck.Space("target", "exfat", 1_000L));

        assertThrows(IOException.class, () -> check.requireCapacity(source, target, 200_000_000L, 100_000_000L));
        assertFalse(java.nio.file.Files.exists(source));
        assertFalse(java.nio.file.Files.exists(target));
    }

    @Test
    void sameVolumeRequiresCombinedBackupAndStagingHeadroom() {
        Path source = temporary.resolve("source");
        Path target = temporary.resolve("target");
        StorageMigrationSpaceCheck check = new StorageMigrationSpaceCheck(path ->
                new StorageMigrationSpaceCheck.Space("same", "ntfs", 350_000_000L));
        assertThrows(IOException.class, () -> check.requireCapacity(source, target, 200_000_000L, 100_000_000L));
    }

    @Test
    void sufficientIndependentVolumesPass() throws Exception {
        Path source = temporary.resolve("source");
        Path target = temporary.resolve("target");
        StorageMigrationSpaceCheck check = new StorageMigrationSpaceCheck(path -> path.equals(source)
                ? new StorageMigrationSpaceCheck.Space("source", "ntfs", 500_000_000L)
                : new StorageMigrationSpaceCheck.Space("target", "exfat", 500_000_000L));
        assertDoesNotThrow(() -> check.requireCapacity(source, target, 200_000_000L, 100_000_000L));
    }
}
