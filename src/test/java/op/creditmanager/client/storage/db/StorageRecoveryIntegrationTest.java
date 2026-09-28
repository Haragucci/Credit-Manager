package op.creditmanager.client.storage.db;

import op.creditmanager.client.model.CreditEntry;
import op.creditmanager.client.gui.modern.recovery.RecoveryActionController;
import op.creditmanager.client.gui.modern.recovery.RecoveryTechnicalFinalizer;
import op.creditmanager.client.storage.FileManager;
import op.creditmanager.client.storage.ProcessStorageLease;
import op.creditmanager.client.storage.StorageConfig;
import op.creditmanager.client.storage.StorageConfigManager;
import op.creditmanager.client.storage.StorageRootResolver;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class StorageRecoveryIntegrationTest {
    @TempDir Path temporary;

    @Test
    void normalMinecraftGameDirectoryWithGlobalLabymodSignalsOpensItsOwnDatabase() throws Exception {
        Path game = temporary.resolve("AppData").resolve("Roaming").resolve(".minecraft");
        Path unrelatedAddons = temporary.resolve("LabyMod").resolve("global").resolve("addons");
        Files.createDirectories(game);
        Files.createDirectories(unrelatedAddons);
        StorageConfigManager config = new StorageConfigManager(temporary.resolve("bootstrap").resolve("storage.json"));
        Map<String, String> signals = Map.of(
                "net.labymod.launcher", "true",
                "net.labymod.mod-pack-id", "pack-id",
                "net.labymod.addons-dir", unrelatedAddons.toString());
        try (StorageTestScope ignored = new StorageTestScope()) {
            FileManager.initialize(config, game, signals);
            DatabaseManager database = new DatabaseManager(new DatabaseCoordinator());
            database.initialize();

            Path root = game.resolve("CreditManagerLogs").toRealPath();
            assertTrue(database.isHealthy(), database.recoveryMessage());
            assertEquals(FileManager.StorageAccessState.PRIMARY, FileManager.storageAccessState());
            assertEquals(root, FileManager.getDataDirectory());
            assertTrue(FileManager.hasPrimaryStorageLease());
            assertTrue(Files.isRegularFile(root.resolve("creditmanager.mv.db")));
            FileManager.StorageDiagnostics diagnostics = FileManager.storageDiagnostics();
            assertEquals(root, diagnostics.activePath());
            assertEquals(StorageRootResolver.ResolutionSource.STANDARD_GAME_DIR, diagnostics.source());
            assertTrue(diagnostics.backupMirrorStatus().contains("Backup-Mirror"));
            assertEquals(StorageRootResolver.EvidenceStatus.IGNORED, diagnostics.evidence().stream()
                    .filter(item -> item.name().equals("addons-dir")).findFirst().orElseThrow().status());
            assertTrue(database.shutdown(Duration.ofSeconds(10)));
        }
    }

    @Test
    void recheckResolvesUpdatedBootstrapConfigAndInitializesDatabase() throws Exception {
        try (StorageTestScope ignored = new StorageTestScope()) {
            Path game = temporary.resolve("unknown-game").resolve("overlay");
            StorageConfigManager config = new StorageConfigManager(temporary.resolve("config").resolve("storage.json"));
            Map<String, String> signals = Map.of("net.labymod.launcher", "true");
            FileManager.initialize(config, game, signals);
            DatabaseCoordinator coordinator = new DatabaseCoordinator();
            coordinator.initialize();
            assertEquals(DatabaseManager.DatabaseAvailability.STORAGE_LOCATION_UNRESOLVED,
                    coordinator.availability());
            Path target = temporary.resolve("selected-data");
            assertTrue(config.save(StorageConfig.custom(target.toString())).success());

            assertTrue(coordinator.recheckAndRepair(config, game, signals), coordinator.recoveryMessage());

            assertTrue(coordinator.isHealthy());
            assertEquals(DatabaseManager.DatabaseAvailability.HEALTHY, coordinator.availability());
            assertEquals(target.toRealPath(), FileManager.getDataDirectory());
            assertTrue(Files.isRegularFile(target.resolve("creditmanager.mv.db")));
            assertTrue(Files.isRegularFile(target.resolve("storage_identity.json")));
        }
    }

    @Test
    void secondaryLeaseIoFailureTransitionsToStorageIoForTheNextRetry() throws Exception {
        Path root = temporary.resolve("secondary-io");
        StorageConfigManager config = new StorageConfigManager(temporary.resolve("secondary-config").resolve("storage.json"));
        StorageRootResolver.StorageLocation location = new StorageRootResolver.StorageLocation(
                root, null, StorageRootResolver.StorageEnvironment.STANDARD, "secondary-io",
                StorageRootResolver.ResolutionSource.STANDARD_GAME_DIR, true, List.of("gameDir"));
        try (StorageTestScope scope = new StorageTestScope()) {
            DatabaseCoordinator coordinator = new DatabaseCoordinator();
            try (ProcessStorageLease primary = ProcessStorageLease.tryAcquire(root).orElseThrow()) {
                scope.configure(root, location, FileManager.StorageAccessState.SECONDARY_INSTANCE);
                coordinator.initialize();
                assertEquals(DatabaseManager.DatabaseAvailability.SECONDARY_INSTANCE, coordinator.availability());
            }
            Files.delete(root.resolve(".creditmanager.lock"));
            Files.createDirectory(root.resolve(".creditmanager.lock"));

            assertFalse(coordinator.recheckAndRepair(config, temporary.resolve("game"), Map.of()));

            assertEquals(DatabaseManager.DatabaseAvailability.STORAGE_IO_FAILED, coordinator.availability());
            assertEquals(FileManager.StorageAccessState.STORAGE_IO_FAILED, FileManager.storageAccessState());
            assertTrue(coordinator.recoveryMessage().contains("Primärzugriff"));
        }
    }

    @Test
    void storageIoRecheckCannotImplicitlySwitchToAnEmptyBootstrapTarget() throws Exception {
        Path source = temporary.resolve("io-source");
        Path target = temporary.resolve("io-empty-target");
        StorageConfigManager config = new StorageConfigManager(temporary.resolve("io-config").resolve("storage.json"));
        StorageRootResolver.StorageLocation location = new StorageRootResolver.StorageLocation(
                source, null, StorageRootResolver.StorageEnvironment.STANDARD, "io-source",
                StorageRootResolver.ResolutionSource.STANDARD_GAME_DIR, true, List.of("gameDir"));
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configure(source, location, FileManager.StorageAccessState.STORAGE_IO_FAILED);
            DatabaseCoordinator coordinator = new DatabaseCoordinator();
            coordinator.initialize();
            assertTrue(config.save(StorageConfig.custom(target.toString())).success());

            assertFalse(coordinator.recheckAndRepair(config, temporary.resolve("game"), Map.of()));

            assertEquals(source.toAbsolutePath().normalize(), FileManager.getDataDirectory());
            assertEquals(DatabaseManager.DatabaseAvailability.STORAGE_IO_FAILED, coordinator.availability());
            assertFalse(Files.exists(target.resolve("creditmanager.mv.db")));
            assertTrue(coordinator.recoveryMessage().contains("sichere Datenmigration"));
            try (ProcessStorageLease targetLease = ProcessStorageLease.tryAcquire(target).orElseThrow()) {
                assertTrue(targetLease.isHeld());
            }
        }
    }

    @Test
    void healthyStorageMigratesThroughValidatedBackupAndKeepsSource() throws Exception {
        Path source = temporary.resolve("source-data");
        Path target = temporary.resolve("target-data");
        StorageConfigManager config = new StorageConfigManager(temporary.resolve("config").resolve("storage.json"));
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configurePrimary(source, null);
            DatabaseCoordinator coordinator = new DatabaseCoordinator();
            DatabaseManager database = new DatabaseManager(coordinator);
            database.initialize();
            UUID id = UUID.randomUUID();
            CreditEntry credit = new CreditEntry(id, "storage-migration", "alice", "bob", 73_500L, null, "kept");
            assertTrue(database.commitCreditMutation(new DatabaseManager.CreditMutation(
                    credit, List.of(), List.of(), List.of())));
            Files.writeString(source.resolve("client_config.json"), "{\"marker\":\"kept\"}");
            assertTrue(config.save(StorageConfig.custom(source.toString())).success());

            DatabaseManager.StorageChangeResult changed = database.applyStorageConfiguration(
                    StorageConfig.custom(target.toString()), config, temporary.resolve("game"), Map.of());

            assertTrue(changed.success(), changed.message());
            assertTrue(changed.pathChanged());
            assertTrue(changed.migrated());
            assertEquals(target.toRealPath(), FileManager.getDataDirectory());
            assertTrue(Files.isRegularFile(source.resolve("creditmanager.mv.db")));
            assertTrue(Files.isRegularFile(source.resolve("storage_identity.json")));
            assertTrue(Files.isRegularFile(target.resolve("creditmanager.mv.db")));
            assertEquals(Files.readString(source.resolve("storage_identity.json")),
                    Files.readString(target.resolve("storage_identity.json")));
            assertEquals(Files.readString(source.resolve("client_config.json")),
                    Files.readString(target.resolve("client_config.json")));
            assertEquals(id, database.loadRuntimeCreditState().credits().getFirst().getId());
            assertEquals(target.toRealPath().toString(), config.load().config().customPath());
            try (var paths = Files.walk(source.resolve("recovery").resolve("storage-path-migration"))) {
                assertTrue(paths.anyMatch(path -> path.getFileName().toString().endsWith(".zip")));
            }
            try (ProcessStorageLease releasedSource = ProcessStorageLease.tryAcquire(source).orElseThrow()) {
                assertTrue(releasedSource.isHeld());
            }
            assertTrue(ProcessStorageLease.tryAcquire(target).isEmpty());
            assertTrue(database.shutdown(Duration.ofSeconds(10)));
        }
    }

    @Test
    void nonEmptyDifferentTargetIsNeverOverwrittenAndOldStorageRemainsActive() throws Exception {
        Path source = temporary.resolve("source");
        Path target = temporary.resolve("target");
        StorageConfigManager config = new StorageConfigManager(temporary.resolve("config").resolve("storage.json"));
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configurePrimary(source, null);
            DatabaseManager database = new DatabaseManager(new DatabaseCoordinator());
            database.initialize();
            Files.createDirectories(target);
            Path marker = target.resolve("unrelated-user-data.txt");
            Files.writeString(marker, "must-stay");

            DatabaseManager.StorageChangeResult changed = database.applyStorageConfiguration(
                    StorageConfig.custom(target.toString()), config, temporary.resolve("game"), Map.of());

            assertFalse(changed.success());
            assertEquals(source.toAbsolutePath().normalize(), FileManager.getDataDirectory());
            assertTrue(database.isHealthy());
            assertEquals("must-stay", Files.readString(marker));
            assertFalse(Files.exists(target.resolve("creditmanager.mv.db")));
            assertTrue(FileManager.hasPrimaryStorageLease());
            assertTrue(database.shutdown(Duration.ofSeconds(10)));
        }
    }

    @Test
    void configurationCommitFailureRollsBackRuntimeAndKeepsValidatedCopy() throws Exception {
        Path source = temporary.resolve("source-config-failure");
        Path target = temporary.resolve("target-config-failure");
        Path unusableConfigPath = temporary.resolve("config-is-a-directory");
        Files.createDirectories(unusableConfigPath);
        StorageConfigManager config = new StorageConfigManager(unusableConfigPath);
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configurePrimary(source, null);
            DatabaseManager database = new DatabaseManager(new DatabaseCoordinator());
            database.initialize();
            UUID id = UUID.randomUUID();
            assertTrue(database.commitCreditMutation(new DatabaseManager.CreditMutation(
                    new CreditEntry(id, "rollback", "alice", "bob", 18_000L, null, "kept"),
                    List.of(), List.of(), List.of())));

            DatabaseManager.StorageChangeResult changed = database.applyStorageConfiguration(
                    StorageConfig.custom(target.toString()), config, temporary.resolve("game"), Map.of());

            assertFalse(changed.success());
            assertTrue(changed.migrated());
            assertEquals(source.toAbsolutePath().normalize(), FileManager.getDataDirectory());
            assertTrue(database.isHealthy());
            assertEquals(id, database.loadRuntimeCreditState().credits().getFirst().getId());
            assertTrue(Files.isRegularFile(source.resolve("creditmanager.mv.db")));
            assertTrue(Files.isRegularFile(target.resolve("creditmanager.mv.db")));
            assertTrue(FileManager.hasPrimaryStorageLease());
            try (ProcessStorageLease targetLease = ProcessStorageLease.tryAcquire(target).orElseThrow()) {
                assertTrue(targetLease.isHeld());
            }
            Files.delete(unusableConfigPath);
            StorageConfigManager repairedConfig = new StorageConfigManager(unusableConfigPath);
            DatabaseManager.StorageChangeResult retried = database.applyStorageConfiguration(
                    StorageConfig.custom(target.toString()), repairedConfig, temporary.resolve("game"), Map.of());
            assertTrue(retried.success(), retried.message());
            assertEquals(target.toRealPath(), FileManager.getDataDirectory());
            assertEquals(id, database.loadRuntimeCreditState().credits().getFirst().getId());
            assertTrue(Files.isRegularFile(source.resolve("creditmanager.mv.db")));
            assertTrue(database.shutdown(Duration.ofSeconds(10)));
        }
    }

    @Test
    void unknownArtifactsBlockFreshDatabaseAndRollbackToUnresolvedStorage() throws Exception {
        Path game = temporary.resolve("unknown-game").resolve("overlay");
        Path target = temporary.resolve("selected-data");
        Files.createDirectories(target);
        Path evidence = target.resolve("existing-data.bin");
        Files.writeString(evidence, "preserve");
        StorageConfigManager config = new StorageConfigManager(temporary.resolve("config").resolve("storage.json"));
        Map<String, String> signals = Map.of("net.labymod.launcher", "true");
        try (StorageTestScope ignored = new StorageTestScope()) {
            FileManager.initialize(config, game, signals);
            DatabaseManager database = new DatabaseManager(new DatabaseCoordinator());
            database.initialize();

            DatabaseManager.StorageChangeResult changed = database.applyStorageConfiguration(
                    StorageConfig.custom(target.toString()), config, game, signals);

            assertFalse(changed.success());
            assertEquals(DatabaseManager.DatabaseAvailability.STORAGE_LOCATION_UNRESOLVED, database.availability());
            assertEquals(FileManager.StorageAccessState.STORAGE_LOCATION_UNRESOLVED,
                    FileManager.storageAccessState());
            assertEquals("preserve", Files.readString(evidence));
            assertFalse(Files.exists(target.resolve("creditmanager.mv.db")));
            assertTrue(config.load().missing());
        }
    }

    @Test
    void identityMismatchInSelectedStorageRemainsProtected() throws Exception {
        Path target = temporary.resolve("foreign-data");
        Path game = temporary.resolve("unknown-game");
        StorageConfigManager config = new StorageConfigManager(temporary.resolve("config").resolve("storage.json"));
        Map<String, String> signals = Map.of("net.labymod.launcher", "true");
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configureExternal(target);
            new DatabaseCoordinator().initialize();
            Path sidecar = target.resolve("storage_identity.json");
            String original = Files.readString(sidecar);
            String tampered = original.replaceFirst(
                    "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}",
                    UUID.randomUUID().toString());
            assertNotEquals(original, tampered);
            Files.writeString(sidecar, tampered);
            StorageRootResolver.StorageLocation unresolved = new StorageRootResolver.StorageLocation(
                    game.resolve("CreditManagerLogs"), null, StorageRootResolver.StorageEnvironment.LABYMOD,
                    "unresolved", StorageRootResolver.ResolutionSource.AMBIGUOUS, false, List.of("launcher"));
            scope.configure(game.resolve("CreditManagerLogs"), unresolved,
                    FileManager.StorageAccessState.STORAGE_LOCATION_UNRESOLVED);
            DatabaseManager database = new DatabaseManager(new DatabaseCoordinator());
            database.initialize();

            DatabaseManager.StorageChangeResult changed = database.applyStorageConfiguration(
                    StorageConfig.custom(target.toString()), config, game, signals);

            assertFalse(changed.success());
            assertEquals(DatabaseManager.DatabaseAvailability.STORAGE_LOCATION_UNRESOLVED, database.availability());
            assertEquals(tampered, Files.readString(sidecar));
            assertTrue(Files.isRegularFile(target.resolve("creditmanager.mv.db")));
            assertFalse(config.load().valid() && !config.load().missing());
        }
    }

    @Test
    void closingScreenCannotSkipStorageActivationDatabaseRebindOrTechnicalFinalization() throws Exception {
        Path source = temporary.resolve("lifecycle-source");
        Path target = temporary.resolve("lifecycle-target");
        StorageConfigManager config = new StorageConfigManager(temporary.resolve("lifecycle-config").resolve("storage.json"));
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configurePrimary(source, null);
            DatabaseManager database = new DatabaseManager(new DatabaseCoordinator());
            database.initialize();
            UUID id = UUID.randomUUID();
            assertTrue(database.commitCreditMutation(new DatabaseManager.CreditMutation(
                    new CreditEntry(id, "lifecycle", "alice", "bob", 91_000L, null, "preserved"),
                    List.of(), List.of(), List.of())));
            assertTrue(config.save(StorageConfig.custom(source.toString())).success());
            RecoveryActionController controller = new RecoveryActionController();
            controller.reopen();
            List<Runnable> work = new ArrayList<>();
            List<Runnable> publications = new ArrayList<>();
            AtomicInteger technicalCompletions = new AtomicInteger();
            AtomicInteger uiCompletions = new AtomicInteger();
            RecoveryTechnicalFinalizer finalizer = new RecoveryTechnicalFinalizer(() -> {
                technicalCompletions.incrementAndGet();
                assertTrue(database.isHealthy());
                assertEquals(target.toAbsolutePath().normalize(), FileManager.getDataDirectory());
                assertEquals(id, database.loadRuntimeCreditState().credits().getFirst().getId());
                return true;
            });

            assertTrue(controller.start(RecoveryActionController.Action.APPLY_STORAGE,
                    () -> database.applyStorageConfiguration(StorageConfig.custom(target.toString()),
                            config, temporary.resolve("game"), Map.of()).success(),
                    work::add, publications::add, finalizer,
                    result -> uiCompletions.incrementAndGet()));
            controller.close();
            work.getFirst().run();
            assertEquals(1, publications.size());
            publications.getFirst().run();
            publications.getFirst().run();

            assertEquals(1, technicalCompletions.get());
            assertEquals(0, uiCompletions.get());
            assertFalse(controller.isRunning());
            assertTrue(database.isHealthy());
            assertEquals(target.toRealPath(), FileManager.getDataDirectory());
            assertEquals(target.toRealPath().toString(), config.load().config().customPath());
            assertTrue(Files.isRegularFile(source.resolve("creditmanager.mv.db")));
            assertTrue(Files.isRegularFile(target.resolve("creditmanager.mv.db")));
            assertTrue(database.shutdown(Duration.ofSeconds(10)));
        }
    }

    @Test
    void repairingInvalidBootstrapConfigReinitializesExistingDatabaseWithoutOverwritingData() throws Exception {
        Path game = temporary.resolve("repair-game");
        Path dataRoot = game.resolve("CreditManagerLogs");
        Path configPath = temporary.resolve("repair-config").resolve("storage.json");
        StorageConfigManager config = new StorageConfigManager(configPath);
        byte[] invalid = "{ invalid-storage-config".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        UUID id = UUID.randomUUID();
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configurePrimary(dataRoot, null);
            DatabaseManager seed = new DatabaseManager(new DatabaseCoordinator());
            seed.initialize();
            assertTrue(seed.commitCreditMutation(new DatabaseManager.CreditMutation(
                    new CreditEntry(id, "config-repair", "alice", "bob", 44_000L, null, "must-survive"),
                    List.of(), List.of(), List.of())));
            assertTrue(seed.shutdown(Duration.ofSeconds(10)));
            FileManager.shutdown();
            Files.createDirectories(configPath.getParent());
            Files.write(configPath, invalid);
            StorageRootResolver.StorageLocation automatic = new StorageRootResolver().resolve(game, Map.of());
            scope.configure(dataRoot, automatic, FileManager.StorageAccessState.STORAGE_CONFIGURATION_INVALID);
            DatabaseManager recovering = new DatabaseManager(new DatabaseCoordinator());
            recovering.initialize();
            assertEquals(DatabaseManager.DatabaseAvailability.STORAGE_CONFIGURATION_INVALID,
                    recovering.availability());

            DatabaseManager.StorageConfigurationRepairResult result = recovering
                    .repairStorageConfiguration(config, game, Map.of());

            assertTrue(result.success(), result.message());
            assertNotNull(result.quarantinePath());
            assertArrayEquals(invalid, Files.readAllBytes(result.quarantinePath()));
            assertEquals(dataRoot.toRealPath(), result.activePath());
            assertTrue(recovering.isHealthy());
            assertNotEquals(DatabaseManager.DatabaseAvailability.STORAGE_CONFIGURATION_INVALID,
                    recovering.availability());
            assertEquals(id, recovering.loadRuntimeCreditState().credits().getFirst().getId());
            assertEquals("must-survive", recovering.loadRuntimeCreditState().credits().getFirst().getNote());
            assertEquals(StorageConfig.Mode.AUTO, config.load().config().mode());
            assertTrue(recovering.shutdown(Duration.ofSeconds(10)));
        }
    }

    @Test
    void repairingDirectoryBootstrapConfigReinitializesExistingDatabaseAndPreservesDirectory() throws Exception {
        Path game = temporary.resolve("directory-repair-game");
        Path dataRoot = game.resolve("CreditManagerLogs");
        Path configPath = temporary.resolve("directory-repair-config").resolve("storage.json");
        StorageConfigManager config = new StorageConfigManager(configPath);
        UUID id = UUID.randomUUID();
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configurePrimary(dataRoot, null);
            DatabaseManager seed = new DatabaseManager(new DatabaseCoordinator());
            seed.initialize();
            assertTrue(seed.commitCreditMutation(new DatabaseManager.CreditMutation(
                    new CreditEntry(id, "directory-config-repair", "alice", "bob", 45_000L, null,
                            "directory-data-must-survive"), List.of(), List.of(), List.of())));
            assertTrue(seed.shutdown(Duration.ofSeconds(10)));
            byte[] identityBefore = Files.readAllBytes(dataRoot.resolve("storage_identity.json"));
            FileManager.shutdown();
            Files.createDirectories(configPath);
            Path sentinel = configPath.resolve("nested-user-data.txt");
            Files.writeString(sentinel, "directory-must-survive");
            StorageRootResolver.StorageLocation automatic = new StorageRootResolver().resolve(game, Map.of());
            scope.configure(dataRoot, automatic, FileManager.StorageAccessState.STORAGE_CONFIGURATION_INVALID);
            DatabaseManager recovering = new DatabaseManager(new DatabaseCoordinator());
            recovering.initialize();

            DatabaseManager.StorageConfigurationRepairResult result = recovering
                    .repairStorageConfiguration(config, game, Map.of());

            assertTrue(result.success(), result.message());
            assertNotNull(result.quarantinePath());
            assertTrue(Files.isDirectory(result.quarantinePath(), java.nio.file.LinkOption.NOFOLLOW_LINKS));
            assertEquals("directory-must-survive",
                    Files.readString(result.quarantinePath().resolve(sentinel.getFileName())));
            assertArrayEquals(identityBefore, Files.readAllBytes(dataRoot.resolve("storage_identity.json")));
            assertEquals(dataRoot.toRealPath(), result.activePath());
            assertTrue(recovering.isHealthy());
            assertEquals(id, recovering.loadRuntimeCreditState().credits().getFirst().getId());
            assertEquals("directory-data-must-survive",
                    recovering.loadRuntimeCreditState().credits().getFirst().getNote());
            assertEquals(StorageConfig.Mode.AUTO, config.load().config().mode());
            assertTrue(recovering.shutdown(Duration.ofSeconds(10)));
        }
    }

    @Test
    void repairingSymlinkBootstrapConfigDoesNotFollowTargetAndPreservesExistingDatabase() throws Exception {
        Path game = temporary.resolve("symlink-repair-game");
        Path dataRoot = game.resolve("CreditManagerLogs");
        Path configPath = temporary.resolve("symlink-repair-config").resolve("storage.json");
        Path externalTarget = temporary.resolve("external-storage-config-target.json");
        byte[] targetContents = "external-target-must-not-change".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(externalTarget, targetContents);
        Files.createDirectories(configPath.getParent());
        Path relativeTarget = configPath.getParent().relativize(externalTarget);
        try {
            Files.createSymbolicLink(configPath, relativeTarget);
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException exception) {
            Assumptions.assumeTrue(false, "Symbolic links are unavailable: " + exception.getMessage());
        }
        StorageConfigManager config = new StorageConfigManager(configPath);
        UUID id = UUID.randomUUID();
        try (StorageTestScope scope = new StorageTestScope()) {
            scope.configurePrimary(dataRoot, null);
            DatabaseManager seed = new DatabaseManager(new DatabaseCoordinator());
            seed.initialize();
            assertTrue(seed.commitCreditMutation(new DatabaseManager.CreditMutation(
                    new CreditEntry(id, "symlink-config-repair", "alice", "bob", 46_000L, null,
                            "symlink-data-must-survive"), List.of(), List.of(), List.of())));
            assertTrue(seed.shutdown(Duration.ofSeconds(10)));
            byte[] identityBefore = Files.readAllBytes(dataRoot.resolve("storage_identity.json"));
            FileManager.shutdown();
            StorageRootResolver.StorageLocation automatic = new StorageRootResolver().resolve(game, Map.of());
            scope.configure(dataRoot, automatic, FileManager.StorageAccessState.STORAGE_CONFIGURATION_INVALID);
            DatabaseManager recovering = new DatabaseManager(new DatabaseCoordinator());
            recovering.initialize();

            DatabaseManager.StorageConfigurationRepairResult result = recovering
                    .repairStorageConfiguration(config, game, Map.of());

            assertTrue(result.success(), result.message());
            assertNotNull(result.quarantinePath());
            assertTrue(Files.isSymbolicLink(result.quarantinePath()));
            assertEquals(relativeTarget, Files.readSymbolicLink(result.quarantinePath()));
            assertArrayEquals(targetContents, Files.readAllBytes(externalTarget));
            assertArrayEquals(identityBefore, Files.readAllBytes(dataRoot.resolve("storage_identity.json")));
            assertEquals(dataRoot.toRealPath(), result.activePath());
            assertTrue(recovering.isHealthy());
            assertEquals(id, recovering.loadRuntimeCreditState().credits().getFirst().getId());
            assertEquals("symlink-data-must-survive",
                    recovering.loadRuntimeCreditState().credits().getFirst().getNote());
            assertEquals(StorageConfig.Mode.AUTO, config.load().config().mode());
            assertTrue(recovering.shutdown(Duration.ofSeconds(10)));
        }
    }

    @Test
    void invalidConfigurationCannotBypassQuarantineThroughOrdinaryStorageApply() throws Exception {
        Path game = temporary.resolve("invalid-apply-game");
        Path configPath = temporary.resolve("invalid-apply-config").resolve("storage.json");
        Path target = temporary.resolve("must-not-be-prepared");
        Files.createDirectories(configPath.getParent());
        byte[] invalid = "invalid-before-direct-apply".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(configPath, invalid);
        StorageConfigManager config = new StorageConfigManager(configPath);
        try (StorageTestScope ignored = new StorageTestScope()) {
            FileManager.initialize(config, game, Map.of());
            DatabaseManager database = new DatabaseManager(new DatabaseCoordinator());
            database.initialize();

            DatabaseManager.StorageChangeResult result = database.applyStorageConfiguration(
                    StorageConfig.custom(target.toString()), config, game, Map.of());

            assertFalse(result.success());
            assertEquals(FileManager.StorageAccessState.STORAGE_CONFIGURATION_INVALID, result.storageState());
            assertTrue(result.message().contains("quarantänisiert"));
            assertArrayEquals(invalid, Files.readAllBytes(configPath));
            assertFalse(Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS));
            assertEquals(DatabaseManager.DatabaseAvailability.STORAGE_CONFIGURATION_INVALID,
                    database.availability());
        }
    }
}
