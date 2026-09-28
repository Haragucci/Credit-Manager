package op.creditmanager.client.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonStorageTest {
    @TempDir Path dataDirectory;
    private Path previousDirectory;

    @AfterEach
    void restoreDataDirectory() throws Exception {
        dataDirectoryField().set(null, previousDirectory);
        DataHealth.clearReasons();
    }

    @Test
    void literalNullRootRequiresRecoveryAndPreservesBackup() throws Exception {
        Field field = dataDirectoryField();
        previousDirectory = (Path) field.get(null);
        field.set(null, dataDirectory);
        FileManager.initialize();
        Path config = dataDirectory.resolve("client_config.json");
        Files.writeString(config, "null");

        JsonStorage.LoadResult<String> result = JsonStorage.load(config, String.class, "safe-default");

        assertEquals("safe-default", result.value());
        assertFalse(result.missing());
        assertTrue(result.recoveryRequired());
        try (var backups = Files.list(FileManager.getBackupDirectory())) {
            assertTrue(backups.anyMatch(path -> path.getFileName().toString().startsWith("client_config_backup_")));
        }
        assertFalse(DataHealth.reasons().isEmpty());
    }

    @Test
    void repeatedBackupsNeverReplaceAnEarlierCopy() throws Exception {
        previousDirectory = (Path) dataDirectoryField().get(null);
        dataDirectoryField().set(null, dataDirectory);
        FileManager.initialize();
        Path source = dataDirectory.resolve("client_config.json");
        Files.writeString(source, "first");
        assertTrue(JsonStorage.createBackup(source));
        Files.writeString(source, "second");
        assertTrue(JsonStorage.createBackup(source));
        try (var paths = Files.list(FileManager.getBackupDirectory())) {
            List<String> contents = paths.filter(path -> path.getFileName().toString().startsWith("client_config_backup_"))
                    .map(path -> {
                        try { return Files.readString(path); }
                        catch (java.io.IOException exception) { throw new RuntimeException(exception); }
                    }).toList();
            assertEquals(2, contents.size());
            assertTrue(contents.contains("first"));
            assertTrue(contents.contains("second"));
        }
    }

    @Test
    void staleFixedTemporaryFileDoesNotGetOverwritten() throws Exception {
        Path target = dataDirectory.resolve("settings.json");
        Path stale = dataDirectory.resolve("settings.json.tmp");
        Files.writeString(stale, "earlier-incomplete-save");

        assertTrue(JsonStorage.save(target, "new-value"));

        assertEquals("earlier-incomplete-save", Files.readString(stale));
        assertEquals("\"new-value\"", Files.readString(target));
    }

    @Test
    void jsonSymlinkIsNotReadOrOverwritten() throws Exception {
        Path outside = dataDirectory.resolve("outside");
        Files.writeString(outside, "protected");
        Path link = dataDirectory.resolve("settings.json");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic links are not available: " + exception.getMessage());
        }

        assertTrue(JsonStorage.load(link, String.class, "default").recoveryRequired());
        assertFalse(JsonStorage.save(link, "new-value"));
        assertEquals("protected", Files.readString(outside));
        assertTrue(Files.isSymbolicLink(link));
    }

    private Field dataDirectoryField() throws Exception {
        Field field = FileManager.class.getDeclaredField("dataDirectory");
        field.setAccessible(true);
        return field;
    }
}
