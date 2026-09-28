package op.creditmanager.client.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class StorageConfigManagerTest {
    @TempDir Path temporary;

    @Test
    void missingConfigurationUsesAutoWithoutDatabase() {
        Path config = temporary.resolve("config").resolve("storage.json");
        StorageConfigManager manager = new StorageConfigManager(config);

        StorageConfigManager.LoadResult loaded = manager.load();

        assertTrue(loaded.valid());
        assertTrue(loaded.missing());
        assertEquals(StorageConfig.Mode.AUTO, loaded.config().mode());
        assertFalse(Files.exists(temporary.resolve("creditmanager.mv.db")));
    }

    @Test
    void customAbsolutePathPersistsAndReloadsWithoutDatabase() throws Exception {
        Path config = temporary.resolve("config").resolve("storage.json");
        Path custom = temporary.resolve("persistent-data");
        StorageConfigManager manager = new StorageConfigManager(config);

        StorageConfigManager.SaveResult saved = manager.save(StorageConfig.custom(custom.toString()));
        StorageConfigManager.LoadResult loaded = manager.load();

        assertTrue(saved.success(), saved.message());
        assertTrue(loaded.valid());
        assertFalse(loaded.missing());
        assertEquals(StorageConfig.Mode.CUSTOM, loaded.config().mode());
        assertEquals(custom.toRealPath().toString(), loaded.config().customPath());
        assertFalse(Files.exists(custom.resolve("creditmanager.mv.db")));
    }

    @Test
    void relativeRootAndRegularFilePathsAreRejected() throws Exception {
        StorageConfigManager manager = new StorageConfigManager(temporary.resolve("storage.json"));
        Path file = temporary.resolve("not-a-directory");
        Files.writeString(file, "content");

        assertFalse(manager.validate(StorageConfig.custom("relative/path")).success());
        assertFalse(manager.validate(StorageConfig.custom(file.toString())).success());
        assertFalse(manager.validate(StorageConfig.custom(file.getRoot().toString())).success());
    }

    @Test
    void corruptConfigurationIsPreservedAndNeverSilentlyReplaced() throws Exception {
        Path config = temporary.resolve("config").resolve("storage.json");
        Files.createDirectories(config.getParent());
        byte[] original = "{ broken storage config".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(config, original);
        StorageConfigManager manager = new StorageConfigManager(config);

        StorageConfigManager.LoadResult loaded = manager.load();

        assertFalse(loaded.valid());
        assertArrayEquals(original, Files.readAllBytes(config));
        assertNotNull(loaded.preservedCopy());
        assertArrayEquals(original, Files.readAllBytes(loaded.preservedCopy()));
        StorageConfigManager.SaveResult replacement = manager.save(StorageConfig.auto());
        assertFalse(replacement.success());
        assertTrue(replacement.message().contains("quarantänisiert"));
        assertArrayEquals(original, Files.readAllBytes(config));
    }

    @Test
    void failedAtomicCommitKeepsPreviousConfiguration() throws Exception {
        Path config = temporary.resolve("config").resolve("storage.json");
        Path first = temporary.resolve("first");
        Path second = temporary.resolve("second");
        StorageConfigManager initial = new StorageConfigManager(config);
        assertTrue(initial.save(StorageConfig.custom(first.toString())).success());
        byte[] before = Files.readAllBytes(config);
        StorageConfigManager failing = new StorageConfigManager(config, new StoragePathValidator(),
                (source, target) -> { throw new IOException("injected move failure"); });

        StorageConfigManager.SaveResult result = failing.save(StorageConfig.custom(second.toString()));

        assertFalse(result.success());
        assertArrayEquals(before, Files.readAllBytes(config));
        assertEquals(first.toRealPath().toString(), initial.load().config().customPath());
    }

    @Test
    void uncertainCommitAfterReplacementAtomicallyRestoresPreviousConfiguration() throws Exception {
        Path config = temporary.resolve("config").resolve("storage.json");
        Path first = temporary.resolve("first-after-replace");
        Path second = temporary.resolve("second-after-replace");
        StorageConfigManager initial = new StorageConfigManager(config);
        assertTrue(initial.save(StorageConfig.custom(first.toString())).success());
        byte[] before = Files.readAllBytes(config);
        StorageConfigManager uncertain = new StorageConfigManager(config, new StoragePathValidator(),
                (source, target) -> {
                    Files.move(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    throw new IOException("injected uncertain commit");
                });

        StorageConfigManager.SaveResult result = uncertain.save(StorageConfig.custom(second.toString()));

        assertFalse(result.success());
        assertTrue(result.message().contains("wiederhergestellt"), result.message());
        assertArrayEquals(before, Files.readAllBytes(config));
        assertEquals(first.toRealPath().toString(), initial.load().config().customPath());
    }

    @Test
    void invalidJsonIsQuarantinedBeforeSafeAutoConfigurationIsCreated() throws Exception {
        Path config = temporary.resolve("invalid-json").resolve("storage.json");
        Files.createDirectories(config.getParent());
        byte[] original = "{ definitely-not-json".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(config, original);
        StorageConfigManager manager = new StorageConfigManager(config);

        StorageConfigManager.RepairResult repaired = manager.repairInvalidConfiguration();

        assertTrue(repaired.success(), repaired.message());
        assertTrue(repaired.repaired());
        assertNotNull(repaired.quarantinePath());
        assertTrue(repaired.quarantinePath().getFileName().toString().startsWith("storage.json.invalid-"));
        assertArrayEquals(original, Files.readAllBytes(repaired.quarantinePath()));
        StorageConfigManager.LoadResult loaded = manager.load();
        assertTrue(loaded.valid(), loaded.message());
        assertFalse(loaded.missing());
        assertEquals(StorageConfig.Mode.AUTO, loaded.config().mode());
        long beforeSecondRepair;
        try (Stream<Path> siblings = Files.list(config.getParent())) {
            beforeSecondRepair = siblings.filter(path -> path.getFileName().toString().startsWith("storage.json.invalid-"))
                    .count();
        }
        StorageConfigManager.RepairResult repeated = manager.repairInvalidConfiguration();
        assertTrue(repeated.success());
        assertFalse(repeated.repaired());
        try (Stream<Path> siblings = Files.list(config.getParent())) {
            assertEquals(beforeSecondRepair, siblings
                    .filter(path -> path.getFileName().toString().startsWith("storage.json.invalid-")).count());
        }
    }

    @Test
    void directoryConfigEntryIsMovedWholeToQuarantine() throws Exception {
        Path config = temporary.resolve("directory-entry").resolve("storage.json");
        Files.createDirectories(config);
        Files.writeString(config.resolve("preserved.txt"), "keep-directory-content");
        StorageConfigManager manager = new StorageConfigManager(config);

        StorageConfigManager.RepairResult repaired = manager.repairInvalidConfiguration();

        assertTrue(repaired.success(), repaired.message());
        assertTrue(Files.isDirectory(repaired.quarantinePath(), java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertEquals("keep-directory-content", Files.readString(repaired.quarantinePath().resolve("preserved.txt")));
        assertTrue(Files.isRegularFile(config, java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertEquals(StorageConfig.Mode.AUTO, manager.load().config().mode());
    }

    @Test
    void symbolicLinkEntryIsQuarantinedWithoutFollowingItsTarget() throws Exception {
        Path root = temporary.resolve("symlink-entry");
        Files.createDirectories(root);
        Path target = root.resolve("outside-target.json");
        byte[] targetContents = "do-not-touch-target".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(target, targetContents);
        Path config = root.resolve("storage.json");
        try {
            Files.createSymbolicLink(config, target.getFileName());
        } catch (IOException | UnsupportedOperationException | SecurityException exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic links are unavailable: " + exception);
        }
        StorageConfigManager manager = new StorageConfigManager(config);

        StorageConfigManager.RepairResult repaired = manager.repairInvalidConfiguration();

        assertTrue(repaired.success(), repaired.message());
        assertTrue(Files.isSymbolicLink(repaired.quarantinePath()));
        assertEquals(target.getFileName(), Files.readSymbolicLink(repaired.quarantinePath()));
        assertArrayEquals(targetContents, Files.readAllBytes(target));
        assertTrue(Files.isRegularFile(config, java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertFalse(Files.isSymbolicLink(config));
        assertEquals(StorageConfig.Mode.AUTO, manager.load().config().mode());
    }

    @Test
    void quarantineFailureLeavesInvalidEntryUntouchedAndFailsClosed() throws Exception {
        Path config = temporary.resolve("quarantine-failure").resolve("storage.json");
        Files.createDirectories(config.getParent());
        byte[] original = "not-json-and-must-remain".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(config, original);
        StorageConfigManager manager = new StorageConfigManager(config, new StoragePathValidator(),
                (source, target) -> Files.move(source, target, StandardCopyOption.REPLACE_EXISTING),
                (source, target) -> { throw new IOException("injected quarantine failure"); });

        StorageConfigManager.RepairResult repaired = manager.repairInvalidConfiguration();

        assertFalse(repaired.success());
        assertArrayEquals(original, Files.readAllBytes(config));
        assertFalse(manager.load().valid());
        assertFalse(Files.exists(config.resolveSibling("storage.json.repair-pending"),
                java.nio.file.LinkOption.NOFOLLOW_LINKS));
        try (Stream<Path> siblings = Files.list(config.getParent())) {
            assertTrue(siblings.noneMatch(path -> path.getFileName().toString().contains("repair-auto")));
        }
    }

    @Test
    void uncertainQuarantineMoveRestoresOriginalEntryWithoutOverwrite() throws Exception {
        Path config = temporary.resolve("uncertain-quarantine").resolve("storage.json");
        Files.createDirectories(config.getParent());
        byte[] original = "invalid-but-preserved-after-uncertain-move"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(config, original);
        StorageConfigManager manager = new StorageConfigManager(config, new StoragePathValidator(),
                (source, target) -> Files.move(source, target, StandardCopyOption.REPLACE_EXISTING),
                (source, target) -> {
                    Files.move(source, target);
                    throw new IOException("injected failure after quarantine move");
                });

        StorageConfigManager.RepairResult repaired = manager.repairInvalidConfiguration();

        assertFalse(repaired.success());
        assertArrayEquals(original, Files.readAllBytes(config));
        assertFalse(Files.exists(repaired.quarantinePath(), java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertFalse(Files.exists(config.resolveSibling("storage.json.repair-pending"),
                java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertFalse(manager.load().valid());
    }

    @Test
    void oversizedInvalidConfigRemainsIntactAndCanBeQuarantinedWithoutReplacement() throws Exception {
        Path config = temporary.resolve("oversized").resolve("storage.json");
        Files.createDirectories(config.getParent());
        byte[] original = new byte[80_000];
        java.util.Arrays.fill(original, (byte) 'x');
        Files.write(config, original);
        StorageConfigManager manager = new StorageConfigManager(config);

        StorageConfigManager.LoadResult loaded = manager.load();
        assertFalse(loaded.valid());
        assertArrayEquals(original, Files.readAllBytes(config));

        StorageConfigManager.RepairResult repaired = manager.repairInvalidConfiguration();

        assertTrue(repaired.success(), repaired.message());
        assertEquals(original.length, Files.size(repaired.quarantinePath()));
        assertArrayEquals(original, Files.readAllBytes(repaired.quarantinePath()));
        assertEquals(StorageConfig.Mode.AUTO, manager.load().config().mode());
    }
}
