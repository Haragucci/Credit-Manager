package op.creditmanager.client.gui.modern;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import op.creditmanager.client.CreditManagerClient;
import op.creditmanager.client.core.CreditManager;
import op.creditmanager.client.gui.modern.recovery.RecoveryActionController;
import op.creditmanager.client.gui.modern.recovery.RecoveryActionExecutor;
import op.creditmanager.client.gui.modern.recovery.RecoveryTechnicalFinalizer;
import op.creditmanager.client.gui.modern.theme.ModernThemePalette;
import op.creditmanager.client.storage.FileManager;
import op.creditmanager.client.storage.StorageConfig;
import op.creditmanager.client.storage.db.DatabaseManager;

import java.util.List;

public final class ModernStorageSettingsScreen extends ModernBaseScreen {
    private final RecoveryActionController actionController = new RecoveryActionController();
    private final RecoveryTechnicalFinalizer technicalFinalizer = RecoveryTechnicalFinalizer.production();
    private StorageConfig.Mode mode;
    private String draftPath;
    private TextFieldWidget pathField;
    private List<ModernLayout.Bounds> modeButtons = List.of();
    private List<ModernLayout.Bounds> actionButtons = List.of();
    private volatile String operationMessage = "";
    private volatile DatabaseManager.StorageChangeResult storageChangeResult;

    public ModernStorageSettingsScreen(CreditManager manager, Screen parent) {
        super(manager, parent, "Speicher & Backups", "settings");
        FileManager.StorageDiagnostics diagnostics = FileManager.storageDiagnostics();
        mode = diagnostics.mode();
        draftPath = diagnostics.customPath();
    }

    @Override
    protected void init() {
        super.init();
        clearChildren();
        actionController.reopen();
        pathField = ModernUi.configureGuiTextField(new TextFieldWidget(textRenderer, 0, 0, 1, 20, Text.empty()));
        pathField.setMaxLength(1024);
        pathField.setText(draftPath == null ? "" : draftPath);
        pathField.setChangedListener(value -> draftPath = value);
        ModernUi.setGuiPlaceholder(pathField, "D:\\CreditManager\\Data");
        addDrawableChild(pathField);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderShell(context, mouseX, mouseY);
        ModernThemePalette theme = ModernUi.theme();
        boolean running = actionController.isRunning();
        int gap = 7;
        int actionBlock = ModernLayout.stack(contentWidth, 4, 88, gap) ? 4 * 23 + 3 * gap : 23;
        int actionY = contentY + contentHeight - actionBlock;
        actionButtons = ModernLayout.buttonRow(contentX, actionY, contentWidth, 4, 88, 23, gap);
        int cardHeight = Math.max(1, actionY - contentY - 8);
        ModernUi.card(context, contentX, contentY, contentWidth, cardHeight, false);

        int innerX = contentX + 10;
        int innerWidth = Math.max(1, contentWidth - 20);
        modeButtons = ModernLayout.buttonRow(innerX, contentY + 10, innerWidth, 2, 80, 22, 8);
        drawModeButton(context, mouseX, mouseY, modeButtons.getFirst(), "Automatisch", StorageConfig.Mode.AUTO, running);
        drawModeButton(context, mouseX, mouseY, modeButtons.get(1), "Eigener Pfad", StorageConfig.Mode.CUSTOM, running);

        int modeHeight = ModernLayout.rowHeight(modeButtons, 0);
        int fieldLabelY = contentY + 10 + modeHeight + 9;
        ModernUi.drawGuiText(context, textRenderer, "Persistenter CreditManager-Datenpfad", innerX, fieldLabelY, theme.muted);
        int fieldY = fieldLabelY + 12;
        pathField.setPosition(innerX, fieldY);
        pathField.setWidth(innerWidth);
        pathField.setEditable(mode == StorageConfig.Mode.CUSTOM && !running);
        pathField.setVisible(fieldY + pathField.getHeight() <= contentY + cardHeight - 4);

        FileManager.StorageDiagnostics diagnostics = FileManager.storageDiagnostics();
        int lineY = fieldY + 29;
        int maxTextWidth = Math.max(20, innerWidth);
        drawInfo(context, "Aktiver Pfad: " + path(diagnostics.activePath()), innerX, lineY, maxTextWidth, theme.text);
        drawInfo(context, "Auto-Kandidat: " + path(diagnostics.autoDetectedPath()), innerX, lineY + 14, maxTextWidth, theme.muted);
        drawInfo(context, "Resolution Source: " + value(diagnostics.source()), innerX, lineY + 28, maxTextWidth, theme.muted);
        drawInfo(context, "Storage State: " + diagnostics.accessState(), innerX, lineY + 42, maxTextWidth,
                diagnostics.leaseHeld() ? theme.success : theme.warning);
        drawInfo(context, "LabyMod-Signale: " + (diagnostics.labymodSignals().isEmpty()
                ? "keine" : String.join(", ", diagnostics.labymodSignals())), innerX, lineY + 56, maxTextWidth, theme.muted);
        drawInfo(context, "Backup-Mirror: " + (diagnostics.backupMirrorPath() == null
                ? diagnostics.backupMirrorStatus() : diagnostics.backupMirrorPath()), innerX, lineY + 70, maxTextWidth, theme.muted);
        if (!operationMessage.isBlank()) {
            drawInfo(context, operationMessage, innerX, lineY + 88, maxTextWidth,
                    actionController.state().status() == RecoveryActionController.Status.ERROR ? theme.danger : theme.accent);
        }

        drawActionButton(context, mouseX, mouseY, 0, "Pfad prüfen", theme.buttonNeutral, !running);
        drawActionButton(context, mouseX, mouseY, 1, "Übernehmen", theme.buttonPrimary, !running);
        drawActionButton(context, mouseX, mouseY, 2, "Auf Automatisch", theme.buttonNeutral, !running);
        drawActionButton(context, mouseX, mouseY, 3, "Abbrechen", theme.buttonNeutral, !running);
        super.render(context, mouseX, mouseY, delta);
    }

    private void drawModeButton(DrawContext context, int mouseX, int mouseY, ModernLayout.Bounds bounds,
                                String label, StorageConfig.Mode buttonMode, boolean running) {
        int color = mode == buttonMode ? ModernUi.theme().buttonPrimary : ModernUi.theme().buttonNeutral;
        ModernUi.button(context, textRenderer, bounds.x(), bounds.y(), bounds.width(), bounds.height(), label, color,
                !running && ModernUi.contains(mouseX, mouseY, bounds.x(), bounds.y(), bounds.width(), bounds.height()));
    }

    private void drawActionButton(DrawContext context, int mouseX, int mouseY, int index, String label,
                                  int color, boolean enabled) {
        ModernLayout.Bounds bounds = actionButtons.get(index);
        ModernUi.button(context, textRenderer, bounds.x(), bounds.y(), bounds.width(), bounds.height(), label, color,
                enabled && ModernUi.contains(mouseX, mouseY, bounds.x(), bounds.y(), bounds.width(), bounds.height()));
    }

    private void drawInfo(DrawContext context, String text, int x, int y, int width, int color) {
        if (y + textRenderer.fontHeight <= contentY + Math.max(1, actionButtons.getFirst().y() - contentY - 8)) {
            ModernUi.drawTruncated(context, textRenderer, text, x, y, width, color);
        }
    }

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        if (handleSidebarClick(click)) return true;
        if (click.button() != 0 || actionController.isRunning()) return super.mouseClicked(click, doubled);
        if (contains(modeButtons, 0, click)) {
            mode = StorageConfig.Mode.AUTO;
            return true;
        }
        if (contains(modeButtons, 1, click)) {
            mode = StorageConfig.Mode.CUSTOM;
            pathField.setFocused(true);
            return true;
        }
        if (contains(actionButtons, 0, click)) {
            checkPath();
            return true;
        }
        if (contains(actionButtons, 1, click)) {
            applyConfiguration(configuration());
            return true;
        }
        if (contains(actionButtons, 2, click)) {
            mode = StorageConfig.Mode.AUTO;
            applyConfiguration(StorageConfig.auto());
            return true;
        }
        if (contains(actionButtons, 3, click)) {
            closeToParent();
            return true;
        }
        return super.mouseClicked(click, doubled);
    }

    private StorageConfig configuration() {
        return mode == StorageConfig.Mode.AUTO ? StorageConfig.auto() : StorageConfig.custom(pathField.getText());
    }

    private void checkPath() {
        StorageConfig candidate = configuration();
        actionController.start(RecoveryActionController.Action.PATH_CHECK, () -> {
            try (FileManager.PreparedStorage prepared = FileManager.prepareStorageConfiguration(candidate)) {
                operationMessage = prepared.success()
                        ? "Datenpfad, Überlappungen und Primärzugriff wurden erfolgreich geprüft."
                        : prepared.failureReason();
                return prepared.success();
            }
        }, RecoveryActionExecutor.get(), runnable -> MinecraftClient.getInstance().execute(runnable),
                technicalFinalizer, this::completeAction);
    }

    private void applyConfiguration(StorageConfig candidate) {
        storageChangeResult = null;
        actionController.start(candidate.mode() == StorageConfig.Mode.AUTO
                        ? RecoveryActionController.Action.AUTO_DETECT : RecoveryActionController.Action.APPLY_STORAGE,
                () -> {
                    storageChangeResult = DatabaseManager.getInstance().applyStorageConfiguration(candidate);
                    operationMessage = storageChangeResult.message();
                    return storageChangeResult.success();
                }, RecoveryActionExecutor.get(), runnable -> MinecraftClient.getInstance().execute(runnable),
                technicalFinalizer, this::completeAction);
    }

    private void completeAction(RecoveryActionController.Result result) {
        if (!result.success()) {
            if (result.error() != null) {
                CreditManagerClient.LOGGER.error("Storage settings action {} failed", result.action(), result.error());
                operationMessage = result.error() instanceof RecoveryTechnicalFinalizer.TechnicalCompletionException
                        ? result.error().getMessage()
                        : "Storage-Aktion ist unerwartet fehlgeschlagen: " + result.error().getClass().getSimpleName();
            }
            toastError(operationMessage.isBlank() ? "Storage-Prüfung ist fehlgeschlagen." : operationMessage);
            return;
        }
        if (result.action() == RecoveryActionController.Action.PATH_CHECK) {
            toastSuccess(operationMessage);
            return;
        }
        toastSuccess(operationMessage);
        if (parent instanceof ModernRecoveryScreen && DatabaseManager.getInstance().isHealthy()) {
            MinecraftClient.getInstance().setScreen(new ModernMainScreen(manager));
        } else {
            closeToParent();
        }
    }

    private boolean contains(List<ModernLayout.Bounds> bounds, int index, Click click) {
        if (index < 0 || index >= bounds.size()) return false;
        ModernLayout.Bounds value = bounds.get(index);
        return ModernUi.contains(click.x(), click.y(), value.x(), value.y(), value.width(), value.height());
    }

    private String path(java.nio.file.Path path) {
        return path == null ? "nicht verfügbar" : path.toString();
    }

    private String value(Object value) {
        return value == null ? "nicht verfügbar" : value.toString();
    }

    @Override
    protected void clearTransientState() {
        actionController.close();
        super.clearTransientState();
    }
}
