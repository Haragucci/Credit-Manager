package op.creditmanager.client.storage.db;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class FreshDatabasePolicy {
    private static final int MAX_ROOT_ENTRIES = 4_096;
    private static final Set<String> LEGACY_JSON = Set.of(
            "credits.json",
            "credit_state.json",
            "players.json",
            "payments.json",
            "transactions.json",
            "credit_events.json"
    );

    Decision inspect(Path canonicalRoot, Path legacyRoot, Path mirrorRoot, boolean leaseHeld) throws IOException {
        if (!leaseHeld) return new Decision(BootstrapMode.REJECTED, List.of("process lease missing"));
        List<String> evidence = new ArrayList<>();
        boolean legacyJsonOnly = inspectRoot(canonicalRoot, evidence);
        if (legacyRoot != null && !legacyRoot.toAbsolutePath().normalize().equals(canonicalRoot.toAbsolutePath().normalize())) {
            legacyJsonOnly &= inspectRoot(legacyRoot, evidence);
        }
        inspectMirror(mirrorRoot, evidence);
        if (evidence.isEmpty()) return new Decision(BootstrapMode.FRESH, List.of());
        if (legacyJsonOnly && evidence.stream().allMatch(value -> value.startsWith("legacy-json:"))) {
            return new Decision(BootstrapMode.LEGACY_JSON_IMPORT, List.copyOf(evidence));
        }
        return new Decision(BootstrapMode.REJECTED, List.copyOf(evidence));
    }

    private void inspectMirror(Path root, List<String> evidence) throws IOException {
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            evidence.add("mirror:unsafe-root");
            return;
        }
        int inspected = 0;
        try (var children = Files.newDirectoryStream(root)) {
            for (Path child : children) {
                if (++inspected > MAX_ROOT_ENTRIES) {
                    evidence.add("mirror:scan-limit");
                    return;
                }
                if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                    try (var nested = Files.newDirectoryStream(child)) {
                        if (!nested.iterator().hasNext()) continue;
                    }
                }
                evidence.add("mirror:existing-artifacts");
                return;
            }
        }
    }

    private boolean inspectRoot(Path root, List<String> evidence) throws IOException {
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return true;
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            evidence.add("prior-data:unsafe-root");
            return false;
        }
        int inspected = 0;
        try (var children = Files.newDirectoryStream(root)) {
            for (Path path : children) {
                if (++inspected > MAX_ROOT_ENTRIES) {
                    evidence.add("prior-data:scan-limit");
                    return false;
                }
                String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                boolean regular = Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
                if (regular && (name.equals(".creditmanager.lock") || name.equals("client_config.json"))) continue;
                if (regular && (LEGACY_JSON.contains(name) || name.matches("payments_backup_[0-9]+\\.json"))) {
                    evidence.add("legacy-json:" + name);
                    continue;
                }
                evidence.add("prior-data:" + name);
                return false;
            }
        }
        return true;
    }

    enum BootstrapMode { FRESH, LEGACY_JSON_IMPORT, REJECTED }
    record Decision(BootstrapMode mode, List<String> evidence) {
        boolean allowsBootstrap() { return mode != BootstrapMode.REJECTED; }
    }
}
