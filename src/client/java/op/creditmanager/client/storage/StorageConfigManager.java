package op.creditmanager.client.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

public final class StorageConfigManager {
    private static final long MAX_CONFIG_BYTES = 65_536L;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path configPath;
    private final StoragePathValidator pathValidator;
    private final MoveStrategy moveStrategy;
    private final MoveStrategy quarantineMoveStrategy;

    public StorageConfigManager(Path configPath) {
        this(configPath, new StoragePathValidator(), StorageConfigManager::moveAtomically,
                StorageConfigManager::moveWithoutReplacing);
    }

    StorageConfigManager(Path configPath, StoragePathValidator pathValidator, MoveStrategy moveStrategy) {
        this(configPath, pathValidator, moveStrategy, StorageConfigManager::moveWithoutReplacing);
    }

    StorageConfigManager(Path configPath, StoragePathValidator pathValidator, MoveStrategy moveStrategy,
                         MoveStrategy quarantineMoveStrategy) {
        this.configPath = Objects.requireNonNull(configPath, "configPath").toAbsolutePath().normalize();
        this.pathValidator = Objects.requireNonNull(pathValidator, "pathValidator");
        this.moveStrategy = Objects.requireNonNull(moveStrategy, "moveStrategy");
        this.quarantineMoveStrategy = Objects.requireNonNull(quarantineMoveStrategy, "quarantineMoveStrategy");
    }

    public static StorageConfigManager production() {
        Path root = FabricLoader.getInstance().getConfigDir().resolve("creditmanager");
        return new StorageConfigManager(root.resolve("storage.json"));
    }

    public Path configPath() {
        return configPath;
    }

    public synchronized LoadResult load() {
        Path marker = repairMarkerPath();
        if (Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
            return invalidLoad("Eine unterbrochene Reparatur der Storage-Konfiguration muss abgeschlossen werden.", null);
        }
        return loadConfiguration();
    }

    private LoadResult loadConfiguration() {
        if (!Files.exists(configPath, LinkOption.NOFOLLOW_LINKS)) {
            return new LoadResult(StorageConfig.auto(), true, true,
                    "Keine Storage-Konfiguration vorhanden; automatische Erkennung wird verwendet.", null);
        }
        if (Files.isSymbolicLink(configPath) || !Files.isRegularFile(configPath, LinkOption.NOFOLLOW_LINKS)) {
            return invalidLoad("Die Storage-Konfiguration ist keine reguläre Datei.", null);
        }

        byte[] bytes;
        try {
            bytes = readRegularNoFollow(configPath, MAX_CONFIG_BYTES);
        } catch (OversizedConfigException exception) {
            return invalidLoad("Die Storage-Konfiguration überschreitet die zulässige Größe.", null);
        } catch (IOException | SecurityException exception) {
            return invalidLoad("Die Storage-Konfiguration konnte nicht gelesen werden: " + safeMessage(exception), null);
        }

        StorageConfig parsed;
        try {
            parsed = parse(bytes);
        } catch (RuntimeException exception) {
            return invalidLoad("Die Storage-Konfiguration ist beschädigt oder ungültig.", preserveInvalid(bytes));
        }
        Validation validation = validate(parsed);
        if (!validation.success()) {
            return invalidLoad(validation.message(), preserveInvalid(bytes));
        }
        StorageConfig effective = parsed.mode() == StorageConfig.Mode.CUSTOM
                ? StorageConfig.custom(validation.path().toString())
                : new StorageConfig(StorageConfig.Mode.AUTO, parsed.customPath().trim());
        return new LoadResult(effective, true, false, "Storage-Konfiguration wurde geladen.", null);
    }

    public synchronized RepairResult repairInvalidConfiguration() {
        Path markerPath = repairMarkerPath();
        if (Files.exists(markerPath, LinkOption.NOFOLLOW_LINKS)) {
            return resumeRepair(markerPath);
        }
        LoadResult current = loadConfiguration();
        if (current.valid()) {
            if (!current.missing()) {
                return new RepairResult(true, false, null, "Die Storage-Konfiguration ist bereits gültig.");
            }
            SaveResult saved = save(StorageConfig.auto());
            return new RepairResult(saved.success(), saved.success(), null, saved.message());
        }
        if (!Files.exists(configPath, LinkOption.NOFOLLOW_LINKS)) {
            return new RepairResult(false, false, null,
                    "Der ungültige Config-Eintrag wurde gleichzeitig verändert. Es wurden keine Daten überschrieben.");
        }

        Path temporary = configPath.resolveSibling(configPath.getFileName() + ".repair-auto." + UUID.randomUUID());
        try {
            EntrySnapshot snapshot = snapshot(configPath);
            Path quarantine = unusedQuarantinePath();
            RepairMarker marker = new RepairMarker(1, quarantine.getFileName().toString(),
                    snapshot.kind().name(), snapshot.evidence());
            Path parent = configPath.getParent();
            if (parent != null) Files.createDirectories(parent);
            writeForced(temporary, serialize(StorageConfig.auto()));
            writeForced(markerPath, serializeMarker(marker));
            return performRepair(markerPath, marker, temporary);
        } catch (IOException | RuntimeException exception) {
            return new RepairResult(false, false, null,
                    "Die Storage-Konfiguration konnte nicht sicher repariert werden: " + safeMessage(exception));
        } finally {
            deleteTemporary(temporary);
        }
    }

    private RepairResult resumeRepair(Path markerPath) {
        Path temporary = configPath.resolveSibling(configPath.getFileName() + ".repair-auto." + UUID.randomUUID());
        try {
            if (Files.isSymbolicLink(markerPath) || !Files.isRegularFile(markerPath, LinkOption.NOFOLLOW_LINKS)) {
                return new RepairResult(false, false, null,
                        "Der Reparaturstatus ist nicht sicher lesbar. Es wurden keine Daten verändert.");
            }
            RepairMarker marker = parseMarker(readRegularNoFollow(markerPath, MAX_CONFIG_BYTES));
            writeForced(temporary, serialize(StorageConfig.auto()));
            return performRepair(markerPath, marker, temporary);
        } catch (IOException | RuntimeException exception) {
            return new RepairResult(false, false, null,
                    "Die unterbrochene Storage-Reparatur konnte nicht sicher fortgesetzt werden: " + safeMessage(exception));
        } finally {
            deleteTemporary(temporary);
        }
    }

    private RepairResult performRepair(Path markerPath, RepairMarker marker, Path temporary) {
        Path quarantine;
        EntrySnapshot expected;
        try {
            quarantine = quarantinePath(marker.quarantineName());
            expected = new EntrySnapshot(EntryKind.valueOf(marker.kind()), marker.evidence());
        } catch (RuntimeException exception) {
            return new RepairResult(false, false, null,
                    "Der Reparaturstatus ist ungültig. Es wurden keine Daten verändert.");
        }

        try {
            boolean configExists = Files.exists(configPath, LinkOption.NOFOLLOW_LINKS);
            boolean quarantineExists = Files.exists(quarantine, LinkOption.NOFOLLOW_LINKS);
            if (configExists && quarantineExists) {
                LoadResult current = loadConfiguration();
                if (current.valid() && !current.missing() && sameConfig(StorageConfig.auto(), current.config())
                        && expected.matches(quarantine)) {
                    Files.delete(markerPath);
                    return new RepairResult(true, true, quarantine,
                            "Storage-Konfiguration wurde sicher repariert; der ungültige Eintrag bleibt in Quarantäne.");
                }
                return new RepairResult(false, false, quarantine,
                        "Config- und Quarantäne-Eintrag existieren gleichzeitig in einem nicht bestätigten Zustand. Es wurde nichts überschrieben.");
            }
            if (configExists) {
                EntrySnapshot current = snapshot(configPath);
                if (!expected.equals(current)) {
                    return new RepairResult(false, false, quarantine,
                            "Der Config-Eintrag wurde während der Reparatur verändert und deshalb nicht verschoben.");
                }
                quarantineMoveStrategy.move(configPath, quarantine);
                if (Files.exists(configPath, LinkOption.NOFOLLOW_LINKS) || !expected.matches(quarantine)) {
                    throw new IOException("Quarantäne konnte nicht sicher bestätigt werden");
                }
                quarantineExists = true;
            }
            if (!quarantineExists || !expected.matches(quarantine)) {
                return new RepairResult(false, false, quarantine,
                        "Der ursprüngliche Config-Eintrag ist nicht sicher in Quarantäne nachweisbar.");
            }

            moveWithoutReplacing(temporary, configPath);
            LoadResult verification = loadConfiguration();
            if (!verification.valid() || verification.missing()
                    || !sameConfig(StorageConfig.auto(), verification.config())) {
                throw new IOException("Neue AUTO-Konfiguration konnte nicht sicher bestätigt werden");
            }
            Files.delete(markerPath);
            if (Files.exists(markerPath, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Reparaturstatus konnte nicht abgeschlossen werden");
            }
            return new RepairResult(true, true, quarantine,
                    "Storage-Konfiguration wurde sicher repariert; der ungültige Eintrag bleibt in Quarantäne.");
        } catch (IOException | RuntimeException exception) {
            boolean restored = restoreInvalidEntry(markerPath, quarantine, expected);
            String state = restored
                    ? " Der ursprüngliche Eintrag wurde unverändert wiederhergestellt."
                    : " Der Reparaturstatus bleibt fail-closed; vorhandene Einträge wurden nicht überschrieben.";
            return new RepairResult(false, false, quarantine,
                    "Die Storage-Konfiguration konnte nicht sicher repariert werden: " + safeMessage(exception) + state);
        }
    }

    private boolean restoreInvalidEntry(Path markerPath, Path quarantine, EntrySnapshot expected) {
        try {
            boolean configExists = Files.exists(configPath, LinkOption.NOFOLLOW_LINKS);
            boolean quarantineExists = Files.exists(quarantine, LinkOption.NOFOLLOW_LINKS);
            if (!configExists && quarantineExists && expected.matches(quarantine)) {
                moveWithoutReplacing(quarantine, configPath);
                configExists = true;
                quarantineExists = false;
            }
            if (!configExists || quarantineExists || !expected.matches(configPath)) return false;
            Files.delete(markerPath);
            return !Files.exists(markerPath, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    private static EntrySnapshot snapshot(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) {
            return new EntrySnapshot(EntryKind.SYMLINK, digest(Files.readSymbolicLink(path).toString()
                    .getBytes(StandardCharsets.UTF_8)));
        }
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            return new EntrySnapshot(EntryKind.REGULAR_FILE, digestFileNoFollow(path));
        }
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            return new EntrySnapshot(EntryKind.DIRECTORY, "");
        }
        return new EntrySnapshot(EntryKind.OTHER, "");
    }

    private Path unusedQuarantinePath() throws IOException {
        for (int attempt = 0; attempt < 100; attempt++) {
            Path candidate = configPath.resolveSibling(configPath.getFileName() + ".invalid-"
                    + System.currentTimeMillis() + '-' + UUID.randomUUID());
            if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) return candidate;
        }
        throw new IOException("Kein freier Quarantäne-Name verfügbar");
    }

    private Path quarantinePath(String fileName) {
        String prefix = configPath.getFileName() + ".invalid-";
        if (fileName == null || !fileName.startsWith(prefix) || !Path.of(fileName).getFileName().toString().equals(fileName)) {
            throw new IllegalArgumentException("quarantineName");
        }
        Path path = configPath.resolveSibling(fileName).toAbsolutePath().normalize();
        if (!Objects.equals(path.getParent(), configPath.getParent())) throw new IllegalArgumentException("quarantinePath");
        return path;
    }

    private Path repairMarkerPath() {
        return configPath.resolveSibling(configPath.getFileName() + ".repair-pending");
    }

    private byte[] serializeMarker(RepairMarker marker) {
        JsonObject object = new JsonObject();
        object.addProperty("version", marker.version());
        object.addProperty("quarantineName", marker.quarantineName());
        object.addProperty("kind", marker.kind());
        object.addProperty("evidence", marker.evidence());
        return (GSON.toJson(object) + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
    }

    private RepairMarker parseMarker(byte[] bytes) {
        JsonElement root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
        if (!root.isJsonObject()) throw new IllegalArgumentException("root");
        JsonObject object = root.getAsJsonObject();
        if (!object.has("version") || object.get("version").getAsInt() != 1
                || !object.has("quarantineName") || !object.get("quarantineName").isJsonPrimitive()
                || !object.has("kind") || !object.get("kind").isJsonPrimitive()
                || !object.has("evidence") || !object.get("evidence").isJsonPrimitive()) {
            throw new IllegalArgumentException("marker");
        }
        return new RepairMarker(1, object.get("quarantineName").getAsString(),
                object.get("kind").getAsString(), object.get("evidence").getAsString());
    }

    private void deleteTemporary(Path temporary) {
        try {
            Files.deleteIfExists(temporary);
        } catch (IOException ignored) {
        }
    }

    public synchronized SaveResult save(StorageConfig config) {
        Validation validation = validate(config);
        if (!validation.success()) return new SaveResult(false, validation.message());
        if (Files.exists(repairMarkerPath(), LinkOption.NOFOLLOW_LINKS)) {
            return new SaveResult(false, "Eine unterbrochene Config-Reparatur muss zuerst sicher abgeschlossen werden.");
        }

        StorageConfig persisted = config.mode() == StorageConfig.Mode.CUSTOM
                ? StorageConfig.custom(validation.path().toString())
                : new StorageConfig(StorageConfig.Mode.AUTO, config.customPath().trim());
        byte[] payload = serialize(persisted);
        Path temporary = configPath.resolveSibling(configPath.getFileName() + ".tmp." + UUID.randomUUID());
        byte[] previousContents = null;
        boolean moveStarted = false;
        try {
            Path parent = configPath.getParent();
            if (parent != null) Files.createDirectories(parent);
            if (Files.exists(configPath, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(configPath) || !Files.isRegularFile(configPath, LinkOption.NOFOLLOW_LINKS)) {
                    return new SaveResult(false, "Die Storage-Konfiguration ist keine reguläre Datei.");
                }
                previousContents = readRegularNoFollow(configPath, MAX_CONFIG_BYTES);
                StorageConfig previous;
                try {
                    previous = parse(previousContents);
                } catch (RuntimeException exception) {
                    return new SaveResult(false,
                            "Die vorhandene Storage-Konfiguration ist ungültig und muss vor Änderungen sicher quarantänisiert werden.");
                }
                Validation previousValidation = validateStructure(previous);
                if (!previousValidation.success()) {
                    return new SaveResult(false,
                            "Die vorhandene Storage-Konfiguration ist ungültig und muss vor Änderungen sicher quarantänisiert werden.");
                }
                preserveBytes(previousContents, "history");
            }
            writeForced(temporary, payload);
            moveStarted = true;
            moveStrategy.move(temporary, configPath);
            LoadResult verification = load();
            if (!verification.valid() || verification.missing() || !sameConfig(persisted, verification.config())) {
                String rollback = rollbackUnconfirmedWrite(payload, previousContents);
                return new SaveResult(false, "Die gespeicherte Storage-Konfiguration konnte nicht sicher bestätigt werden. " + rollback);
            }
            return new SaveResult(true, "Storage-Konfiguration wurde sicher gespeichert.");
        } catch (IOException | SecurityException exception) {
            String rollback = moveStarted ? " " + rollbackUnconfirmedWrite(payload, previousContents) : "";
            return new SaveResult(false, "Die Storage-Konfiguration konnte nicht sicher gespeichert werden: "
                    + safeMessage(exception) + rollback);
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
            }
        }
    }

    private String rollbackUnconfirmedWrite(byte[] attemptedContents, byte[] previousContents) {
        Path rollbackTemporary = configPath.resolveSibling(configPath.getFileName() + ".rollback." + UUID.randomUUID());
        try {
            boolean currentExists = Files.exists(configPath, LinkOption.NOFOLLOW_LINKS);
            if (currentExists) {
                if (Files.isSymbolicLink(configPath) || !Files.isRegularFile(configPath, LinkOption.NOFOLLOW_LINKS)) {
                    return "Der unbestätigte Pfad ist kein reguläres Config-File und wurde nicht verändert.";
                }
                byte[] currentContents = readRegularNoFollow(configPath, MAX_CONFIG_BYTES);
                if (!Arrays.equals(currentContents, attemptedContents)) {
                    return "Die Config wurde gleichzeitig anderweitig verändert und deshalb nicht überschrieben.";
                }
                if (previousContents == null) {
                    Path preserved = configPath.resolveSibling(configPath.getFileName() + ".failed-write-"
                            + System.currentTimeMillis() + '-' + UUID.randomUUID() + ".bak");
                    moveWithoutReplacing(configPath, preserved);
                    if (!Arrays.equals(attemptedContents, readRegularNoFollow(preserved, MAX_CONFIG_BYTES))) {
                        throw new IOException("Unconfirmed storage configuration could not be preserved");
                    }
                    return "Die unbestätigte Datei wurde erhalten und der vorherige AUTO-Standard wiederhergestellt.";
                }
                preserveBytes(currentContents, "failed-write");
            } else if (previousContents == null) {
                return "Der vorherige AUTO-Standard bleibt aktiv.";
            }

            writeForced(rollbackTemporary, previousContents);
            moveAtomically(rollbackTemporary, configPath);
            if (!Arrays.equals(previousContents, readRegularNoFollow(configPath, MAX_CONFIG_BYTES))) {
                throw new IOException("Storage configuration rollback verification failed");
            }
            return "Die vorherige Storage-Konfiguration wurde atomar wiederhergestellt.";
        } catch (IOException | SecurityException exception) {
            return "Die vorherige Config konnte nicht vollständig wiederhergestellt werden: " + safeMessage(exception);
        } finally {
            try {
                Files.deleteIfExists(rollbackTemporary);
            } catch (IOException ignored) {
            }
        }
    }

    public Validation validate(StorageConfig config) {
        if (config == null || config.mode() == null) {
            return Validation.failed("Die Storage-Konfiguration enthält keinen gültigen Modus.");
        }
        if (config.mode() == StorageConfig.Mode.AUTO) {
            return new Validation(true, null, "Automatische Storage-Erkennung ist aktiviert.");
        }
        StoragePathValidator.Validation result = pathValidator.validate(config.customPath());
        return new Validation(result.success(), result.path(), result.message());
    }

    private Validation validateStructure(StorageConfig config) {
        if (config == null || config.mode() == null) {
            return Validation.failed("Die Storage-Konfiguration enthält keinen gültigen Modus.");
        }
        if (config.mode() == StorageConfig.Mode.AUTO) {
            return new Validation(true, null, "Automatische Storage-Erkennung ist aktiviert.");
        }
        StoragePathValidator.Validation result = pathValidator.validateSyntax(config.customPath());
        return new Validation(result.success(), result.path(), result.message());
    }

    private StorageConfig parse(byte[] bytes) {
        JsonElement root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
        if (!root.isJsonObject()) throw new IllegalArgumentException("root");
        JsonObject object = root.getAsJsonObject();
        JsonElement modeValue = object.get("mode");
        JsonElement customPathValue = object.get("customPath");
        if (modeValue == null || !modeValue.isJsonPrimitive() || !modeValue.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("mode");
        }
        if (customPathValue == null || !customPathValue.isJsonPrimitive()
                || !customPathValue.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("customPath");
        }
        StorageConfig.Mode mode = StorageConfig.Mode.valueOf(modeValue.getAsString());
        return new StorageConfig(mode, customPathValue.getAsString());
    }

    private byte[] serialize(StorageConfig config) {
        JsonObject object = new JsonObject();
        object.addProperty("mode", config.mode().name());
        object.addProperty("customPath", config.customPath());
        return (GSON.toJson(object) + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
    }

    private LoadResult invalidLoad(String message, Path preserved) {
        return new LoadResult(StorageConfig.auto(), false, false, message, preserved);
    }

    private Path preserveInvalid(byte[] contents) {
        String suffix = digest(contents).substring(0, 16);
        Path target = configPath.resolveSibling(configPath.getFileName() + ".invalid-" + suffix + ".bak");
        try {
            if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                return Arrays.equals(contents, readRegularNoFollow(target, MAX_CONFIG_BYTES)) ? target : preserveBytes(contents, "invalid");
            }
            writeForced(target, contents);
            return target;
        } catch (IOException | SecurityException exception) {
            return null;
        }
    }

    private Path preserveBytes(byte[] contents, String kind) throws IOException {
        Path target = configPath.resolveSibling(configPath.getFileName().toString() + '.' + kind + '-'
                + System.currentTimeMillis() + '-' + UUID.randomUUID() + ".bak");
        writeForced(target, contents);
        if (!Arrays.equals(contents, readRegularNoFollow(target, Math.max(MAX_CONFIG_BYTES, contents.length)))) {
            Files.deleteIfExists(target);
            throw new IOException("Storage configuration backup verification failed");
        }
        return target;
    }

    private static void writeForced(Path target, byte[] contents) throws IOException {
        try (FileChannel channel = FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(contents);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        DurableFileOps.forceDirectoryIfAvailable(target.getParent());
    }

    private static byte[] readRegularNoFollow(Path path, long maximumBytes) throws IOException {
        var before = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile()) throw new IOException("Storage configuration is not a regular file");
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size > maximumBytes) throw new OversizedConfigException();
            ByteBuffer buffer = ByteBuffer.allocate(Math.toIntExact(size));
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
            }
            long finalSize = channel.size();
            if (finalSize > maximumBytes) throw new OversizedConfigException();
            if (finalSize != buffer.position()) throw new IOException("Storage configuration changed while being read");
            var after = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!after.isRegularFile() || before.size() != after.size()
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !Objects.equals(before.fileKey(), after.fileKey())) {
                throw new IOException("Storage configuration identity changed while being read");
            }
            return Arrays.copyOf(buffer.array(), buffer.position());
        }
    }

    private static String digestFileNoFollow(Path path) throws IOException {
        MessageDigest digest = sha256();
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer = ByteBuffer.allocate(8_192);
            while (channel.read(buffer) >= 0) {
                buffer.flip();
                digest.update(buffer);
                buffer.clear();
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        DurableFileOps.forceDirectoryIfAvailable(target.getParent());
    }

    private static void moveWithoutReplacing(Path source, Path target) throws IOException {
        Files.move(source, target);
        DurableFileOps.forceDirectoryIfAvailable(target.getParent());
    }

    private boolean sameConfig(StorageConfig left, StorageConfig right) {
        return left.mode() == right.mode() && left.customPath().equals(right.customPath());
    }

    private static String digest(byte[] contents) {
        return HexFormat.of().formatHex(sha256().digest(contents));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }

    @FunctionalInterface
    interface MoveStrategy {
        void move(Path source, Path target) throws IOException;
    }

    public record LoadResult(StorageConfig config, boolean valid, boolean missing, String message, Path preservedCopy) { }
    public record SaveResult(boolean success, String message) { }
    public record RepairResult(boolean success, boolean repaired, Path quarantinePath, String message) { }
    public record Validation(boolean success, Path path, String message) {
        private static Validation failed(String message) {
            return new Validation(false, null, message);
        }
    }

    private record RepairMarker(int version, String quarantineName, String kind, String evidence) { }

    private enum EntryKind { REGULAR_FILE, DIRECTORY, SYMLINK, OTHER }

    private static final class OversizedConfigException extends IOException { }

    private record EntrySnapshot(EntryKind kind, String evidence) {
        private boolean matches(Path path) throws IOException {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return false;
            return equals(snapshot(path));
        }
    }
}
