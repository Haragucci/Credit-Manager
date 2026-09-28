package op.creditmanager.client.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StorageRootResolverTest {
    @TempDir Path temporary;
    private final StorageRootResolver resolver = new StorageRootResolver();

    @Test
    void standardFabricKeepsPersistentGameDirectory() {
        Path gameDir = temporary.resolve("minecraft");

        StorageRootResolver.StorageLocation location = resolver.resolve(gameDir, Map.of());

        assertTrue(location.resolved());
        assertEquals(StorageRootResolver.StorageEnvironment.STANDARD, location.environment());
        assertEquals(gameDir.toAbsolutePath().resolve("CreditManagerLogs"), location.canonicalRoot());
        assertNull(location.legacyRoot());
    }

    @Test
    void labymodSignalsResolveOutsideOverlay() {
        Path instance = temporary.resolve("LabyMod").resolve("instances").resolve("opsucht-instance");
        Path overlay = instance.resolve("overlay");
        Map<String, String> properties = Map.of(
                "net.labymod.launcher", "true",
                "net.labymod.mod-pack-id", "opsucht",
                "net.labymod.addons-dir", instance.resolve("addons").toString(),
                "net.labymod.fabric-dir", instance.resolve("loader").resolve("fabric").toString()
        );

        StorageRootResolver.StorageLocation location = resolver.resolve(overlay, properties);

        assertTrue(location.resolved());
        assertEquals(StorageRootResolver.StorageEnvironment.LABYMOD, location.environment());
        assertEquals(instance.resolve("CreditManagerLogs").toAbsolutePath(), location.canonicalRoot());
        assertEquals(overlay.resolve("CreditManagerLogs").toAbsolutePath(), location.legacyRoot());
        assertFalse(location.canonicalRoot().startsWith(overlay));
        assertEquals(StorageRootResolver.ResolutionSource.CROSS_VALIDATED, location.source());
    }

    @Test
    void stableMinecraftGameDirectoryIgnoresUnrelatedGlobalLabymodAddons() throws Exception {
        Path gameDir = temporary.resolve("AppData").resolve("Roaming").resolve(".minecraft");
        Path globalAddons = temporary.resolve("LabyMod").resolve("global addons").resolve("addons");
        Files.createDirectories(gameDir);
        Files.createDirectories(globalAddons);

        StorageRootResolver.StorageLocation location = resolver.resolve(gameDir, Map.of(
                "net.labymod.launcher", "true",
                "net.labymod.mod-pack-id", "pack-id",
                "net.labymod.addons-dir", globalAddons.toString()));

        assertTrue(location.resolved());
        assertEquals(StorageRootResolver.StorageEnvironment.STANDARD, location.environment());
        assertEquals(StorageRootResolver.ResolutionSource.STANDARD_GAME_DIR, location.source());
        assertEquals(gameDir.resolve("CreditManagerLogs"), location.canonicalRoot());
        assertTrue(location.signals().containsAll(List.of("addons-dir", "launcher", "mod-pack-id")));
        assertEquals(StorageRootResolver.EvidenceStatus.IGNORED, location.evidence().stream()
                .filter(item -> item.name().equals("addons-dir")).findFirst().orElseThrow().status());
    }

    @Test
    void modPackMetadataAloneDoesNotInvalidateNormalGameDirectory() {
        Path gameDir = temporary.resolve(".minecraft");

        StorageRootResolver.StorageLocation location = resolver.resolve(gameDir,
                Map.of("net.labymod.mod-pack-id", "pack-id"));

        assertTrue(location.resolved());
        assertEquals(StorageRootResolver.ResolutionSource.STANDARD_GAME_DIR, location.source());
        assertEquals(gameDir.resolve("CreditManagerLogs"), location.canonicalRoot());
    }

    @Test
    void missingGlobalAddonsDirectoryAndUnicodeGameDirectoryRemainIndependent() {
        Path gameDir = temporary.resolve("Spiele ü 🎮").resolve(".minecraft");
        Path missingAddons = temporary.resolve("LabyMod global").resolve("addons");

        StorageRootResolver.StorageLocation location = resolver.resolve(gameDir, Map.of(
                "net.labymod.launcher", "true",
                "net.labymod.mod-pack-id", "pack-id",
                "net.labymod.addons-dir", missingAddons.toString()));

        assertTrue(location.resolved());
        assertEquals(gameDir.resolve("CreditManagerLogs"), location.canonicalRoot());
        assertEquals(StorageRootResolver.EvidenceStatus.IGNORED, location.evidence().stream()
                .filter(item -> item.name().equals("addons-dir")).findFirst().orElseThrow().status());
    }

    @Test
    void unrelatedAddonsOnAnotherWindowsVolumeDoNotOverrideGameDirectory() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase().contains("win"));
        Path gameDir = temporary.resolve(".minecraft");
        String currentVolume = gameDir.toAbsolutePath().getRoot().toString().substring(0, 1);
        String otherVolume = currentVolume.equalsIgnoreCase("D") ? "E" : "D";
        Path addons = Path.of(otherVolume + ":\\LabyMod\\global\\addons");

        StorageRootResolver.StorageLocation location = resolver.resolve(gameDir, Map.of(
                "net.labymod.launcher", "true",
                "net.labymod.mod-pack-id", "pack-id",
                "net.labymod.addons-dir", addons.toString()));

        assertTrue(location.resolved());
        assertEquals(StorageRootResolver.ResolutionSource.STANDARD_GAME_DIR, location.source());
        assertEquals(gameDir.resolve("CreditManagerLogs"), location.canonicalRoot());
    }

    @Test
    void directLabymodInstanceGameDirectoryResolvesCanonicalAndLegacyRoots() {
        Path instance = temporary.resolve("LabyMod").resolve("instances").resolve("5a61af71-b4a8-4d78-a862-42ea34098274");

        StorageRootResolver.StorageLocation location = resolver.resolve(instance, Map.of());

        assertTrue(location.resolved());
        assertEquals(StorageRootResolver.StorageEnvironment.LABYMOD, location.environment());
        assertEquals(instance.resolve("CreditManagerLogs").toAbsolutePath(), location.canonicalRoot());
        assertEquals(instance.resolve("overlay").resolve("CreditManagerLogs").toAbsolutePath(), location.legacyRoot());
        assertEquals(StorageRootResolver.ResolutionSource.INSTANCE_GAME_DIR, location.source());
        assertEquals(List.of("instance-gameDir"), location.signals());
    }

    @Test
    void directInstanceAndMatchingPropertiesAreCrossValidated() {
        Path instance = temporary.resolve("LabyMod").resolve("instances").resolve("opsucht-instance");
        Map<String, String> properties = Map.of(
                "net.labymod.launcher", "true",
                "net.labymod.mod-pack-id", "opsucht",
                "net.labymod.addons-dir", instance.resolve("addons").toString(),
                "net.labymod.fabric-dir", instance.resolve("loader").resolve("fabric").toString()
        );

        StorageRootResolver.StorageLocation location = resolver.resolve(instance, properties);

        assertTrue(location.resolved());
        assertEquals(StorageRootResolver.StorageEnvironment.LABYMOD, location.environment());
        assertEquals(instance.resolve("CreditManagerLogs").toAbsolutePath(), location.canonicalRoot());
        assertEquals(instance.resolve("overlay").resolve("CreditManagerLogs").toAbsolutePath(), location.legacyRoot());
        assertEquals(StorageRootResolver.ResolutionSource.CROSS_VALIDATED, location.source());
        assertTrue(location.signals().containsAll(List.of("addons-dir", "fabric-dir", "instance-gameDir")));
    }

    @Test
    void directInstanceAndConflictingPropertyFailClosed() {
        Path first = temporary.resolve("LabyMod").resolve("instances").resolve("first");
        Path second = temporary.resolve("LabyMod").resolve("instances").resolve("second");
        Map<String, String> properties = Map.of(
                "net.labymod.launcher", "true",
                "net.labymod.addons-dir", second.resolve("addons").toString()
        );

        StorageRootResolver.StorageLocation location = resolver.resolve(first, properties);

        assertFalse(location.resolved());
        assertEquals(StorageRootResolver.StorageEnvironment.LABYMOD, location.environment());
        assertEquals(StorageRootResolver.ResolutionSource.AMBIGUOUS, location.source());
        assertTrue(location.signals().containsAll(List.of("addons-dir", "instance-gameDir")));
    }

    @Test
    void launcherSignalAcceptsDirectInstanceLayoutWithoutLabymodDirectoryName() {
        Path instance = temporary.resolve("custom-launcher").resolve("instances").resolve("instance-id");

        StorageRootResolver.StorageLocation location = resolver.resolve(instance,
                Map.of("net.labymod.launcher", "true"));

        assertTrue(location.resolved());
        assertEquals(StorageRootResolver.StorageEnvironment.LABYMOD, location.environment());
        assertEquals(StorageRootResolver.ResolutionSource.INSTANCE_GAME_DIR, location.source());
    }

    @Test
    void conflictingLabymodSignalsFailClosed() {
        Path first = temporary.resolve("LabyMod").resolve("instances").resolve("first");
        Path second = temporary.resolve("LabyMod").resolve("instances").resolve("second");
        Map<String, String> properties = Map.of(
                "net.labymod.launcher", "true",
                "net.labymod.addons-dir", first.resolve("addons").toString(),
                "net.labymod.fabric-dir", second.resolve("loader").resolve("fabric").toString()
        );

        StorageRootResolver.StorageLocation location = resolver.resolve(first.resolve("overlay"), properties);

        assertFalse(location.resolved());
        assertEquals(StorageRootResolver.ResolutionSource.AMBIGUOUS, location.source());
        assertEquals(StorageRootResolver.StorageEnvironment.LABYMOD, location.environment());
    }

    @Test
    void launcherMetadataDoesNotInvalidateNormalGameDirectory() {
        StorageRootResolver.StorageLocation location = resolver.resolve(temporary.resolve("unknown-game"),
                Map.of("net.labymod.launcher", "true"));

        assertTrue(location.resolved());
        assertEquals(StorageRootResolver.ResolutionSource.STANDARD_GAME_DIR, location.source());
        assertEquals(StorageRootResolver.EvidenceStatus.ADVISORY, location.evidence().stream()
                .filter(item -> item.name().equals("launcher")).findFirst().orElseThrow().status());
    }

    @Test
    void malformedGlobalLabymodPropertyDoesNotInvalidateNormalGameDirectory() {
        StorageRootResolver.StorageLocation location = resolver.resolve(temporary.resolve("unknown-game"),
                Map.of("net.labymod.launcher", "true", "net.labymod.addons-dir", "bad\u0000path"));

        assertTrue(location.resolved());
        assertEquals(StorageRootResolver.ResolutionSource.STANDARD_GAME_DIR, location.source());
        assertEquals(StorageRootResolver.EvidenceStatus.INVALID, location.evidence().stream()
                .filter(item -> item.name().equals("addons-dir")).findFirst().orElseThrow().status());
    }

    @Test
    void unverifiedOverlayWithLauncherMetadataStillFailsClosed() {
        Path overlay = temporary.resolve("unknown-launcher").resolve("overlay");

        StorageRootResolver.StorageLocation location = resolver.resolve(overlay,
                Map.of("net.labymod.launcher", "true"));

        assertFalse(location.resolved());
        assertEquals(StorageRootResolver.ResolutionSource.AMBIGUOUS, location.source());
    }

    @Test
    void physicalAndSymbolicAliasesOfTheSameInstanceCrossValidate() throws Exception {
        Path instances = temporary.resolve("LabyMod").resolve("instances");
        Path physical = instances.resolve("physical-instance");
        Files.createDirectories(physical.resolve("addons"));
        Path alias = instances.resolve("alias-instance");
        try {
            Files.createSymbolicLink(alias, physical);
        } catch (IOException | UnsupportedOperationException | SecurityException exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Directory symbolic links are unavailable: " + exception);
        }

        StorageRootResolver.StorageLocation location = resolver.resolve(alias, Map.of(
                "net.labymod.launcher", "true",
                "net.labymod.addons-dir", physical.resolve("addons").toString()));

        assertTrue(location.resolved());
        assertEquals(StorageRootResolver.ResolutionSource.CROSS_VALIDATED, location.source());
        assertEquals(physical.toRealPath().resolve("CreditManagerLogs"), location.canonicalRoot());
    }
}
