package op.creditmanager.client.storage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class StorageRootResolver {
    private final PathIdentityService identities = new PathIdentityService();

    public StorageLocation resolve(Path gameDirectory, Map<String, String> properties) {
        Path gameDir = normalize(gameDirectory);
        Map<String, String> values = properties == null ? Map.of() : properties;
        boolean launcher = present(values, "net.labymod.launcher");
        boolean modPack = present(values, "net.labymod.mod-pack-id");
        Path directInstance = instanceGameDirRoot(gameDir, launcher || modPack);
        Path overlayParent = named(gameDir, "overlay") ? gameDir.getParent() : null;
        Path overlayInstance = overlayParent != null && instanceGameDirRoot(overlayParent, launcher || modPack) != null
                ? overlayParent : null;
        Path instanceRoot = overlayInstance != null ? overlayInstance : directInstance;
        boolean unsafeOverlay = overlayParent != null && instanceRoot == null && (launcher || modPack);
        Path selected;
        try {
            selected = identities.physicalPath(instanceRoot == null ? gameDir : instanceRoot);
        } catch (IOException | SecurityException exception) {
            Path candidate = normalize(instanceRoot == null ? gameDir : instanceRoot);
            return new StorageLocation(candidate.resolve("CreditManagerLogs"), null,
                    instanceRoot == null ? StorageEnvironment.STANDARD : StorageEnvironment.LABYMOD,
                    instanceRoot == null ? gameDir.toString() : instanceKey(instanceRoot, values),
                    ResolutionSource.AMBIGUOUS, false, List.of("gameDir"),
                    List.of(new StorageSignalEvidence("gameDir", EvidenceStatus.INVALID, Confidence.HIGH,
                            candidate, "physische Identität des Spielordners nicht sicher auflösbar")));
        }
        List<String> signals = new ArrayList<>();
        List<StorageSignalEvidence> evidence = new ArrayList<>();
        if (instanceRoot == null) signals.add("gameDir");
        evidence.add(new StorageSignalEvidence("gameDir", EvidenceStatus.SELECTED, Confidence.HIGH,
                selected, instanceRoot == null ? "stabiler Fabric-Spielordner" : "verifizierte Instanzstruktur"));
        boolean corroborated = false;
        boolean conflicting = false;
        if (present(values, "net.labymod.addons-dir")) {
            signals.add("addons-dir");
            StorageSignalEvidence result = pathEvidence("addons-dir",
                    parentOfNamedDirectory(values.get("net.labymod.addons-dir"), "addons", 1),
                    selected, instanceRoot != null);
            evidence.add(result);
            corroborated |= result.status() == EvidenceStatus.CORROBORATING;
            conflicting |= result.status() == EvidenceStatus.CONFLICTING;
        }
        if (present(values, "net.labymod.fabric-dir")) {
            signals.add("fabric-dir");
            StorageSignalEvidence result = pathEvidence("fabric-dir", fabricRoot(values.get("net.labymod.fabric-dir")),
                    selected, instanceRoot != null);
            evidence.add(result);
            corroborated |= result.status() == EvidenceStatus.CORROBORATING;
            conflicting |= result.status() == EvidenceStatus.CONFLICTING;
        }
        if (overlayInstance != null) signals.add("overlay-gameDir");
        else if (directInstance != null) signals.add("instance-gameDir");
        if (launcher) {
            signals.add("launcher");
            evidence.add(new StorageSignalEvidence("launcher", EvidenceStatus.ADVISORY, Confidence.ADVISORY,
                    null, "Launcher-Metadatum ohne Storage-Root"));
        }
        if (modPack) {
            signals.add("mod-pack-id");
            evidence.add(new StorageSignalEvidence("mod-pack-id", EvidenceStatus.ADVISORY, Confidence.ADVISORY,
                    null, "Pack-Metadatum ohne Storage-Root"));
        }
        Path legacy = instanceRoot == null ? null : selected.resolve("overlay").resolve("CreditManagerLogs");
        if (conflicting || unsafeOverlay) {
            if (unsafeOverlay) {
                evidence.add(new StorageSignalEvidence("overlay-gameDir", EvidenceStatus.INVALID, Confidence.HIGH,
                        null, "Overlay ohne verifizierbare persistente Instanzwurzel"));
            }
            return new StorageLocation(selected.resolve("CreditManagerLogs"), legacy,
                    instanceRoot == null ? StorageEnvironment.STANDARD : StorageEnvironment.LABYMOD,
                    instanceKey(instanceRoot, values), ResolutionSource.AMBIGUOUS, false,
                    List.copyOf(signals), List.copyOf(evidence));
        }
        ResolutionSource source = instanceRoot == null ? ResolutionSource.STANDARD_GAME_DIR
                : corroborated ? ResolutionSource.CROSS_VALIDATED
                : overlayInstance != null ? ResolutionSource.OVERLAY_GAME_DIR : ResolutionSource.INSTANCE_GAME_DIR;
        return new StorageLocation(selected.resolve("CreditManagerLogs"), legacy,
                instanceRoot == null ? StorageEnvironment.STANDARD : StorageEnvironment.LABYMOD,
                instanceRoot == null ? gameDir.toString() : instanceKey(instanceRoot, values),
                source, true, List.copyOf(signals), List.copyOf(evidence));
    }

    public StorageLocation resolve(Path gameDirectory) {
        return resolve(gameDirectory, systemProperties());
    }

    private Map<String, String> systemProperties() {
        return Map.of(
                "net.labymod.launcher", System.getProperty("net.labymod.launcher", ""),
                "net.labymod.mod-pack-id", System.getProperty("net.labymod.mod-pack-id", ""),
                "net.labymod.addons-dir", System.getProperty("net.labymod.addons-dir", ""),
                "net.labymod.fabric-dir", System.getProperty("net.labymod.fabric-dir", "")
        );
    }

    private StorageSignalEvidence pathEvidence(String name, Path candidate, Path selected, boolean instanceTopology) {
        if (candidate == null) {
            return new StorageSignalEvidence(name, EvidenceStatus.INVALID, Confidence.ADVISORY, null,
                    "Pfad ist ungültig oder entspricht keiner erkannten LabyMod-Struktur");
        }
        Path physicalCandidate;
        try {
            physicalCandidate = identities.physicalPath(candidate);
        } catch (IOException | SecurityException exception) {
            boolean plausibleConflict = instanceTopology && named(candidate.getParent(), "instances");
            return new StorageSignalEvidence(name,
                    plausibleConflict ? EvidenceStatus.CONFLICTING : EvidenceStatus.INVALID, Confidence.ADVISORY,
                    candidate, "physische Identität des Signalpfades nicht sicher auflösbar");
        }
        if (instanceTopology && physicalCandidate.equals(selected)) {
            return new StorageSignalEvidence(name, EvidenceStatus.CORROBORATING, Confidence.MEDIUM,
                    physicalCandidate, "bestätigt die aktuelle Spielinstanz");
        }
        if (instanceTopology && named(candidate.getParent(), "instances")) {
            return new StorageSignalEvidence(name, EvidenceStatus.CONFLICTING, Confidence.MEDIUM,
                    physicalCandidate, "zeigt auf eine andere plausible Spielinstanz");
        }
        return new StorageSignalEvidence(name, EvidenceStatus.IGNORED, Confidence.ADVISORY,
                physicalCandidate, "kein Bezug zur aktuellen gameDir; kein Storage-Root-Beweis");
    }

    private Path parentOfNamedDirectory(String raw, String name, int levels) {
        if (raw == null || raw.isBlank()) return null;
        Path path;
        try {
            path = normalize(Path.of(raw));
        } catch (RuntimeException exception) {
            return null;
        }
        if (!named(path, name)) return null;
        for (int index = 0; index < levels && path != null; index++) path = path.getParent();
        return path;
    }

    private Path fabricRoot(String raw) {
        if (raw == null || raw.isBlank()) return null;
        Path path;
        try {
            path = normalize(Path.of(raw));
        } catch (RuntimeException exception) {
            return null;
        }
        if (!named(path, "fabric") || path.getParent() == null || !named(path.getParent(), "loader")) return null;
        return path.getParent().getParent();
    }

    private Path instanceGameDirRoot(Path gameDir, boolean launcherSignal) {
        Path instancesRoot = gameDir.getParent();
        if (!named(instancesRoot, "instances")) return null;
        Path labymodRoot = instancesRoot.getParent();
        return launcherSignal || named(labymodRoot, "LabyMod") ? gameDir : null;
    }

    private boolean named(Path path, String expected) {
        return path != null && path.getFileName() != null
                && path.getFileName().toString().toLowerCase(Locale.ROOT).equals(expected.toLowerCase(Locale.ROOT));
    }

    private boolean present(Map<String, String> values, String key) {
        String value = values.get(key);
        return value != null && !value.isBlank();
    }

    private String instanceKey(Path instanceRoot, Map<String, String> properties) {
        String modPackId = properties.get("net.labymod.mod-pack-id");
        String rootName = instanceRoot == null || instanceRoot.getFileName() == null ? "unresolved" : instanceRoot.getFileName().toString();
        return modPackId == null || modPackId.isBlank() ? rootName : rootName + ':' + modPackId.trim();
    }

    private Path normalize(Path path) {
        if (path == null) throw new IllegalArgumentException("gameDirectory");
        return path.toAbsolutePath().normalize();
    }

    public enum StorageEnvironment { STANDARD, LABYMOD, CUSTOM }
    public enum ResolutionSource { STANDARD_GAME_DIR, ADDONS_DIR, FABRIC_DIR, OVERLAY_GAME_DIR, INSTANCE_GAME_DIR, CROSS_VALIDATED, CUSTOM_OVERRIDE, CONFIGURATION_ERROR, AMBIGUOUS }
    public enum EvidenceStatus { SELECTED, CORROBORATING, ADVISORY, IGNORED, INVALID, CONFLICTING }
    public enum Confidence { HIGH, MEDIUM, ADVISORY }
    public record StorageSignalEvidence(String name, EvidenceStatus status, Confidence confidence,
                                        Path candidate, String reason) { }
    public record StorageLocation(Path canonicalRoot, Path legacyRoot, StorageEnvironment environment, String instanceKey,
                                  ResolutionSource source, boolean resolved, List<String> signals,
                                  List<StorageSignalEvidence> evidence) {
        public StorageLocation(Path canonicalRoot, Path legacyRoot, StorageEnvironment environment, String instanceKey,
                               ResolutionSource source, boolean resolved, List<String> signals) {
            this(canonicalRoot, legacyRoot, environment, instanceKey, source, resolved, signals, List.of());
        }

        public StorageLocation {
            signals = List.copyOf(signals);
            evidence = List.copyOf(evidence);
        }
    }
}
