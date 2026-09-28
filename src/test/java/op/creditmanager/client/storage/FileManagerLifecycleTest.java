package op.creditmanager.client.storage;

import op.creditmanager.client.storage.db.StorageTestScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FileManagerLifecycleTest {
    @TempDir Path temporary;

    @Test
    void unresolvedCustomConfigurationRetryBecomesPrimary() throws Exception {
        try (StorageTestScope ignored = new StorageTestScope()) {
            Path configPath = temporary.resolve("config").resolve("storage.json");
            StorageConfigManager config = new StorageConfigManager(configPath);
            Path unknownGame = temporary.resolve("unknown-game").resolve("overlay");
            FileManager.initialize(config, unknownGame, Map.of("net.labymod.launcher", "true"));
            assertEquals(FileManager.StorageAccessState.STORAGE_LOCATION_UNRESOLVED,
                    FileManager.storageAccessState());
            FileManager.StorageDiagnostics unresolved = FileManager.storageDiagnostics();
            assertNull(unresolved.activePath());
            assertEquals(unknownGame.resolve("CreditManagerLogs").toAbsolutePath().normalize(),
                    unresolved.autoDetectedPath());
            assertTrue(unresolved.sanitizedText().contains("Aktiver Pfad: nicht verfügbar"));

            Path custom = temporary.resolve("custom-data");
            assertTrue(config.save(StorageConfig.custom(custom.toString())).success());
            FileManager.StorageRetryResult retry = FileManager.retryStorageResolution(
                    config, unknownGame, Map.of("net.labymod.launcher", "true"));

            assertTrue(retry.success(), retry.message());
            assertEquals(FileManager.StorageAccessState.PRIMARY, FileManager.storageAccessState());
            assertEquals(custom.toRealPath(), FileManager.getDataDirectory());
            assertTrue(FileManager.hasPrimaryStorageLease());
        }
    }

    @Test
    void unresolvedAutoResolverCanBeRetriedWithRepairedSignals() throws Exception {
        try (StorageTestScope ignored = new StorageTestScope()) {
            StorageConfigManager config = new StorageConfigManager(temporary.resolve("config").resolve("storage.json"));
            FileManager.initialize(config, temporary.resolve("unknown").resolve("overlay"),
                    Map.of("net.labymod.launcher", "true"));
            assertEquals(FileManager.StorageAccessState.STORAGE_LOCATION_UNRESOLVED,
                    FileManager.storageAccessState());
            Path instance = temporary.resolve("LabyMod").resolve("instances").resolve("instance-id");

            FileManager.StorageRetryResult retry = FileManager.retryStorageResolution(config, instance, Map.of());

            assertTrue(retry.success(), retry.message());
            assertEquals(instance.resolve("CreditManagerLogs").toRealPath(), FileManager.getDataDirectory());
            assertEquals(StorageRootResolver.ResolutionSource.INSTANCE_GAME_DIR,
                    FileManager.storageLocation().source());
        }
    }

    @Test
    void occupiedAutoStorageBecomesSecondaryAndCanRetryAfterPrimaryReleases() throws Exception {
        try (StorageTestScope ignored = new StorageTestScope()) {
            Path game = temporary.resolve("game");
            Path root = game.resolve("CreditManagerLogs");
            StorageConfigManager config = new StorageConfigManager(temporary.resolve("config").resolve("storage.json"));
            ProcessStorageLease primary = ProcessStorageLease.tryAcquire(root).orElseThrow();
            try {
                FileManager.initialize(config, game, Map.of());

                assertEquals(FileManager.StorageAccessState.SECONDARY_INSTANCE,
                        FileManager.storageAccessState());
                assertFalse(FileManager.databaseAccessAllowed());
                assertFalse(FileManager.retryStorageLease());
            } finally {
                primary.close();
            }

            assertTrue(FileManager.retryStorageLease());
            assertEquals(FileManager.StorageAccessState.PRIMARY, FileManager.storageAccessState());
            assertTrue(FileManager.hasPrimaryStorageLease());
        }
    }

    @Test
    void preparedSwitchHoldsBothLeasesUntilCommitThenReleasesOldLease() throws Exception {
        try (StorageTestScope ignored = new StorageTestScope()) {
            Path game = temporary.resolve("game");
            StorageConfigManager config = new StorageConfigManager(temporary.resolve("config").resolve("storage.json"));
            FileManager.initialize(config, game, Map.of());
            Path oldRoot = FileManager.getDataDirectory();
            Path newRoot = temporary.resolve("new-data");
            FileManager.PreparedStorage prepared = FileManager.prepareStorageConfiguration(
                    StorageConfig.custom(newRoot.toString()), config, game, Map.of());
            assertTrue(prepared.success(), prepared.failureReason());
            assertTrue(ProcessStorageLease.tryAcquire(oldRoot).isEmpty());
            assertTrue(ProcessStorageLease.tryAcquire(newRoot).isEmpty());

            FileManager.StorageTransition transition = FileManager.activatePreparedStorage(prepared);
            assertTrue(ProcessStorageLease.tryAcquire(oldRoot).isEmpty());
            assertEquals(newRoot.toRealPath(), FileManager.getDataDirectory());
            assertTrue(transition.commit().success());

            try (ProcessStorageLease oldLease = ProcessStorageLease.tryAcquire(oldRoot).orElseThrow()) {
                assertTrue(oldLease.isHeld());
            }
            assertTrue(ProcessStorageLease.tryAcquire(newRoot).isEmpty());
        }
    }

    @Test
    void failedPreparationKeepsCurrentPrimaryStorageAndLease() throws Exception {
        try (StorageTestScope ignored = new StorageTestScope()) {
            Path game = temporary.resolve("game");
            StorageConfigManager config = new StorageConfigManager(temporary.resolve("config").resolve("storage.json"));
            FileManager.initialize(config, game, Map.of());
            Path oldRoot = FileManager.getDataDirectory();
            Path invalid = temporary.resolve("regular-file");
            Files.writeString(invalid, "data");

            FileManager.PreparedStorage prepared = FileManager.prepareStorageConfiguration(
                    StorageConfig.custom(invalid.toString()), config, game, Map.of());

            assertFalse(prepared.success());
            assertEquals(oldRoot, FileManager.getDataDirectory());
            assertEquals(FileManager.StorageAccessState.PRIMARY, FileManager.storageAccessState());
            assertTrue(FileManager.hasPrimaryStorageLease());
            assertTrue(ProcessStorageLease.tryAcquire(oldRoot).isEmpty());

            Path targetWithUnsafeDatabase = temporary.resolve("unsafe-database-target");
            Files.createDirectories(targetWithUnsafeDatabase.resolve("creditmanager.mv.db"));
            try (FileManager.PreparedStorage unsafe = FileManager.prepareStorageConfiguration(
                    StorageConfig.custom(targetWithUnsafeDatabase.toString()), config, game, Map.of())) {
                assertFalse(unsafe.success());
                assertTrue(unsafe.failureReason().contains("kritische Storage-Artefakt"));
            }
            assertEquals(oldRoot, FileManager.getDataDirectory());
            assertTrue(FileManager.hasPrimaryStorageLease());
        }
    }

    @Test
    void bootstrapConfigPathIsRejectedBeforeCustomDirectoryCreation() throws Exception {
        try (StorageTestScope ignored = new StorageTestScope()) {
            Path configPath = temporary.resolve("bootstrap").resolve("storage.json");
            StorageConfigManager config = new StorageConfigManager(configPath);

            try (FileManager.PreparedStorage prepared = FileManager.prepareStorageConfiguration(
                    StorageConfig.custom(configPath.toString()), config, temporary.resolve("game"), Map.of())) {
                assertFalse(prepared.success());
                assertEquals(FileManager.StorageAccessState.STORAGE_CONFIGURATION_INVALID,
                        prepared.accessState());
                assertTrue(prepared.failureReason().contains("außerhalb"));
            }
            assertFalse(Files.exists(configPath));

            try (FileManager.PreparedStorage nested = FileManager.prepareStorageConfiguration(
                    StorageConfig.custom(configPath.resolve("data").toString()), config,
                    temporary.resolve("game"), Map.of())) {
                assertFalse(nested.success());
                assertEquals(FileManager.StorageAccessState.STORAGE_CONFIGURATION_INVALID,
                        nested.accessState());
            }
            assertFalse(Files.exists(configPath));

            try (FileManager.PreparedStorage prepared = FileManager.prepareStorageConfiguration(
                    StorageConfig.custom(configPath.resolve("data").toString()), config,
                    temporary.resolve("game"), Map.of())) {
                assertFalse(prepared.success());
                assertEquals(FileManager.StorageAccessState.STORAGE_CONFIGURATION_INVALID,
                        prepared.accessState());
            }
            assertFalse(Files.exists(configPath));
        }
    }

    @Test
    void copiedDiagnosticsRedactHomePathsEvenInsideStatusMessages() {
        String userHome = System.getProperty("user.home");
        Path privatePath = Path.of(userHome).resolve("private-creditmanager-data");
        FileManager.StorageDiagnostics diagnostics = new FileManager.StorageDiagnostics(
                StorageConfig.Mode.CUSTOM, privatePath, privatePath, privatePath.toString(),
                StorageRootResolver.ResolutionSource.CUSTOM_OVERRIDE,
                FileManager.StorageAccessState.STORAGE_IO_FAILED, List.of("custom-config"), false,
                privatePath.resolve("mirror"), "Mirror-Fehler in " + privatePath,
                "Zugriff verweigert für " + privatePath);

        String copied = diagnostics.sanitizedText();

        assertFalse(copied.toLowerCase(java.util.Locale.ROOT)
                .contains(userHome.toLowerCase(java.util.Locale.ROOT)));
        assertTrue(copied.contains("%USER_HOME%") || copied.contains("%APPDATA%"));
    }
}
