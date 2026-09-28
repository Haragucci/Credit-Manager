package op.creditmanager.client.storage;

import op.creditmanager.client.CreditManagerClient;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public class FileManager {

    private static Path dataDirectory;
    private static Path initializedDirectory;
    private static Path backupMirrorDirectory;
    private static StorageRootResolver.StorageLocation storageLocation;
    private static ProcessStorageLease storageLease;
    private static StorageAccessState storageAccessState = StorageAccessState.UNINITIALIZED;
    private static boolean dataDirectoryCreated;
    private static StorageConfig storageConfig = StorageConfig.auto();
    private static StorageRootResolver.StorageLocation autoStorageLocation;
    private static String storageFailureReason = "Storage wurde noch nicht initialisiert.";
    private static String backupMirrorStatus = "Backup-Mirror wurde noch nicht aufgelöst.";
    private static final List<ProcessStorageLease> retainedLeases = new ArrayList<>();
    private static final PathIdentityService PATH_IDENTITY = new PathIdentityService();

    public static synchronized void initialize() {
        if (dataDirectory != null) {
            Path normalized = dataDirectory.toAbsolutePath().normalize();
            if (!normalized.equals(initializedDirectory)) configureExternallyManaged(normalized);
            return;
        }
        initialize(StorageConfigManager.production(), FabricLoader.getInstance().getGameDir(), null);
    }

    public static synchronized void initialize(StorageConfigManager configManager, Path gameDirectory,
                                               Map<String, String> properties) {
        if (dataDirectory != null) {
            Path normalized = dataDirectory.toAbsolutePath().normalize();
            if (!normalized.equals(initializedDirectory)) {
                configureExternallyManaged(normalized);
            }
            return;
        }
        StorageConfigManager.LoadResult loaded = configManager.load();
        StorageRootResolver.StorageLocation detected = resolveAuto(gameDirectory, properties);
        if (!loaded.valid()) {
            publishConfigurationFailure(loaded.config(), detected, loaded.message());
            return;
        }
        PreparedStorage prepared = prepareStorageConfiguration(loaded.config(), configManager, gameDirectory, properties);
        installInitial(prepared);
    }

    public static synchronized boolean retryStorageLease() {
        if (storageAccessState != StorageAccessState.SECONDARY_INSTANCE || storageLocation == null
                || !storageLocation.resolved() || dataDirectory == null) return false;
        try {
            Optional<ProcessStorageLease> acquired = ProcessStorageLease.tryAcquire(dataDirectory);
            if (acquired.isEmpty()) {
                storageFailureReason = "Der Datenordner wird weiterhin von einer anderen Minecraft-Instanz verwendet.";
                return false;
            }
            storageLease = acquired.get();
            storageAccessState = StorageAccessState.PRIMARY;
            storageFailureReason = "";
            return true;
        } catch (IOException | RuntimeException exception) {
            storageAccessState = StorageAccessState.STORAGE_IO_FAILED;
            storageFailureReason = "Der Primärzugriff konnte nicht erneut hergestellt werden: " + safeMessage(exception);
            return false;
        }
    }

    public static synchronized StorageRetryResult retryStorageResolution() {
        return retryStorageResolution(StorageConfigManager.production(), FabricLoader.getInstance().getGameDir(), null);
    }

    public static synchronized StorageRetryResult retryStorageResolution(StorageConfigManager configManager,
                                                                         Path gameDirectory,
                                                                         Map<String, String> properties) {
        StorageAccessState previousState = storageAccessState;
        StorageConfigManager.LoadResult loaded = configManager.load();
        StorageRootResolver.StorageLocation detected = resolveAuto(gameDirectory, properties);
        if (!loaded.valid()) {
            if (!databaseAccessAllowed()) publishConfigurationFailure(loaded.config(), detected, loaded.message());
            return new StorageRetryResult(false, storageAccessState, loaded.message(), false);
        }
        PreparedStorage prepared = prepareStorageConfiguration(loaded.config(), configManager, gameDirectory, properties);
        if (!prepared.success()) {
            if (!databaseAccessAllowed()) installFailedPreparation(prepared);
            String message = prepared.failureReason();
            prepared.close();
            return new StorageRetryResult(false, prepared.accessState(), message, false);
        }
        Path previous = dataDirectory;
        boolean changed = previous == null || !samePhysicalPath(previous, prepared.dataDirectory());
        if (changed && (databaseAccessAllowed() || !allowsImplicitPathChange(previousState))) {
            prepared.close();
            String message = "Ein Wechsel des aktiven Datenpfads muss ausdrücklich über die sichere Datenmigration ausgeführt werden.";
            storageFailureReason = message;
            return new StorageRetryResult(false, storageAccessState, message, true);
        }
        StorageTransition transition = activatePreparedStorage(prepared);
        LeaseReleaseResult release = transition.commit();
        String message = release.success()
                ? "Storage wurde erneut aufgelöst und der Primärzugriff wurde bestätigt."
                : "Storage wurde erneut aufgelöst; der vorherige Lease konnte nicht vollständig freigegeben werden: " + release.message();
        storageFailureReason = release.success() ? "" : message;
        return new StorageRetryResult(true, storageAccessState, message, changed);
    }

    private static boolean allowsImplicitPathChange(StorageAccessState state) {
        return state == StorageAccessState.UNINITIALIZED
                || state == StorageAccessState.STORAGE_CONFIGURATION_INVALID
                || state == StorageAccessState.STORAGE_LOCATION_UNRESOLVED;
    }

    public static synchronized PreparedStorage prepareStorageConfiguration(StorageConfig config) {
        return prepareStorageConfiguration(config, StorageConfigManager.production(),
                FabricLoader.getInstance().getGameDir(), null);
    }

    public static synchronized PreparedStorage prepareStorageConfiguration(StorageConfig config,
                                                                            StorageConfigManager configManager,
                                                                            Path gameDirectory,
                                                                            Map<String, String> properties) {
        if (configManager == null || gameDirectory == null) {
            return PreparedStorage.failed(config == null ? StorageConfig.auto() : config, null, null,
                    StorageAccessState.STORAGE_CONFIGURATION_INVALID, "Storage-Kontext ist unvollständig.");
        }
        StorageRootResolver.StorageLocation detected = resolveAuto(gameDirectory, properties);
        String bootstrapOverlap = unsafeBootstrapConfigOverlap(config, configManager.configPath());
        if (bootstrapOverlap != null) {
            return PreparedStorage.failed(config, detected,
                    unresolvedLocation(detected, StorageRootResolver.ResolutionSource.CONFIGURATION_ERROR),
                    StorageAccessState.STORAGE_CONFIGURATION_INVALID, bootstrapOverlap);
        }
        StorageConfigManager.Validation configuration = configManager.validate(config);
        if (!configuration.success()) {
            return PreparedStorage.failed(config == null ? StorageConfig.auto() : config, detected,
                    unresolvedLocation(detected, StorageRootResolver.ResolutionSource.CONFIGURATION_ERROR),
                    StorageAccessState.STORAGE_CONFIGURATION_INVALID, configuration.message());
        }
        StorageRootResolver.StorageLocation effective;
        Path root;
        if (config.mode() == StorageConfig.Mode.CUSTOM) {
            root = configuration.path();
            effective = new StorageRootResolver.StorageLocation(root, null,
                    StorageRootResolver.StorageEnvironment.CUSTOM, "custom-" + Integer.toUnsignedString(root.toString().hashCode(), 16),
                    StorageRootResolver.ResolutionSource.CUSTOM_OVERRIDE, true, List.of("custom-config"));
        } else {
            effective = detected;
            root = detected.canonicalRoot();
            if (!detected.resolved()) {
                return PreparedStorage.failed(config, detected, detected,
                        StorageAccessState.STORAGE_LOCATION_UNRESOLVED,
                        "Automatische Erkennung lieferte widersprüchliche oder unvollständige Storage-Signale: "
                                + String.join(", ", detected.signals()));
            }
            StoragePathValidator.Validation pathValidation = new StoragePathValidator().validate(root.toString());
            if (!pathValidation.success()) {
                return PreparedStorage.failed(config, detected, effective,
                        StorageAccessState.STORAGE_IO_FAILED, pathValidation.message());
            }
            root = pathValidation.path();
            effective = relocate(effective, root);
        }
        String overlapFailure = unsafeOverlap(root, configManager.configPath());
        if (overlapFailure != null) {
            return PreparedStorage.failed(config, detected, effective,
                    StorageAccessState.STORAGE_IO_FAILED, overlapFailure);
        }
        String artifactFailure = unsafeCriticalArtifact(root);
        if (artifactFailure != null) {
            return PreparedStorage.failed(config, detected, effective,
                    StorageAccessState.STORAGE_IO_FAILED, artifactFailure);
        }
        BackupMirrorPathResolver.Resolution mirror = new BackupMirrorPathResolver().resolve(root, effective);
        Path mirrorRoot = mirror.enabled() ? mirror.root() : null;
        String mirrorMessage = mirror.enabled() ? "Backup-Mirror aktiv: " + mirror.root() + " " + mirror.reason()
                : "Backup-Mirror deaktiviert: " + mirror.reason();
        if (dataDirectory != null && samePhysicalPath(dataDirectory, root)) {
            if (storageAccessState == StorageAccessState.EXTERNALLY_MANAGED) {
                return PreparedStorage.ready(config, detected, effective, root, mirrorRoot, mirrorMessage,
                        null, true, StorageAccessState.EXTERNALLY_MANAGED, false);
            }
            if (storageAccessState == StorageAccessState.PRIMARY && storageLease != null && storageLease.isHeld()) {
                return PreparedStorage.ready(config, detected, effective, root, mirrorRoot, mirrorMessage,
                        null, true, StorageAccessState.PRIMARY, false);
            }
        }
        try {
            Optional<ProcessStorageLease> acquired = ProcessStorageLease.tryAcquire(root);
            if (acquired.isEmpty()) {
                return PreparedStorage.failed(config, detected, effective,
                        StorageAccessState.SECONDARY_INSTANCE,
                        "Der Datenordner wird bereits von einer anderen Minecraft-Instanz verwendet.", root, mirrorRoot, mirrorMessage);
            }
            return PreparedStorage.ready(config, detected, effective, root, mirrorRoot, mirrorMessage,
                    acquired.get(), false, StorageAccessState.PRIMARY, false);
        } catch (IOException | RuntimeException exception) {
            return PreparedStorage.failed(config, detected, effective,
                    StorageAccessState.STORAGE_IO_FAILED,
                    "Der Datenordner konnte nicht sicher geöffnet oder gesperrt werden: " + safeMessage(exception),
                    root, mirrorRoot, mirrorMessage);
        }
    }

    public static synchronized StorageTransition activatePreparedStorage(PreparedStorage prepared) {
        if (prepared == null || !prepared.success() || prepared.activated) {
            throw new IllegalStateException("Prepared storage is not available for activation");
        }
        StateSnapshot previous = snapshot();
        storageConfig = prepared.config();
        autoStorageLocation = prepared.autoLocation();
        storageLocation = prepared.location();
        dataDirectory = prepared.dataDirectory();
        initializedDirectory = prepared.dataDirectory();
        backupMirrorDirectory = prepared.backupMirrorDirectory();
        backupMirrorStatus = prepared.backupMirrorStatus();
        storageFailureReason = "";
        dataDirectoryCreated = prepared.dataDirectoryCreated();
        ProcessStorageLease activatedLease = prepared.reuseCurrentLease ? storageLease : prepared.takeLease();
        storageLease = activatedLease;
        storageAccessState = prepared.accessState();
        prepared.activated = true;
        return new StorageTransition(previous, activatedLease, prepared.reuseCurrentLease);
    }

    public static synchronized void shutdown() {
        releaseLeaseQuietly();
        releaseRetainedLeasesQuietly();
        if (storageAccessState == StorageAccessState.PRIMARY && !hasPrimaryStorageLease()) storageAccessState = StorageAccessState.RELEASED;
    }

    public static synchronized boolean databaseAccessAllowed() {
        return storageAccessState == StorageAccessState.EXTERNALLY_MANAGED
                || storageAccessState == StorageAccessState.PRIMARY && storageLease != null && storageLease.isHeld();
    }

    public static synchronized boolean hasPrimaryStorageLease() {
        return storageAccessState == StorageAccessState.EXTERNALLY_MANAGED
                || storageAccessState == StorageAccessState.PRIMARY && storageLease != null && storageLease.isHeld();
    }

    public static synchronized StorageAccessState storageAccessState() {
        return storageAccessState;
    }

    public static synchronized StorageRootResolver.StorageLocation storageLocation() {
        return storageLocation;
    }

    public static synchronized boolean isCurrentStoragePath(Path path) {
        return dataDirectory != null && samePhysicalPath(dataDirectory, path);
    }

    public static synchronized boolean wasDataDirectoryCreated() {
        return dataDirectoryCreated;
    }

    private static void releaseLeaseQuietly() {
        if (storageLease == null) return;
        ProcessStorageLease lease = storageLease;
        try {
            lease.close();
        } catch (IOException exception) {
            CreditManagerClient.LOGGER.warn("Could not release CreditManager storage lease cleanly", exception);
            if (lease.isHeld()) retainedLeases.add(lease);
        } finally {
            storageLease = null;
        }
    }

    private static void releaseRetainedLeasesQuietly() {
        retainedLeases.removeIf(lease -> {
            try {
                lease.close();
                return true;
            } catch (IOException exception) {
                CreditManagerClient.LOGGER.warn("Could not release a retained CreditManager storage lease", exception);
                return !lease.isHeld();
            }
        });
    }

    public static synchronized String storageFailureReason() {
        return storageFailureReason;
    }

    public static synchronized StorageDiagnostics storageDiagnostics() {
        StorageRootResolver.ResolutionSource source = storageLocation == null ? null : storageLocation.source();
        List<String> signals = autoStorageLocation == null ? List.of() : autoStorageLocation.signals();
        List<StorageRootResolver.StorageSignalEvidence> evidence = autoStorageLocation == null
                ? List.of() : autoStorageLocation.evidence();
        return new StorageDiagnostics(storageConfig == null ? StorageConfig.Mode.AUTO : storageConfig.mode(),
                databaseAccessAllowed() ? dataDirectory : null,
                autoStorageLocation == null ? null : autoStorageLocation.canonicalRoot(),
                storageConfig == null ? "" : storageConfig.customPath(), source, storageAccessState,
                signals, hasPrimaryStorageLease(), backupMirrorDirectory, backupMirrorStatus, storageFailureReason,
                evidence);
    }

    private static StorageRootResolver.StorageLocation resolveAuto(Path gameDirectory, Map<String, String> properties) {
        StorageRootResolver resolver = new StorageRootResolver();
        return properties == null ? resolver.resolve(gameDirectory) : resolver.resolve(gameDirectory, properties);
    }

    private static StorageRootResolver.StorageLocation unresolvedLocation(
            StorageRootResolver.StorageLocation detected, StorageRootResolver.ResolutionSource source) {
        if (detected == null) return null;
        return new StorageRootResolver.StorageLocation(detected.canonicalRoot(), detected.legacyRoot(),
                detected.environment(), detected.instanceKey(), source, false, detected.signals(), detected.evidence());
    }

    private static StorageRootResolver.StorageLocation relocate(StorageRootResolver.StorageLocation location, Path root) {
        return new StorageRootResolver.StorageLocation(root, location.legacyRoot(), location.environment(),
                location.instanceKey(), location.source(), location.resolved(), location.signals(), location.evidence());
    }

    private static String unsafeOverlap(Path target, Path configPath) {
        if (target == null) return "Der Datenpfad konnte nicht normalisiert werden.";
        try {
            Path physicalTarget = PATH_IDENTITY.physicalPath(target);
            if (dataDirectory != null) {
                Path current = PATH_IDENTITY.physicalPath(dataDirectory);
                if (!current.equals(physicalTarget) && PATH_IDENTITY.overlaps(current, physicalTarget)) {
                    return "Der neue Datenpfad darf den aktiven Datenordner weder enthalten noch darin liegen.";
                }
            }
            if (storageLocation != null && storageLocation.legacyRoot() != null) {
                Path legacy = PATH_IDENTITY.physicalPath(storageLocation.legacyRoot());
                if (!legacy.equals(physicalTarget) && PATH_IDENTITY.overlaps(legacy, physicalTarget)) {
                    return "Der neue Datenpfad überlappt den erkannten Legacy-Datenordner.";
                }
            }
            if (backupMirrorDirectory != null) {
                Path mirror = PATH_IDENTITY.physicalPath(backupMirrorDirectory);
                if (PATH_IDENTITY.overlaps(mirror, physicalTarget)) {
                    return "Der neue Datenpfad darf den Backup-Mirror weder enthalten noch darin liegen.";
                }
            }
            Path normalizedConfig = PATH_IDENTITY.physicalPath(configPath);
            if (normalizedConfig.startsWith(physicalTarget)) {
                return "Der Bootstrap-Konfigurationspfad muss außerhalb des CreditManager-Datenordners liegen.";
            }
            return null;
        } catch (IOException | SecurityException exception) {
            return "Die physische Identität des Daten- oder Konfigurationspfads konnte nicht sicher geprüft werden: "
                    + safeMessage(exception);
        }
    }

    private static String unsafeBootstrapConfigOverlap(StorageConfig config, Path configPath) {
        if (config == null || config.mode() != StorageConfig.Mode.CUSTOM
                || config.customPath() == null || config.customPath().isBlank()) return null;
        try {
            Path requested = Path.of(config.customPath().trim());
            if (!requested.isAbsolute()) return null;
            if (PATH_IDENTITY.overlaps(configPath, requested)) {
                return "Der Bootstrap-Konfigurationspfad muss außerhalb des CreditManager-Datenordners liegen.";
            }
        } catch (IOException exception) {
            return "Die physische Identität des Bootstrap- oder Datenpfads ist nicht sicher prüfbar: "
                    + safeMessage(exception);
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static String unsafeCriticalArtifact(Path root) {
        for (String name : List.of("creditmanager.mv.db", "creditmanager.lock.db",
                "creditmanager.trace.db", "storage_identity.json")) {
            Path artifact = root.resolve(name);
            if (!Files.exists(artifact, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
            if (Files.isSymbolicLink(artifact)
                    || !Files.isRegularFile(artifact, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return "Das kritische Storage-Artefakt '" + name
                        + "' ist kein reguläres lokales File. Symbolische Links und Verzeichnisse werden nicht geöffnet.";
            }
        }
        return null;
    }

    private static boolean samePhysicalPath(Path left, Path right) {
        if (left == null || right == null) return false;
        try {
            return PATH_IDENTITY.same(left, right);
        } catch (IOException | SecurityException exception) {
            return false;
        }
    }

    private static void configureExternallyManaged(Path root) {
        releaseLeaseQuietly();
        initializedDirectory = root;
        dataDirectory = root;
        storageConfig = StorageConfig.custom(root.toString());
        storageLocation = new StorageRootResolver.StorageLocation(root, null,
                StorageRootResolver.StorageEnvironment.STANDARD, "externally-managed",
                StorageRootResolver.ResolutionSource.CUSTOM_OVERRIDE, true, List.of("externally-managed"));
        autoStorageLocation = storageLocation;
        backupMirrorDirectory = null;
        backupMirrorStatus = "Backup-Mirror wird für extern verwalteten Test-Storage nicht verändert.";
        storageAccessState = StorageAccessState.EXTERNALLY_MANAGED;
        storageFailureReason = "";
        dataDirectoryCreated = false;
    }

    private static void publishConfigurationFailure(StorageConfig config,
                                                    StorageRootResolver.StorageLocation detected,
                                                    String message) {
        storageConfig = config == null ? StorageConfig.auto() : config;
        autoStorageLocation = detected;
        storageLocation = unresolvedLocation(detected, StorageRootResolver.ResolutionSource.CONFIGURATION_ERROR);
        dataDirectory = detected == null ? null : detected.canonicalRoot();
        initializedDirectory = dataDirectory;
        backupMirrorDirectory = null;
        backupMirrorStatus = "Backup-Mirror deaktiviert: Bootstrap-Konfiguration ist ungültig.";
        storageAccessState = StorageAccessState.STORAGE_CONFIGURATION_INVALID;
        storageFailureReason = message == null || message.isBlank()
                ? "Die Bootstrap-Storage-Konfiguration ist ungültig." : message;
        dataDirectoryCreated = false;
        CreditManagerClient.LOGGER.error("CreditManager storage configuration is invalid: {}", storageFailureReason);
    }

    private static void installInitial(PreparedStorage prepared) {
        if (prepared == null) {
            publishConfigurationFailure(StorageConfig.auto(), null, "Storage-Vorbereitung lieferte kein Ergebnis.");
            return;
        }
        if (!prepared.success()) {
            installFailedPreparation(prepared);
            prepared.close();
            return;
        }
        StorageTransition transition = activatePreparedStorage(prepared);
        transition.commit();
        if (storageAccessState == StorageAccessState.PRIMARY) {
            CreditManagerClient.LOGGER.info("CreditManager storage environment: {}, root: {}",
                    storageLocation.environment(), dataDirectory);
        }
    }

    private static void installFailedPreparation(PreparedStorage prepared) {
        storageConfig = prepared.config();
        autoStorageLocation = prepared.autoLocation();
        storageLocation = prepared.location();
        dataDirectory = prepared.dataDirectory() != null ? prepared.dataDirectory()
                : storageLocation == null ? null : storageLocation.canonicalRoot();
        initializedDirectory = dataDirectory;
        backupMirrorDirectory = prepared.backupMirrorDirectory();
        backupMirrorStatus = prepared.backupMirrorStatus();
        storageAccessState = prepared.accessState();
        storageFailureReason = prepared.failureReason();
        dataDirectoryCreated = prepared.dataDirectoryCreated();
        if (prepared.accessState() == StorageAccessState.SECONDARY_INSTANCE) {
            CreditManagerClient.LOGGER.warn("CreditManager storage is already leased by another process: {}", dataDirectory);
        } else {
            CreditManagerClient.LOGGER.error("CreditManager storage initialization failed: {}", storageFailureReason);
        }
    }

    private static StateSnapshot snapshot() {
        return new StateSnapshot(dataDirectory, initializedDirectory, backupMirrorDirectory, storageLocation,
                storageLease, storageAccessState, dataDirectoryCreated, storageConfig, autoStorageLocation,
                storageFailureReason, backupMirrorStatus);
    }

    private static void restore(StateSnapshot snapshot) {
        dataDirectory = snapshot.dataDirectory();
        initializedDirectory = snapshot.initializedDirectory();
        backupMirrorDirectory = snapshot.backupMirrorDirectory();
        storageLocation = snapshot.storageLocation();
        storageLease = snapshot.storageLease();
        storageAccessState = snapshot.storageAccessState();
        dataDirectoryCreated = snapshot.dataDirectoryCreated();
        storageConfig = snapshot.storageConfig();
        autoStorageLocation = snapshot.autoStorageLocation();
        storageFailureReason = snapshot.storageFailureReason();
        backupMirrorStatus = snapshot.backupMirrorStatus();
    }

    private static LeaseReleaseResult closeLease(ProcessStorageLease lease) {
        if (lease == null) return new LeaseReleaseResult(true, "");
        try {
            lease.close();
            return new LeaseReleaseResult(true, "");
        } catch (IOException exception) {
            if (lease.isHeld() && !retainedLeases.contains(lease)) retainedLeases.add(lease);
            return new LeaseReleaseResult(false, safeMessage(exception));
        }
    }

    private static String safeMessage(Throwable exception) {
        String message = exception == null ? null : exception.getMessage();
        return message == null || message.isBlank()
                ? exception == null ? "unbekannter Fehler" : exception.getClass().getSimpleName() : message;
    }

    private static String sanitizePath(Path path) {
        if (path == null) return "nicht verfügbar";
        return sanitizeText(path.toString());
    }

    private static String sanitizeText(String value) {
        if (value == null || value.isBlank()) return "nicht verfügbar";
        String result = value;
        String[][] replacements = {
                {Optional.ofNullable(System.getenv("APPDATA")).orElse(""), "%APPDATA%"},
                {System.getProperty("user.home", ""), "%USER_HOME%"}
        };
        for (String[] replacement : replacements) {
            String prefix = replacement[0];
            if (prefix.isBlank()) continue;
            result = replaceIgnoreCase(result, prefix, replacement[1]);
        }
        return result;
    }

    private static String replaceIgnoreCase(String value, String searched, String replacement) {
        String lowerValue = value.toLowerCase(Locale.ROOT);
        String lowerSearched = searched.toLowerCase(Locale.ROOT);
        int match = lowerValue.indexOf(lowerSearched);
        if (match < 0) return value;
        StringBuilder sanitized = new StringBuilder(value.length());
        int cursor = 0;
        while (match >= 0) {
            sanitized.append(value, cursor, match).append(replacement);
            cursor = match + searched.length();
            match = lowerValue.indexOf(lowerSearched, cursor);
        }
        return sanitized.append(value, cursor, value.length()).toString();
    }

    private record StateSnapshot(Path dataDirectory, Path initializedDirectory, Path backupMirrorDirectory,
                                 StorageRootResolver.StorageLocation storageLocation, ProcessStorageLease storageLease,
                                 StorageAccessState storageAccessState, boolean dataDirectoryCreated,
                                 StorageConfig storageConfig, StorageRootResolver.StorageLocation autoStorageLocation,
                                 String storageFailureReason, String backupMirrorStatus) { }

    public static final class PreparedStorage implements AutoCloseable {
        private final StorageConfig config;
        private final StorageRootResolver.StorageLocation autoLocation;
        private final StorageRootResolver.StorageLocation location;
        private final Path dataDirectory;
        private final Path backupMirrorDirectory;
        private final String backupMirrorStatus;
        private final StorageAccessState accessState;
        private final String failureReason;
        private final boolean reuseCurrentLease;
        private final boolean dataDirectoryCreated;
        private ProcessStorageLease lease;
        private boolean activated;

        private PreparedStorage(StorageConfig config, StorageRootResolver.StorageLocation autoLocation,
                                StorageRootResolver.StorageLocation location, Path dataDirectory,
                                Path backupMirrorDirectory, String backupMirrorStatus,
                                ProcessStorageLease lease, boolean reuseCurrentLease,
                                StorageAccessState accessState, String failureReason,
                                boolean dataDirectoryCreated) {
            this.config = config == null ? StorageConfig.auto() : config;
            this.autoLocation = autoLocation;
            this.location = location;
            this.dataDirectory = dataDirectory;
            this.backupMirrorDirectory = backupMirrorDirectory;
            this.backupMirrorStatus = backupMirrorStatus == null ? "Backup-Mirror nicht verfügbar." : backupMirrorStatus;
            this.lease = lease;
            this.reuseCurrentLease = reuseCurrentLease;
            this.accessState = accessState;
            this.failureReason = failureReason == null ? "" : failureReason;
            this.dataDirectoryCreated = dataDirectoryCreated;
        }

        private static PreparedStorage ready(StorageConfig config, StorageRootResolver.StorageLocation autoLocation,
                                             StorageRootResolver.StorageLocation location, Path dataDirectory,
                                             Path backupMirrorDirectory, String backupMirrorStatus,
                                             ProcessStorageLease lease, boolean reuseCurrentLease,
                                             StorageAccessState state, boolean created) {
            return new PreparedStorage(config, autoLocation, location, dataDirectory, backupMirrorDirectory,
                    backupMirrorStatus, lease, reuseCurrentLease, state, "", created);
        }

        private static PreparedStorage failed(StorageConfig config, StorageRootResolver.StorageLocation autoLocation,
                                              StorageRootResolver.StorageLocation location, StorageAccessState state,
                                              String message) {
            Path root = location == null ? null : location.canonicalRoot();
            return failed(config, autoLocation, location, state, message, root, null,
                    "Backup-Mirror deaktiviert: Storage-Vorbereitung ist fehlgeschlagen.");
        }

        private static PreparedStorage failed(StorageConfig config, StorageRootResolver.StorageLocation autoLocation,
                                              StorageRootResolver.StorageLocation location, StorageAccessState state,
                                              String message, Path root, Path mirror, String mirrorStatus) {
            return new PreparedStorage(config, autoLocation, location, root, mirror, mirrorStatus,
                    null, false, state, message, false);
        }

        public StorageConfig config() { return config; }
        public StorageRootResolver.StorageLocation autoLocation() { return autoLocation; }
        public StorageRootResolver.StorageLocation location() { return location; }
        public Path dataDirectory() { return dataDirectory; }
        public Path backupMirrorDirectory() { return backupMirrorDirectory; }
        public String backupMirrorStatus() { return backupMirrorStatus; }
        public StorageAccessState accessState() { return accessState; }
        public String failureReason() { return failureReason; }
        public boolean reuseCurrentLease() { return reuseCurrentLease; }
        public boolean dataDirectoryCreated() { return dataDirectoryCreated; }
        public boolean success() {
            return accessState == StorageAccessState.PRIMARY || accessState == StorageAccessState.EXTERNALLY_MANAGED;
        }

        private ProcessStorageLease takeLease() {
            ProcessStorageLease value = lease;
            lease = null;
            return value;
        }

        @Override
        public void close() {
            synchronized (FileManager.class) {
                if (activated || lease == null) return;
                closeLease(takeLease());
            }
        }
    }

    public static final class StorageTransition {
        private final StateSnapshot previous;
        private final ProcessStorageLease activatedLease;
        private final boolean reusedLease;
        private boolean finished;

        private StorageTransition(StateSnapshot previous, ProcessStorageLease activatedLease, boolean reusedLease) {
            this.previous = previous;
            this.activatedLease = activatedLease;
            this.reusedLease = reusedLease;
        }

        public LeaseReleaseResult commit() {
            synchronized (FileManager.class) {
                if (finished) return new LeaseReleaseResult(false, "Storage-Wechsel wurde bereits abgeschlossen.");
                finished = true;
                if (reusedLease || previous.storageLease() == null || previous.storageLease() == activatedLease) {
                    return new LeaseReleaseResult(true, "");
                }
                return closeLease(previous.storageLease());
            }
        }

        public LeaseReleaseResult rollback() {
            synchronized (FileManager.class) {
                if (finished) return new LeaseReleaseResult(false, "Storage-Wechsel wurde bereits abgeschlossen.");
                finished = true;
                ProcessStorageLease newLease = reusedLease ? null : activatedLease;
                restore(previous);
                if (newLease == null || newLease == previous.storageLease()) return new LeaseReleaseResult(true, "");
                return closeLease(newLease);
            }
        }

        public Path previousDirectory() { return previous.dataDirectory(); }
        public Path activeDirectory() { return dataDirectory; }
    }

    public record StorageRetryResult(boolean success, StorageAccessState state, String message,
                                     boolean pathChanged) { }

    public record LeaseReleaseResult(boolean success, String message) { }

    public record StorageDiagnostics(StorageConfig.Mode mode, Path activePath, Path autoDetectedPath,
                                     String customPath, StorageRootResolver.ResolutionSource source,
                                     StorageAccessState accessState, List<String> labymodSignals,
                                     boolean leaseHeld, Path backupMirrorPath, String backupMirrorStatus,
                                     String failureReason,
                                     List<StorageRootResolver.StorageSignalEvidence> evidence) {
        public StorageDiagnostics(StorageConfig.Mode mode, Path activePath, Path autoDetectedPath,
                                  String customPath, StorageRootResolver.ResolutionSource source,
                                  StorageAccessState accessState, List<String> labymodSignals,
                                  boolean leaseHeld, Path backupMirrorPath, String backupMirrorStatus,
                                  String failureReason) {
            this(mode, activePath, autoDetectedPath, customPath, source, accessState, labymodSignals,
                    leaseHeld, backupMirrorPath, backupMirrorStatus, failureReason, List.of());
        }

        public StorageDiagnostics {
            labymodSignals = labymodSignals == null ? List.of() : List.copyOf(labymodSignals);
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }

        public Path effectivePath() {
            return activePath;
        }

        public String sanitizedText() {
            List<String> lines = new ArrayList<>(List.of(
                    "CreditManager Storage-Diagnose",
                    "Modus: " + mode,
                    "Aktiver Pfad: " + sanitizePath(activePath),
                    "Auto-Kandidat: " + sanitizePath(autoDetectedPath),
                    "Custom-Pfad: " + sanitizeText(customPath),
                    "Resolution Source: " + source,
                    "Storage State: " + accessState,
                    "LabyMod-Signale: " + (labymodSignals.isEmpty() ? "keine" : String.join(", ", labymodSignals)),
                    "Lease: " + (leaseHeld ? "gehalten" : "nicht gehalten"),
                    "Backup-Mirror: " + sanitizePath(backupMirrorPath),
                    "Mirror-Status: " + sanitizeText(backupMirrorStatus),
                    "Fehler: " + sanitizeText(failureReason)));
            for (StorageRootResolver.StorageSignalEvidence item : evidence) {
                lines.add("Signal " + item.name() + ": " + item.status() + " (" + item.confidence()
                        + ") – " + sanitizeText(item.reason()));
            }
            return String.join(System.lineSeparator(), lines);
        }
    }

    public static Path getDataDirectory() {
        return dataDirectory;
    }

    public static Path getCreditsFile() {
        return dataDirectory.resolve("credits.json");
    }

    public static Path getCreditStateFile() {
        return dataDirectory.resolve("credit_state.json");
    }

    public static Path getPlayersFile() {
        return dataDirectory.resolve("players.json");
    }

    public static Path getPaymentsFile() {
        return dataDirectory.resolve("payments.json");
    }

    public static Path getTransactionsFile() {
        return dataDirectory.resolve("transactions.json");
    }

    public static Path getCreditEventsFile() {
        return dataDirectory.resolve("credit_events.json");
    }

    public static Path getClientConfigFile() {
        return dataDirectory.resolve("client_config.json");
    }

    public static Path getDatabaseFile() {
        return dataDirectory.resolve("creditmanager");
    }

    public static Path getDatabaseStorageFile() {
        return dataDirectory.resolve("creditmanager.mv.db");
    }

    public static Path getStorageIdentityFile() {
        return dataDirectory.resolve("storage_identity.json");
    }

    public static Path getLegacyDataDirectory() {
        return storageLocation == null ? null : storageLocation.legacyRoot();
    }

    public static Path getLegacyArchiveDirectory() {
        return dataDirectory.resolve("legacy-json");
    }

    public static Path getBackupFile(String originalName) {
        boolean h2Database = originalName.endsWith(".mv.db");
        int extension = h2Database ? originalName.length() - ".mv.db".length() : originalName.lastIndexOf('.');
        String base = extension > 0 ? originalName.substring(0, extension) : originalName;
        String suffix = h2Database ? ".mv.db" : extension > 0 ? originalName.substring(extension) : ".bak";
        String backupName = base + "_backup_" + System.currentTimeMillis() + '_' + java.util.UUID.randomUUID() + suffix;
        return dataDirectory.resolve("backups").resolve(backupName);
    }

    public static Path getBackupDirectory() {
        return dataDirectory.resolve("backups");
    }

    public static Path getBackupMirrorDirectory() {
        return backupMirrorDirectory;
    }

    public static Path getBackupManifestFile() {
        return getBackupDirectory().resolve("manifest.json");
    }

    public static Path getRecoveryDirectory() {
        return dataDirectory.resolve("recovery");
    }

    public static Path getQuarantineDirectory() {
        return getRecoveryDirectory().resolve("quarantine");
    }

    public static Path getRecoveryValidationDirectory() {
        return getRecoveryDirectory().resolve("validation");
    }

    public static Path getDiscardRecoveryDirectory() {
        return getRecoveryDirectory().resolve("discard-snapshots");
    }

    public static void tidyAfterSuccessfulSave() {
        try {
            Path activeRoot = dataDirectory;
            if (activeRoot == null) return;
            Path backups = activeRoot.resolve("backups");
            if (Files.exists(backups, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isDirectory(backups, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("CreditManager backup directory is not a safe directory");
            }
            Files.createDirectories(backups);
            java.util.Map<String, java.util.List<Path>> groups = new java.util.HashMap<>();
            try (var files = Files.newDirectoryStream(backups)) {
                int count = 0;
                for (Path path : files) {
                    if (++count > 4096) throw new IOException("CreditManager file backup scan limit exceeded");
                    String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                    if (!knownJsonBackup(name)) continue;
                    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                        throw new IOException("CreditManager file backup is not a safe regular file: " + path.getFileName());
                    }
                    groups.computeIfAbsent(backupType(path), ignored -> new java.util.ArrayList<>()).add(path);
                }
            }
            groups.values().forEach(group -> group.stream()
                    .sorted(Comparator.comparingLong(FileManager::modified).reversed())
                    .skip(12).forEach(path -> archiveRetiredBackup(path, activeRoot)));
        } catch (IOException exception) {
            CreditManagerClient.LOGGER.warn("Could not tidy CreditManager data directory", exception);
        }
    }

    private static boolean knownJsonBackup(String name) {
        return name.endsWith(".json") && (name.startsWith("client_config_backup_")
                || name.startsWith("credits_backup_")
                || name.startsWith("payments_backup_")
                || name.startsWith("credit_events_backup_"));
    }

    private static long modified(Path path) { try { return Files.getLastModifiedTime(path).toMillis(); } catch (IOException ignored) { return 0L; } }
    private static String backupType(Path path) {
        String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        int marker = name.indexOf("_backup_");
        return marker > 0 ? name.substring(0, marker) : name;
    }
    private static void archiveRetiredBackup(Path path, Path activeRoot) {
        Path recovery = activeRoot.resolve("recovery");
        Path target = recovery.resolve("retired-file-backups").resolve(path.getFileName() + "." + UUID.randomUUID());
        try {
            if (Files.exists(recovery, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isDirectory(recovery, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("CreditManager recovery directory is not a safe directory");
            }
            if (Files.exists(target.getParent(), LinkOption.NOFOLLOW_LINKS)
                    && !Files.isDirectory(target.getParent(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("CreditManager retired backup directory is not a safe directory");
            }
            Files.createDirectories(target.getParent());
            try {
                Files.move(path, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(path, target);
            }
        } catch (IOException exception) {
            CreditManagerClient.LOGGER.warn("Could not archive retired CreditManager file backup: {}", path, exception);
        }
    }

    public enum StorageAccessState {
        UNINITIALIZED,
        PRIMARY,
        EXTERNALLY_MANAGED,
        SECONDARY_INSTANCE,
        STORAGE_CONFIGURATION_INVALID,
        STORAGE_LOCATION_UNRESOLVED,
        STORAGE_IO_FAILED,
        RELEASED
    }
}
