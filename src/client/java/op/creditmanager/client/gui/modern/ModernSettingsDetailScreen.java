package op.creditmanager.client.gui.modern;

import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;
import op.creditmanager.client.CreditManagerClient;
import op.creditmanager.client.config.ClientConfigManager;
import op.creditmanager.client.config.GuiFontMode;
import op.creditmanager.client.config.PaylogAutoLinkMode;
import op.creditmanager.client.core.CreditManager;
import op.creditmanager.client.gui.modern.theme.ColorUtil;
import op.creditmanager.client.gui.modern.theme.ModernThemeMode;
import op.creditmanager.client.gui.modern.theme.ModernThemePalette;
import op.creditmanager.client.gui.modern.widget.ModernScrollArea;
import op.creditmanager.client.gui.modern.recovery.RecoveryActionController;
import op.creditmanager.client.gui.modern.recovery.RecoveryActionExecutor;
import op.creditmanager.client.gui.modern.recovery.RecoveryTechnicalFinalizer;
import op.creditmanager.client.storage.FileManager;
import op.creditmanager.client.storage.StorageConfig;
import op.creditmanager.client.storage.db.DatabaseManager;

import java.util.List;

public class ModernSettingsDetailScreen extends ModernBaseScreen {
    public enum Category {
        DETECTION("Detection System", "Erkennung von Paylogs und Overlay-Nachrichten"),
        GUI("GUI", "Themes, Farben, Schriftart und Darstellung"),
        PAYLOGS("Paylogs", "Benachrichtigungen und Suchverhalten"),
        STATISTICS("Statistiken", "Zeitraum und Diagramm"),
        STORAGE("Speicher & Backups", "Datenpfad, Speicherstatus und Backup-Speicher"),
        ;

        private final String label;
        private final String description;

        Category(String label, String description) {
            this.label = label;
            this.description = description;
        }

        public String label() { return label; }
        public String description() { return description; }
    }

    private static final int ROW_HEIGHT = 37;
    private static final int PREVIEW_HEIGHT = 62;

    private final Category category;
    private final ModernScrollArea contentScroll = new ModernScrollArea();
    private final RecoveryActionController storageActions = new RecoveryActionController();
    private final RecoveryTechnicalFinalizer storageTechnicalFinalizer = RecoveryTechnicalFinalizer.production();
    private volatile String storageActionMessage = "";
    private int scrollY;
    private int scrollHeight;

    private record SettingOption(String label, String value, Boolean enabled) {
        private SettingOption(String label, String value) {
            this(label, value, null);
        }

        private boolean isToggle() {
            return enabled != null;
        }
    }

    public ModernSettingsDetailScreen(CreditManager manager, Screen parent, Category category) {
        super(manager, parent, category.label(), "settings");
        this.category = category;
    }

    @Override
    protected void init() {
        super.init();
        storageActions.reopen();
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderShell(context, mouseX, mouseY);
        List<SettingOption> options = options();
        scrollY = contentY + 8;
        scrollHeight = Math.max(26, contentY + contentHeight - scrollY - 4);
        int contentHeight = options.size() * ROW_HEIGHT + (category == Category.GUI ? PREVIEW_HEIGHT : 0);
        contentScroll.setBounds(contentX, scrollY, contentWidth, scrollHeight, contentHeight);
        contentScroll.tick(mouseX, mouseY);
        int offset = contentScroll.offset();

        context.enableScissor(contentX, scrollY, contentX + contentWidth, scrollY + scrollHeight);
        drawOptions(context, mouseX, mouseY, options, offset);
        if (category == Category.GUI) drawThemePreview(context, scrollY + options.size() * ROW_HEIGHT - offset);
        context.disableScissor();
        contentScroll.renderScrollbar(context, mouseX, mouseY);

        super.render(context, mouseX, mouseY, delta);
    }

    private List<SettingOption> options() {
        return switch (category) {
            case DETECTION -> List.of(
                    new SettingOption("Paylogs automatisch erkennen", "", ClientConfigManager.isAutomaticPaylogDetection()),
                    new SettingOption("Overlay-/Actionbar-Nachrichten prüfen", "", ClientConfigManager.isDetectPaylogsInOverlay()),
                    new SettingOption("Automatische Deal-Erkennung", paylogAutoLinkModeLabel(ClientConfigManager.getPaylogAutoLinkMode())),
                    new SettingOption("Überzahlung schließt Deal ab", "", ClientConfigManager.isCompleteDealOnPaylogOverpay()),
                    new SettingOption("Hinweis bei passendem Deal", "", ClientConfigManager.isNotifyWhenPaylogHasMatchingDeal()),
                    new SettingOption("Hinweis bei mehreren passenden Deals", "", ClientConfigManager.isNotifyWhenPaylogHasMultipleMatchingDeals()),
                    new SettingOption("Hinweis ohne passenden Deal", "", ClientConfigManager.isNotifyWhenPaylogHasNoMatchingDeal()));
            case GUI -> List.of(
                    new SettingOption("Schriftart", guiFontModeLabel(ClientConfigManager.getGuiFontMode())),
                    new SettingOption("Theme", themeModeLabel(ClientConfigManager.getModernThemeMode())),
                    new SettingOption("Main-Farbe", ColorUtil.toHex(ClientConfigManager.getCustomMainColor())),
                    new SettingOption("Akzent-Farbe", ColorUtil.toHex(ClientConfigManager.getCustomAccentColor())),
                    new SettingOption("Custom-Farben zurücksetzen", "Standard"));
            case PAYLOGS -> List.of(
                    new SettingOption("Paylogs anzeigen", "", ClientConfigManager.isShowAnyPaylogFlyIns()),
                    new SettingOption("Paylog-Deal-Detection anzeigen", "", ClientConfigManager.isShowDealDetectionPaylogFlyIns()),
                    new SettingOption("Suche", "Name · Betrag · Datum · Tippfehler"));
            case STATISTICS -> List.of(
                    new SettingOption("Standard-Zeitraum", periodLabel(ClientConfigManager.getStatisticsDefaultPeriodDays())),
                    new SettingOption("Statistik öffnen", "Diagramm & Filter"));
            case STORAGE -> {
                FileManager.StorageDiagnostics diagnostics = FileManager.storageDiagnostics();
                yield List.of(
                        new SettingOption("Modus", diagnostics.mode() == op.creditmanager.client.storage.StorageConfig.Mode.AUTO
                                ? "Automatisch" : "Eigener Pfad"),
                        new SettingOption("Aktiver Datenpfad", path(diagnostics.activePath())),
                        new SettingOption("Speicherpfad ändern", "Öffnen"),
                        new SettingOption("Resolution Source", value(diagnostics.source())),
                        new SettingOption("Storage State", diagnostics.accessState().name()),
                        new SettingOption("Backup-Mirror", diagnostics.backupMirrorPath() == null
                                ? diagnostics.backupMirrorStatus() : diagnostics.backupMirrorPath().toString()),
                        new SettingOption("Speicher erneut prüfen", storageActions.isRunning() ? "Prüfung läuft…" : "Starten"));
            }
        };
    }

    private void drawOptions(DrawContext context, int mouseX, int mouseY, List<SettingOption> options, int offset) {
        ModernThemePalette theme = ModernUi.theme();
        int first = Math.max(0, offset / ROW_HEIGHT);
        int last = Math.min(options.size(), first + scrollHeight / ROW_HEIGHT + 3);
        int width = contentWidth - (contentScroll.isScrollable() ? 8 : 0);
        for (int index = first; index < last; index++) {
            SettingOption option = options.get(index);
            int y = scrollY + index * ROW_HEIGHT - offset;
            boolean hovered = ModernUi.contains(mouseX, mouseY, contentX, y, width, ROW_HEIGHT - 6);
            ModernUi.card(context, contentX, y, width, ROW_HEIGHT - 6, hovered);
            if (option.isToggle()) {
                int toggleWidth = 34;
                int toggleHeight = 16;
                int toggleX = contentX + width - toggleWidth - 10;
                int toggleY = y + (ROW_HEIGHT - 6 - toggleHeight) / 2;
                ModernUi.drawTruncated(context, textRenderer, option.label(), contentX + 10, y + 10,
                        Math.max(18, toggleX - contentX - 18), theme.text);
                ModernUi.toggle(context, toggleX, toggleY, toggleWidth, toggleHeight, option.enabled(),
                        ModernUi.contains(mouseX, mouseY, toggleX, toggleY, toggleWidth, toggleHeight));
            } else {
                ModernUi.drawTruncated(context, textRenderer, option.label(), contentX + 10, y + 10, width - 145, theme.text);
                int valueWidth = Math.max(20, Math.min(width / 2, width - 28));
                String displayed = textRenderer.trimToWidth(option.value(), valueWidth);
                ModernUi.drawGuiTextRightAligned(context, textRenderer, displayed, contentX + width - 10, y + 10, theme.muted);
            }
        }
    }

    private void drawThemePreview(DrawContext context, int y) {
        ModernThemePalette theme = ModernUi.theme();
        int width = contentWidth - (contentScroll.isScrollable() ? 8 : 0);
        ModernUi.card(context, contentX, y, width, PREVIEW_HEIGHT - 4, false);
        ModernUi.drawGuiText(context, textRenderer, "Live-Vorschau", contentX + 10, y + 9, theme.muted);
        context.fill(contentX + 10, y + 25, contentX + 52, y + 33, theme.primary);
        context.fill(contentX + 57, y + 25, contentX + 99, y + 33, theme.accent);
        ModernUi.drawTruncated(context, textRenderer, "Text bleibt kontrastreich", contentX + 108, y + 24, width - 118, theme.text);
        ModernUi.drawTruncated(context, textRenderer,
                "Übersicht Forderungen Schulden 12345 ÄÖÜ äöü ß", contentX + 10, y + 42, width - 20, theme.text);
    }

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        if (handleSidebarClick(click)) return true;
        if (contentScroll.mouseClicked(click.x(), click.y(), click.button())) return true;
        if (click.button() != 0 || !contentScroll.contains(click.x(), click.y())) return super.mouseClicked(click, doubled);
        int row = (int) ((click.y() - scrollY + contentScroll.offset()) / ROW_HEIGHT);
        if (row >= 0 && row < options().size()) activate(row);
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (contentScroll.contains(mouseX, mouseY)) {
            contentScroll.scroll(verticalAmount);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    private void activate(int row) {
        switch (category) {
            case DETECTION -> {
                boolean saved = switch (row) {
                    case 0 -> ClientConfigManager.setAutomaticPaylogDetection(!ClientConfigManager.isAutomaticPaylogDetection());
                    case 1 -> ClientConfigManager.setDetectPaylogsInOverlay(!ClientConfigManager.isDetectPaylogsInOverlay());
                    case 2 -> ClientConfigManager.setPaylogAutoLinkMode(nextPaylogAutoLinkMode(ClientConfigManager.getPaylogAutoLinkMode()));
                    case 3 -> ClientConfigManager.setCompleteDealOnPaylogOverpay(!ClientConfigManager.isCompleteDealOnPaylogOverpay());
                    case 4 -> ClientConfigManager.setNotifyWhenPaylogHasMatchingDeal(!ClientConfigManager.isNotifyWhenPaylogHasMatchingDeal());
                    case 5 -> ClientConfigManager.setNotifyWhenPaylogHasMultipleMatchingDeals(!ClientConfigManager.isNotifyWhenPaylogHasMultipleMatchingDeals());
                    case 6 -> ClientConfigManager.setNotifyWhenPaylogHasNoMatchingDeal(!ClientConfigManager.isNotifyWhenPaylogHasNoMatchingDeal());
                    default -> false;
                };
                toastSettingResult(saved, "Erkennung gespeichert.");
            }
            case GUI -> activateGuiOption(row);
            case PAYLOGS -> {
                if (row == 0) {
                    toastSettingResult(ClientConfigManager.setShowAnyPaylogFlyIns(!ClientConfigManager.isShowAnyPaylogFlyIns()),
                            "Paylog-Einstellung gespeichert.");
                } else if (row == 1) {
                    toastSettingResult(ClientConfigManager.setShowDealDetectionPaylogFlyIns(!ClientConfigManager.isShowDealDetectionPaylogFlyIns()),
                            "Paylog-Einstellung gespeichert.");
                }
            }
            case STATISTICS -> activateStatisticsOption(row);
            case STORAGE -> activateStorageOption(row);
        }
    }

    private void activateStorageOption(int row) {
        if (row >= 0 && row <= 5) {
            open(new ModernStorageSettingsScreen(manager, this));
            return;
        }
        if (row != 6 || storageActions.isRunning()) return;
        FileManager.StorageDiagnostics diagnostics = FileManager.storageDiagnostics();
        StorageConfig configuration = diagnostics.mode() == StorageConfig.Mode.AUTO
                ? StorageConfig.auto() : StorageConfig.custom(diagnostics.customPath());
        storageActions.start(RecoveryActionController.Action.RECHECK, () -> {
                    DatabaseManager.StorageChangeResult result = DatabaseManager.getInstance()
                            .applyStorageConfiguration(configuration);
                    storageActionMessage = result.message();
                    return result.success();
                },
                RecoveryActionExecutor.get(), runnable -> MinecraftClient.getInstance().execute(runnable),
                storageTechnicalFinalizer, result -> {
                    if (result.error() != null) CreditManagerClient.LOGGER.error("Storage recheck from settings failed", result.error());
                    if (result.success()) {
                        toastSuccess("Storage und Datenbank wurden erneut geprüft.");
                    } else {
                        String reason = result.error() instanceof RecoveryTechnicalFinalizer.TechnicalCompletionException
                                ? result.error().getMessage() : storageActionMessage;
                        if (reason.isBlank()) reason = DatabaseManager.getInstance().recoveryMessage();
                        if (reason.isBlank()) reason = FileManager.storageFailureReason();
                        toastError(reason.isBlank() ? "Storage-Prüfung ist weiterhin erforderlich." : reason);
                    }
                });
    }

    private void activateGuiOption(int row) {
        switch (row) {
            case 0 -> {
                GuiFontMode next = ClientConfigManager.getGuiFontMode() == GuiFontMode.MOD
                        ? GuiFontMode.MINECRAFT
                        : GuiFontMode.MOD;
                toastSettingResult(ClientConfigManager.setGuiFontMode(next), "Schriftart: " + guiFontModeLabel(next));
            }
            case 1 -> {
                ModernThemeMode current = ClientConfigManager.getModernThemeMode();
                ModernThemeMode next = current == ModernThemeMode.DARK ? ModernThemeMode.LIGHT
                        : current == ModernThemeMode.LIGHT ? ModernThemeMode.CUSTOM : ModernThemeMode.DARK;
                toastSettingResult(ClientConfigManager.setModernThemeMode(next), "Theme übernommen.");
            }
            case 2 -> open(new ModernColorPickerScreen(manager, this, false));
            case 3 -> open(new ModernColorPickerScreen(manager, this, true));
            case 4 -> {
                toastSettingResult(ClientConfigManager.setCustomTheme(0xFF1F7A3A, 0xFF7EE787, ModernThemeMode.CUSTOM),
                        "Farben zurückgesetzt.");
            }
            default -> { }
        }
    }

    private void activateStatisticsOption(int row) {
        if (row == 0) {
            int current = ClientConfigManager.getStatisticsDefaultPeriodDays();
            toastSettingResult(ClientConfigManager.setStatisticsDefaultPeriodDays(current == 7 ? 30 : current == 30 ? 90 : current == 90 ? 0 : 7),
                    "Zeitraum gespeichert.");
        } else if (row == 1) {
            open(new ModernStatisticsScreen(manager, this));
        }
    }

    @Override
    protected void clearTransientState() {
        storageActions.close();
        contentScroll.reset();
        super.clearTransientState();
    }

    private String guiFontModeLabel(GuiFontMode mode) {
        return mode == GuiFontMode.MINECRAFT ? "Eigene Minecraft-Schrift" : "Mod-Schriftart";
    }
    private PaylogAutoLinkMode nextPaylogAutoLinkMode(PaylogAutoLinkMode mode) {
        return switch (mode) {
            case OFF -> PaylogAutoLinkMode.EXACT_ONLY;
            case EXACT_ONLY -> PaylogAutoLinkMode.EXACT_OR_PARTIAL;
            case EXACT_OR_PARTIAL -> PaylogAutoLinkMode.EXACT_PARTIAL_OR_OVERPAY_CLOSE;
            case EXACT_PARTIAL_OR_OVERPAY_CLOSE -> PaylogAutoLinkMode.OFF;
        };
    }
    private String paylogAutoLinkModeLabel(PaylogAutoLinkMode mode) {
        return switch (mode) {
            case OFF -> "Aus";
            case EXACT_ONLY -> "Nur exakt";
            case EXACT_OR_PARTIAL -> "Exakt & Teilzahlung";
            case EXACT_PARTIAL_OR_OVERPAY_CLOSE -> "Überzahlung schließt Deal";
        };
    }
    private String themeModeLabel(ModernThemeMode mode) { return switch (mode) { case DARK -> "Dark"; case LIGHT -> "Light"; case CUSTOM -> "Custom"; }; }
    private String periodLabel(int days) { return days == 0 ? "Alle" : days + " Tage"; }
    private String path(java.nio.file.Path path) { return path == null ? "nicht verfügbar" : path.toString(); }
    private String value(Object value) { return value == null ? "nicht verfügbar" : value.toString(); }

    private void toastSettingResult(boolean saved, String success) {
        if (saved) toastSuccess(success); else toastError("Einstellung konnte nicht gespeichert werden.");
    }
}
