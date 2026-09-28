package op.creditmanager.client.storage.db;

import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.sql.SQLException;
import java.util.Locale;

final class StorageFailureClassifier {
    Failure classify(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql) {
                if (sql.getErrorCode() == 90020) return new Failure(Kind.DATABASE_LOCKED,
                        "Die H2-Datenbank ist bereits durch einen anderen Prozess gesperrt. Es wurde keine neue Datenbank erstellt.");
                if (sql.getErrorCode() == 90060) return new Failure(Kind.LOCKING_UNSUPPORTED,
                        "Das Dateisystem unterstützt die benötigte H2-Sperre nicht sicher.");
            }
            if (current instanceof AccessDeniedException) return new Failure(Kind.PERMISSION_DENIED,
                    "Der Datenbankpfad ist nicht zugänglich. Berechtigungen oder eine temporäre Dateisperre prüfen.");
            if (current instanceof NoSuchFileException) return new Failure(Kind.DISCONNECTED,
                    "Eine benötigte Storage-Datei oder ein Laufwerk ist während des Zugriffs verschwunden.");
            if (current instanceof FileSystemException filesystem) {
                String detail = lower(filesystem.getReason()) + ' ' + lower(filesystem.getMessage());
                if (detail.contains("read-only") || detail.contains("schreibgeschützt")) {
                    return new Failure(Kind.READ_ONLY, "Das Storage-Dateisystem ist nur lesbar geworden.");
                }
                if (detail.contains("no space") || detail.contains("disk full") || detail.contains("speicherplatz")
                        || detail.contains("quota")) {
                    return new Failure(Kind.LOW_SPACE, "Für die Datenbankoperation ist nicht ausreichend Speicherplatz verfügbar.");
                }
                if (detail.contains("resource busy") || detail.contains("being used") || detail.contains("verwendet")) {
                    return new Failure(Kind.RESOURCE_BUSY, "Eine Storage-Datei wird vorübergehend durch einen anderen Prozess blockiert.");
                }
            }
        }
        return new Failure(Kind.UNKNOWN, "Lokale Datenbank konnte nicht gelesen werden. Keine Daten wurden gelöscht.");
    }

    private String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    enum Kind { DATABASE_LOCKED, LOCKING_UNSUPPORTED, PERMISSION_DENIED, READ_ONLY, LOW_SPACE, DISCONNECTED,
        RESOURCE_BUSY, UNKNOWN }
    record Failure(Kind kind, String message) { }
}
