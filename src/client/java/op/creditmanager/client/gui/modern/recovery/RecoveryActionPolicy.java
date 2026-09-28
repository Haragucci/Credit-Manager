package op.creditmanager.client.gui.modern.recovery;

import op.creditmanager.client.storage.db.DatabaseManager;

import java.util.List;
import java.util.Objects;

public final class RecoveryActionPolicy {
    public Decision evaluate(DatabaseManager.DatabaseAvailability availability, boolean actionRunning) {
        Objects.requireNonNull(availability, "availability");
        List<Action> visible = switch (availability) {
            case STORAGE_CONFIGURATION_INVALID ->
                    List.of(Action.REPAIR_STORAGE_CONFIG, Action.RECHECK, Action.COPY_DIAGNOSTICS);
            case STORAGE_LOCATION_UNRESOLVED ->
                    List.of(Action.CHANGE_PATH, Action.AUTO_DETECT, Action.RECHECK, Action.COPY_DIAGNOSTICS);
            case SECONDARY_INSTANCE -> List.of(Action.RETRY_PRIMARY, Action.CHANGE_PATH, Action.COPY_DIAGNOSTICS);
            case STORAGE_IO_FAILED -> List.of(Action.CHANGE_PATH, Action.RECHECK, Action.COPY_DIAGNOSTICS);
            case SCHEMA_REPAIRABLE -> List.of(Action.CHANGE_PATH, Action.REPAIR, Action.RECHECK, Action.SNAPSHOT, Action.RESTORE, Action.COPY_DIAGNOSTICS);
            case MISSING_DATABASE, EMPTY_BUT_BACKUP_EXISTS, PHYSICALLY_CORRUPT ->
                    List.of(Action.CHANGE_PATH, Action.RECHECK, Action.RESTORE, Action.COPY_DIAGNOSTICS);
            case STORAGE_IDENTITY_MISMATCH, WRITE_LOCKED ->
                    List.of(Action.CHANGE_PATH, Action.RECHECK, Action.SNAPSHOT, Action.RESTORE, Action.COPY_DIAGNOSTICS);
            case STORAGE_CONFLICT -> List.of(Action.CHANGE_PATH, Action.RECHECK, Action.SNAPSHOT, Action.COPY_DIAGNOSTICS);
            case NEEDS_USER_RECOVERY -> List.of(Action.CHANGE_PATH, Action.RECHECK, Action.RESTORE, Action.CREATE_EMPTY, Action.COPY_DIAGNOSTICS);
            case BACKUP_PROTECTION_DEGRADED, BACKUP_PROTECTION_CRITICAL ->
                    List.of(Action.RECHECK, Action.HEALTHY_BACKUP, Action.SNAPSHOT, Action.COPY_DIAGNOSTICS);
            case UNKNOWN -> List.of(Action.RECHECK, Action.COPY_DIAGNOSTICS);
            case HEALTHY, RESTORED_FROM_BACKUP -> List.of();
        };
        return new Decision(visible, actionRunning ? List.of() : visible);
    }

    public String title(DatabaseManager.DatabaseAvailability availability) {
        Objects.requireNonNull(availability, "availability");
        return switch (availability) {
            case SECONDARY_INSTANCE -> "Andere Minecraft-Instanz ist Primärinstanz";
            case STORAGE_CONFIGURATION_INVALID -> "Storage-Konfiguration ist ungültig";
            case STORAGE_LOCATION_UNRESOLVED -> "Persistenter Datenpfad nicht sicher bestimmbar";
            case STORAGE_IO_FAILED -> "Persistenter Datenpfad ist nicht verwendbar";
            case MISSING_DATABASE -> "Aktive Datenbank fehlt";
            case STORAGE_IDENTITY_MISMATCH -> "Storage-Identität stimmt nicht überein";
            case STORAGE_CONFLICT -> "Mehrere unterschiedliche Datenstände gefunden";
            case BACKUP_PROTECTION_DEGRADED -> "Backup-Schutz ist degradiert";
            case BACKUP_PROTECTION_CRITICAL -> "Backup-Schutz ist kritisch";
            default -> "Datenprüfung erforderlich";
        };
    }

    public String description(DatabaseManager.DatabaseAvailability availability) {
        Objects.requireNonNull(availability, "availability");
        return switch (availability) {
            case SECONDARY_INSTANCE -> "Ein anderer Prozess verwendet denselben Datenordner. Schließe die andere Instanz oder wähle einen vorhandenen Datenpfad.";
            case STORAGE_CONFIGURATION_INVALID -> "Der problematische Config-Eintrag kann ohne Überschreiben in Quarantäne verschoben und durch eine sichere AUTO-Konfiguration ersetzt werden.";
            case STORAGE_LOCATION_UNRESOLVED -> "CreditManager konnte die Instanzsignale nicht eindeutig zusammenführen. Deine Daten wurden nicht verändert.";
            case STORAGE_IO_FAILED -> "Der gewählte Ordner konnte nicht sicher erstellt, aufgelöst, beschrieben oder gesperrt werden.";
            case MISSING_DATABASE -> "Es wurde keine neue leere Datenbank erzeugt. Prüfe die vorhandenen Backups und Recovery-Artefakte.";
            case STORAGE_IDENTITY_MISMATCH -> "Eine andere Datenbasis wurde erkannt und deshalb nicht akzeptiert oder überschrieben.";
            case STORAGE_CONFLICT -> "Legacy- und Canonical-Storage bleiben unverändert, bis der Konflikt eindeutig geklärt ist.";
            case BACKUP_PROTECTION_DEGRADED -> "DB-Commits bleiben gültig, aber automatische Checkpoints sind wiederholt fehlgeschlagen.";
            case BACKUP_PROTECTION_CRITICAL -> "Letzte Commits sind gespeichert; neue Änderungen bleiben bis zu einem aktuellen validierten Backup gesperrt.";
            default -> "Keine Daten wurden gelöscht. Änderungen bleiben gesperrt, bis die Prüfung abgeschlossen ist.";
        };
    }

    public enum Action {
        REPAIR_STORAGE_CONFIG,
        CHANGE_PATH,
        AUTO_DETECT,
        RECHECK,
        RETRY_PRIMARY,
        REPAIR,
        HEALTHY_BACKUP,
        SNAPSHOT,
        RESTORE,
        CREATE_EMPTY,
        COPY_DIAGNOSTICS
    }

    public record Decision(List<Action> visibleActions, List<Action> enabledActions) {
        public Decision {
            visibleActions = List.copyOf(visibleActions);
            enabledActions = List.copyOf(enabledActions);
            if (!visibleActions.containsAll(enabledActions)) throw new IllegalArgumentException("enabledActions");
        }

        public boolean isVisible(Action action) {
            return visibleActions.contains(action);
        }

        public boolean isEnabled(Action action) {
            return enabledActions.contains(action);
        }
    }
}
