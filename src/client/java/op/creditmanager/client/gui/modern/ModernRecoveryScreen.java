package op.creditmanager.client.gui.modern;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import op.creditmanager.client.CreditManagerClient;
import op.creditmanager.client.core.CreditManager;
import op.creditmanager.client.core.CreditRepository;
import op.creditmanager.client.gui.modern.query.ModernQueryExecutor;
import op.creditmanager.client.gui.modern.recovery.RecoveryActionController;
import op.creditmanager.client.gui.modern.recovery.RecoveryActionExecutor;
import op.creditmanager.client.gui.modern.recovery.RecoveryActionPolicy;
import op.creditmanager.client.gui.modern.recovery.RecoveryTechnicalFinalizer;
import op.creditmanager.client.gui.modern.widget.ModernScrollArea;
import op.creditmanager.client.storage.DataHealth;
import op.creditmanager.client.storage.FileManager;
import op.creditmanager.client.storage.StorageConfig;
import op.creditmanager.client.storage.StorageRootResolver;
import op.creditmanager.client.storage.db.DatabaseManager;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public final class ModernRecoveryScreen extends ModernBaseScreen {
    private final ModernScrollArea scroll = new ModernScrollArea();
    private final RecoveryActionController actionController = new RecoveryActionController();
    private final RecoveryActionPolicy actionPolicy = new RecoveryActionPolicy();
    private final RecoveryTechnicalFinalizer technicalFinalizer = RecoveryTechnicalFinalizer.production();
    private Map<RecoveryActionPolicy.Action, ModernLayout.Bounds> recoveryButtons = Map.of();
    private int viewportY;
    private int viewportHeight;
    private boolean confirmEmptyDatabase;
    private RecoveryViewState viewState = RecoveryViewState.loading();
    private CompletableFuture<RecoverySnapshot> pendingLoad;
    private long loadSequence;
    private boolean disposed;
    private volatile DatabaseManager.ManualBackupResult lastManualBackupResult;
    private volatile DatabaseManager.StorageChangeResult lastStorageChangeResult;
    private volatile DatabaseManager.StorageConfigurationRepairResult lastStorageConfigurationRepairResult;

    public ModernRecoveryScreen(CreditManager manager) {
        super(manager, null, "Datenwiederherstellung", "settings");
    }

    @Override
    protected boolean handleSidebarClick(Click click) {
        return false;
    }

    @Override
    protected void init() {
        super.init();
        disposed = false;
        actionController.reopen();
        refreshViewState();
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderShell(context, mouseX, mouseY);
        DatabaseManager.DatabaseAvailability availability = DatabaseManager.getInstance().availability();
        RecoveryActionPolicy.Decision decision = actionPolicy.evaluate(availability, actionController.isRunning());
        int count = decision.visibleActions().size();
        int minimumButtonWidth = decision.isVisible(RecoveryActionPolicy.Action.REPAIR_STORAGE_CONFIG) ? 190 : 76;
        int buttonHeight = count == 0 ? 0 : ModernLayout.stack(contentWidth, count, minimumButtonWidth, 8)
                ? count * 23 + (count - 1) * 8 : 23;
        int buttonY = contentY + contentHeight - buttonHeight;
        List<ModernLayout.Bounds> bounds = ModernLayout.buttonRow(contentX, buttonY, contentWidth, count,
                minimumButtonWidth, 23, 8);
        Map<RecoveryActionPolicy.Action, ModernLayout.Bounds> mapped = new LinkedHashMap<>();
        for (int index = 0; index < count; index++) mapped.put(decision.visibleActions().get(index), bounds.get(index));
        recoveryButtons = Map.copyOf(mapped);

        viewportY = contentY + 6;
        viewportHeight = Math.max(34, buttonY - viewportY - (count == 0 ? 0 : 8));
        List<String> lines = new ArrayList<>(viewState.lines());
        if (actionController.isRunning()) lines.addFirst("Aktion läuft: " + actionLabel(actionController.state().action()));
        int lineHeight = textRenderer.fontHeight + 5;
        int cardContentHeight = 44 + lines.size() * lineHeight + 10;
        scroll.setBounds(contentX, viewportY, contentWidth, viewportHeight, cardContentHeight);
        scroll.tick(mouseX, mouseY);
        int y = viewportY - scroll.offset();
        context.enableScissor(contentX, viewportY, contentX + contentWidth, viewportY + viewportHeight);
        ModernUi.card(context, contentX, y, contentWidth - (scroll.isScrollable() ? 8 : 0), cardContentHeight, false);
        ModernUi.drawGuiText(context, textRenderer, actionPolicy.title(availability), contentX + 12, y + 12, ModernUi.theme().danger);
        ModernUi.drawTruncated(context, textRenderer, actionPolicy.description(availability),
                contentX + 12, y + 28, Math.max(40, contentWidth - 28), ModernUi.theme().warning);
        int lineY = y + 50;
        for (String line : lines) {
            ModernUi.drawTruncated(context, textRenderer, line, contentX + 12, lineY,
                    Math.max(40, contentWidth - 28), ModernUi.theme().muted);
            lineY += lineHeight;
        }
        context.disableScissor();
        scroll.renderScrollbar(context, mouseX, mouseY);

        for (RecoveryActionPolicy.Action action : decision.visibleActions()) {
            ModernLayout.Bounds button = recoveryButtons.get(action);
            boolean enabled = decision.isEnabled(action);
            ModernUi.button(context, textRenderer, button.x(), button.y(), button.width(), button.height(),
                    actionLabel(action), actionColor(action), enabled && ModernUi.contains(mouseX, mouseY,
                            button.x(), button.y(), button.width(), button.height()));
        }
        super.render(context, mouseX, mouseY, delta);
    }

    private RecoverySnapshot loadSnapshot() {
        List<String> lines = new ArrayList<>();
        DatabaseManager database = DatabaseManager.getInstance();
        FileManager.StorageDiagnostics diagnostics = FileManager.storageDiagnostics();
        lines.add("Status: " + database.availability());
        lines.add("Storage-Modus: " + diagnostics.mode());
        lines.add("Aktiver Datenpfad: " + path(diagnostics.activePath()));
        lines.add("Auto-Kandidat: " + path(diagnostics.autoDetectedPath()));
        lines.add("Custom-Pfad: " + (diagnostics.customPath().isBlank() ? "nicht gesetzt" : diagnostics.customPath()));
        lines.add("Resolution Source: " + value(diagnostics.source()));
        lines.add("Storage Access State: " + diagnostics.accessState());
        lines.add("LabyMod-Signale: " + (diagnostics.labymodSignals().isEmpty()
                ? "keine" : String.join(", ", diagnostics.labymodSignals())));
        for (StorageRootResolver.StorageSignalEvidence evidence : diagnostics.evidence()) {
            if (evidence.status() != StorageRootResolver.EvidenceStatus.SELECTED) {
                lines.add("Signal " + evidence.name() + ": " + evidence.status() + " – " + evidence.reason());
            }
        }
        lines.add("Lease: " + (diagnostics.leaseHeld() ? "gehalten" : "nicht gehalten"));
        lines.add("Backup-Mirror: " + (diagnostics.backupMirrorPath() == null
                ? diagnostics.backupMirrorStatus() : diagnostics.backupMirrorPath()));
        if (diagnostics.activePath() != null) {
            lines.add("Datenbank: " + diagnostics.activePath().resolve("creditmanager.mv.db"));
        }
        String recoveryMessage = database.recoveryMessage();
        if (!recoveryMessage.isBlank()) lines.add("• " + recoveryMessage);

        if (FileManager.databaseAccessAllowed()) {
            List<DatabaseManager.AvailableBackup> available = database.listAvailableBackups();
            long restorable = available.stream().filter(value -> value.entry().automaticRestoreEligible()).count();
            long snapshots = available.stream().filter(value -> value.entry().artifactType()
                    == DatabaseManager.BackupArtifactType.RECOVERY_SNAPSHOT).count();
            long local = available.stream().filter(value -> value.source() == DatabaseManager.BackupSource.LOCAL
                    || value.source() == DatabaseManager.BackupSource.LOCAL_AND_MIRROR).count();
            long mirror = available.stream().filter(value -> value.source() == DatabaseManager.BackupSource.MIRROR
                    || value.source() == DatabaseManager.BackupSource.LOCAL_AND_MIRROR).count();
            lines.add("Wiederherstellbare Backups: " + restorable);
            lines.add("Recovery-Snapshots: " + snapshots);
            lines.add("Backup-Quellen: lokal " + local + ", Mirror " + mirror);
            DatabaseManager.BackupProtectionMetrics metrics = database.backupProtectionMetrics();
            lines.add("DB-Revision: " + metrics.currentRevision());
            lines.add("Lokales Backup: Rev. " + metrics.latestLocalBackupRevision() + ", Alter " + backupAge(metrics.latestLocalBackupAt()));
            lines.add("Mirror-Backup: Rev. " + metrics.latestMirrorBackupRevision() + ", Alter " + backupAge(metrics.latestMirrorBackupAt()));
            lines.add("Backup-Schutz: " + metrics.protectionState());
            lines.add("Backup-Lag: " + metrics.backupLagRevisions() + " Revision(en)");
            lines.add("Checkpoint ausstehend: " + (metrics.checkpointPending() ? "ja" : "nein")
                    + ", Fehlerfolge: " + metrics.consecutiveBackupFailures());
        } else {
            lines.add("Backups: nicht lesbar, solange kein sicherer Primärzugriff besteht");
        }
        for (String reason : DataHealth.reasons()) lines.add("• " + reason);
        for (CreditRepository.RecoveryRecord record : manager.getRecoveryRecords()) lines.add("• " + record.message());
        return new RecoverySnapshot(List.copyOf(lines));
    }

    private void refreshViewState() {
        long sequence = ++loadSequence;
        ModernQueryExecutor.cancel(this);
        if (pendingLoad != null) pendingLoad.cancel(true);
        viewState = RecoveryViewState.loading();
        pendingLoad = ModernQueryExecutor.submitLatest(this, this::loadSnapshot);
        pendingLoad.whenComplete((snapshot, error) -> MinecraftClient.getInstance().execute(() -> {
            if (disposed || sequence != loadSequence || MinecraftClient.getInstance().currentScreen != this) return;
            viewState = error == null ? RecoveryViewState.ready(snapshot.lines())
                    : RecoveryViewState.error("Recovery-Informationen konnten nicht geladen werden.");
            pendingLoad = null;
        }));
    }

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        if (click.button() != 0) return super.mouseClicked(click, doubled);
        if (scroll.mouseClicked(click.x(), click.y(), click.button())) return true;
        DatabaseManager.DatabaseAvailability availability = DatabaseManager.getInstance().availability();
        RecoveryActionPolicy.Decision decision = actionPolicy.evaluate(availability, actionController.isRunning());
        for (RecoveryActionPolicy.Action action : decision.visibleActions()) {
            ModernLayout.Bounds button = recoveryButtons.get(action);
            if (button == null || !ModernUi.contains(click.x(), click.y(), button.x(), button.y(), button.width(), button.height())) continue;
            if (decision.isEnabled(action)) execute(action);
            return true;
        }
        return super.mouseClicked(click, doubled);
    }

    private void execute(RecoveryActionPolicy.Action action) {
        switch (action) {
            case REPAIR_STORAGE_CONFIG -> {
                lastStorageConfigurationRepairResult = null;
                startRecoveryAction(RecoveryActionController.Action.REPAIR_STORAGE_CONFIG, () -> {
                    lastStorageConfigurationRepairResult = DatabaseManager.getInstance().repairStorageConfiguration();
                    return lastStorageConfigurationRepairResult.success();
                });
            }
            case CHANGE_PATH -> MinecraftClient.getInstance().setScreen(new ModernStorageSettingsScreen(manager, this));
            case COPY_DIAGNOSTICS -> {
                MinecraftClient.getInstance().keyboard.setClipboard(FileManager.storageDiagnostics().sanitizedText());
                toastSuccess("Storage-Diagnose wurde kopiert.");
            }
            case AUTO_DETECT -> {
                lastStorageChangeResult = null;
                startRecoveryAction(RecoveryActionController.Action.AUTO_DETECT, () -> {
                    lastStorageChangeResult = DatabaseManager.getInstance().applyStorageConfiguration(StorageConfig.auto());
                    return lastStorageChangeResult.success();
                });
            }
            case RETRY_PRIMARY -> startRecoveryAction(RecoveryActionController.Action.RETRY_PRIMARY,
                    manager::recheckAndRepairDatabase);
            case RECHECK -> startRecoveryAction(RecoveryActionController.Action.RECHECK,
                    manager::recheckAndRepairDatabase);
            case REPAIR -> startRecoveryAction(RecoveryActionController.Action.REPAIR,
                    manager::recheckAndRepairDatabase);
            case HEALTHY_BACKUP -> startRecoveryAction(RecoveryActionController.Action.HEALTHY_BACKUP, () -> {
                lastManualBackupResult = manager.createHealthyBackupNow();
                return lastManualBackupResult.localSuccess();
            });
            case SNAPSHOT -> startRecoveryAction(RecoveryActionController.Action.SNAPSHOT, manager::createSafetyBackup);
            case RESTORE -> startRecoveryAction(RecoveryActionController.Action.RESTORE, manager::restoreLatestSafetyBackup);
            case CREATE_EMPTY -> {
                if (!confirmEmptyDatabase) {
                    confirmEmptyDatabase = true;
                    toastWarning("Die beschädigte Datei bleibt in Quarantäne. Zum Erstellen erneut klicken.");
                } else {
                    startRecoveryAction(RecoveryActionController.Action.CREATE_EMPTY,
                            manager::createEmptyDatabaseAfterPhysicalRecovery);
                }
            }
        }
    }

    private void startRecoveryAction(RecoveryActionController.Action action, Supplier<Boolean> operation) {
        actionController.start(action, operation, RecoveryActionExecutor.get(),
                runnable -> MinecraftClient.getInstance().execute(runnable), technicalFinalizer,
                this::completeRecoveryAction);
    }

    private void completeRecoveryAction(RecoveryActionController.Result result) {
        if (result.error() != null) CreditManagerClient.LOGGER.error("Recovery action {} failed", result.action(), result.error());
        if (!result.success()) {
            toastError(failureMessage(result));
            refreshViewState();
            return;
        }
        switch (result.action()) {
            case HEALTHY_BACKUP -> {
                DatabaseManager.ManualBackupResult backup = lastManualBackupResult;
                if (backup != null && backup.mirrorSuccess()) toastSuccess(backup.message());
                else if (backup != null) toastWarning(backup.message());
                refreshViewState();
            }
            case SNAPSHOT -> {
                toastSuccess("Recovery-Snapshot wurde erstellt und ist nicht automatisch restore-fähig.");
                refreshViewState();
            }
            case PATH_CHECK, APPLY_STORAGE -> refreshViewState();
            case REPAIR_STORAGE_CONFIG, REPAIR, RECHECK, RETRY_PRIMARY, RESTORE, CREATE_EMPTY, AUTO_DETECT -> {
                toastSuccess(successMessage(result.action()));
                MinecraftClient.getInstance().setScreen(new ModernMainScreen(manager));
            }
        }
    }

    private String failureMessage(RecoveryActionController.Result result) {
        if (result.error() instanceof RecoveryTechnicalFinalizer.TechnicalCompletionException
                && result.error().getMessage() != null) return result.error().getMessage();
        RecoveryActionController.Action action = result.action();
        String databaseReason = DatabaseManager.getInstance().recoveryMessage();
        String storageReason = FileManager.storageFailureReason();
        return switch (action) {
            case REPAIR_STORAGE_CONFIG -> lastStorageConfigurationRepairResult == null
                    ? "Storage-Konfiguration konnte nicht sicher repariert werden."
                    : lastStorageConfigurationRepairResult.message();
            case REPAIR -> "Schema konnte noch nicht vollständig repariert werden. " + databaseReason;
            case RECHECK, RETRY_PRIMARY -> !databaseReason.isBlank() ? databaseReason
                    : !storageReason.isBlank() ? storageReason : "Datenprüfung ist weiterhin erforderlich.";
            case AUTO_DETECT, APPLY_STORAGE -> lastStorageChangeResult == null
                    ? "Storage-Konfiguration konnte nicht übernommen werden." : lastStorageChangeResult.message();
            case HEALTHY_BACKUP -> lastManualBackupResult == null
                    ? "Gesundes Backup konnte nicht erstellt werden." : lastManualBackupResult.message();
            case SNAPSHOT -> "Recovery-Snapshot konnte nicht erstellt werden.";
            case RESTORE -> "Keine valide Sicherung mit passender Storage-Identität konnte wiederhergestellt werden.";
            case CREATE_EMPTY -> "Neue Datenbank konnte nicht sicher erstellt werden.";
            case PATH_CHECK -> "Datenpfad konnte nicht bestätigt werden.";
        };
    }

    private String successMessage(RecoveryActionController.Action action) {
        return switch (action) {
            case REPAIR_STORAGE_CONFIG -> lastStorageConfigurationRepairResult == null
                    ? "Storage-Konfiguration wurde sicher repariert."
                    : lastStorageConfigurationRepairResult.message();
            case REPAIR -> "Schema erfolgreich geprüft und repariert.";
            case RECHECK -> "Storage und Datenbank wurden erneut geprüft.";
            case RETRY_PRIMARY -> "Primärzugriff wurde hergestellt und die Datenbank geprüft.";
            case RESTORE -> "Valide Sicherung wurde geladen.";
            case CREATE_EMPTY -> "Neue leere Datenbank erstellt. Die beschädigte Datei bleibt in Quarantäne.";
            case AUTO_DETECT -> lastStorageChangeResult == null
                    ? "Automatische Storage-Erkennung war erfolgreich." : lastStorageChangeResult.message();
            default -> "Aktion wurde erfolgreich abgeschlossen.";
        };
    }

    private String actionLabel(RecoveryActionPolicy.Action action) {
        return switch (action) {
            case REPAIR_STORAGE_CONFIG -> "Storage-Konfiguration reparieren";
            case CHANGE_PATH -> "Speicherpfad ändern";
            case AUTO_DETECT -> "Automatisch erkennen";
            case RECHECK -> "Neu prüfen";
            case RETRY_PRIMARY -> "Primärzugriff erneut versuchen";
            case REPAIR -> "Schema reparieren";
            case HEALTHY_BACKUP -> "Gesundes Backup jetzt";
            case SNAPSHOT -> "Snapshot sichern";
            case RESTORE -> "Backup laden";
            case CREATE_EMPTY -> confirmEmptyDatabase ? "Erneut bestätigen" : "Neue leere DB";
            case COPY_DIAGNOSTICS -> "Diagnose kopieren";
        };
    }

    private int actionColor(RecoveryActionPolicy.Action action) {
        return switch (action) {
            case CREATE_EMPTY -> ModernUi.theme().buttonDanger;
            case REPAIR_STORAGE_CONFIG, REPAIR, HEALTHY_BACKUP, CHANGE_PATH -> ModernUi.theme().buttonPrimary;
            default -> ModernUi.theme().buttonNeutral;
        };
    }

    private String actionLabel(RecoveryActionController.Action action) {
        if (action == null) return "Recovery";
        return switch (action) {
            case REPAIR_STORAGE_CONFIG -> "Storage-Konfiguration reparieren";
            case REPAIR -> "Schema reparieren";
            case RECHECK -> "Storage und Datenbank prüfen";
            case RETRY_PRIMARY -> "Primärzugriff prüfen";
            case HEALTHY_BACKUP -> "Gesundes Backup erstellen";
            case SNAPSHOT -> "Recovery-Snapshot sichern";
            case RESTORE -> "Backup wiederherstellen";
            case CREATE_EMPTY -> "Neue Datenbank erstellen";
            case PATH_CHECK -> "Datenpfad prüfen";
            case APPLY_STORAGE -> "Datenpfad umstellen";
            case AUTO_DETECT -> "Storage automatisch erkennen";
        };
    }

    private String backupAge(long createdAt) {
        if (createdAt <= 0L) return "unbekannt";
        long seconds = Math.max(0L, (System.currentTimeMillis() - createdAt) / 1_000L);
        if (seconds < 60L) return seconds + " s";
        long minutes = seconds / 60L;
        if (minutes < 60L) return minutes + " min";
        return minutes / 60L + " h";
    }

    private String path(Path path) {
        return path == null ? "nicht verfügbar" : path.toString();
    }

    private String value(Object value) {
        return value == null ? "nicht verfügbar" : value.toString();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (scroll.contains(mouseX, mouseY)) {
            scroll.scroll(verticalAmount);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    protected void clearTransientState() {
        disposed = true;
        loadSequence++;
        ModernQueryExecutor.cancel(this);
        if (pendingLoad != null) pendingLoad.cancel(true);
        pendingLoad = null;
        viewState = RecoveryViewState.loading();
        actionController.close();
        scroll.reset();
        super.clearTransientState();
    }

    private record RecoverySnapshot(List<String> lines) { }

    private record RecoveryViewState(Status status, List<String> lines) {
        private static RecoveryViewState loading() {
            return new RecoveryViewState(Status.LOADING, List.of("Recovery-Informationen werden geladen…"));
        }

        private static RecoveryViewState ready(List<String> lines) {
            return new RecoveryViewState(Status.READY, List.copyOf(lines));
        }

        private static RecoveryViewState error(String message) {
            return new RecoveryViewState(Status.ERROR, List.of(message));
        }

        private enum Status { LOADING, READY, ERROR }
    }
}
