package op.creditmanager.client.storage.db;

import com.google.gson.Gson;
import op.creditmanager.client.storage.FileManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseMigrationJournalRecoveryTest {
    @TempDir Path temporary;

    @Test
    void interruptedInstallRestoresOnlyTheChecksummedOriginal() throws Exception {
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configureExternal(temporary);
            Path original = FileManager.getQuarantineDirectory().resolve("original.mv.db");
            Files.createDirectories(original.getParent());
            byte[] contents = "validated-earlier-copy".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            Files.write(original, contents);
            writeJournal(Map.of("phase", "ORIGINAL_QUARANTINED", "active", FileManager.getDatabaseStorageFile().toString(),
                    "original", original.toString(), "source_sha256", sha256(contents)));

            service().recoverInterruptedMigration();

            assertArrayEquals(contents, Files.readAllBytes(FileManager.getDatabaseStorageFile()));
            assertFalse(Files.exists(original));
        }
    }

    @Test
    void checksumMismatchNeverInstallsQuarantinedFile() throws Exception {
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configureExternal(temporary);
            Path original = FileManager.getQuarantineDirectory().resolve("original.mv.db");
            Files.createDirectories(original.getParent());
            Files.writeString(original, "protected");
            writeJournal(Map.of("phase", "ORIGINAL_QUARANTINED", "active", FileManager.getDatabaseStorageFile().toString(),
                    "original", original.toString(), "source_sha256", "0".repeat(64)));

            assertThrows(IOException.class, () -> service().recoverInterruptedMigration());
            assertEquals("protected", Files.readString(original));
            assertFalse(Files.exists(FileManager.getDatabaseStorageFile()));
        }
    }

    @Test
    void corruptJournalDoesNotBecomeAQuietFreshBootstrap() throws Exception {
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configureExternal(temporary);
            Path journal = FileManager.getRecoveryDirectory().resolve("migration-v8-journal.json");
            Files.createDirectories(journal.getParent());
            Files.writeString(journal, "{broken");
            assertThrows(IOException.class, () -> service().recoverInterruptedMigration());
            assertEquals("{broken", Files.readString(journal));
        }
    }

    private DatabaseMigrationService service() {
        return new DatabaseMigrationService(new DatabaseConnectionFactory(), null, new RecoveryFileOps());
    }

    private void writeJournal(Map<String, String> values) throws IOException {
        Path journal = FileManager.getRecoveryDirectory().resolve("migration-v8-journal.json");
        Files.createDirectories(journal.getParent());
        Files.writeString(journal, new Gson().toJson(values));
    }

    private String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
