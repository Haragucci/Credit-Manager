package op.creditmanager.client.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

public final class BackupMirrorPathResolver {
    private final PathIdentityService identities = new PathIdentityService();

    public Resolution resolve(Path primaryRoot, StorageRootResolver.StorageLocation location) {
        Path base = new PlatformDirectories().mirrorBase(System.getProperty("os.name"), System.getenv(),
                System.getProperty("user.home", ""));
        return resolve(primaryRoot, location, null, null, base);
    }

    public Resolution resolve(Path primaryRoot, StorageRootResolver.StorageLocation location,
                              String appData, String userHome, Path customBase) {
        if (primaryRoot == null || location == null || !location.resolved()) {
            return Resolution.disabled("primary storage is unresolved");
        }
        Path base;
        try {
            if (customBase != null) {
                base = customBase.toAbsolutePath().normalize();
            } else if (appData != null && !appData.isBlank()) {
                base = Path.of(appData).toAbsolutePath().normalize().resolve("CreditManager").resolve("BackupMirror");
            } else if (userHome != null && !userHome.isBlank()) {
                base = Path.of(userHome).toAbsolutePath().normalize().resolve(".creditmanager").resolve("BackupMirror");
            } else {
                return Resolution.disabled("no stable user data directory is available");
            }
        } catch (RuntimeException exception) {
            return Resolution.disabled("mirror base path is invalid");
        }
        Path normalizedPrimary = primaryRoot.toAbsolutePath().normalize();
        String keyMaterial = location.instanceKey() + '|' + normalizedPrimary;
        Path candidate = base.resolve(hash(keyMaterial)).toAbsolutePath().normalize();
        List<Path> forbidden = new ArrayList<>();
        forbidden.add(normalizedPrimary);
        if (normalizedPrimary.getParent() != null) forbidden.add(normalizedPrimary.getParent());
        if (location.legacyRoot() != null) {
            Path legacy = location.legacyRoot().toAbsolutePath().normalize();
            forbidden.add(legacy);
            if (legacy.getParent() != null) forbidden.add(legacy.getParent());
        }
        try {
            Path physicalCandidate = identities.physicalPath(candidate);
            for (Path path : forbidden) {
                if (identities.overlaps(physicalCandidate, path)) {
                    return Resolution.disabled("mirror path overlaps primary, instance, or overlay storage");
                }
            }
            var primaryStore = fileStoreFor(normalizedPrimary);
            var mirrorStore = fileStoreFor(physicalCandidate);
            boolean separate = !primaryStore.name().equals(mirrorStore.name())
                    || !primaryStore.type().equals(mirrorStore.type());
            VolumeStatus status = separate ? VolumeStatus.INDEPENDENT_VOLUME : VolumeStatus.SAME_OR_UNKNOWN_VOLUME;
            return new Resolution(physicalCandidate, true,
                    separate ? "Mirror auf getrenntem Volume." : "Mirror auf gleichem oder nicht sicher unterscheidbarem Volume.", status);
        } catch (IOException exception) {
            return Resolution.disabled("mirror path could not be canonicalized safely");
        }
    }

    private java.nio.file.FileStore fileStoreFor(Path path) throws IOException {
        Path existing = path.toAbsolutePath().normalize();
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
        if (existing == null) throw new IOException("path has no existing ancestor");
        return Files.getFileStore(existing.toRealPath());
    }

    private String hash(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8))).substring(0, 32);
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public enum VolumeStatus { INDEPENDENT_VOLUME, SAME_OR_UNKNOWN_VOLUME, UNAVAILABLE }

    public record Resolution(Path root, boolean enabled, String reason, VolumeStatus volumeStatus) {
        private static Resolution disabled(String reason) {
            return new Resolution(null, false, reason, VolumeStatus.UNAVAILABLE);
        }
    }
}
