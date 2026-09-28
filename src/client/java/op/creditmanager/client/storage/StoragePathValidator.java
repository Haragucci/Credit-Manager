package op.creditmanager.client.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

public final class StoragePathValidator {
    public Validation validate(String rawPath) {
        Validation syntax = validateSyntax(rawPath);
        if (!syntax.success()) return syntax;
        Path normalized = syntax.path();
        try {
            if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isDirectory(normalized) && !Files.isSymbolicLink(normalized)) {
                return Validation.failed("Der gewählte Datenpfad existiert als Datei und kann nicht als Ordner verwendet werden.");
            }
            Files.createDirectories(normalized);
            if (!Files.isDirectory(normalized)) {
                return Validation.failed("Der gewählte Datenpfad ist kein verwendbarer Ordner.");
            }
            Path physical = normalized.toRealPath();
            if (!Files.isDirectory(physical)) {
                return Validation.failed("Der physische Datenpfad ist kein Ordner.");
            }
            StorageCapabilityProbe.Result capabilities = new StorageCapabilityProbe().probe(physical);
            if (!capabilities.success()) return Validation.failed(capabilities.message());
            Path confirmed = normalized.toRealPath();
            if (!physical.equals(confirmed)) {
                return Validation.failed("Der physische Datenpfad hat sich während der Prüfung geändert.");
            }
            return new Validation(true, confirmed, "Der Datenpfad ist gültig und beschreibbar.");
        } catch (IOException | SecurityException exception) {
            return Validation.failed("Der Datenpfad konnte nicht erstellt, aufgelöst oder beschrieben werden: " + safeMessage(exception));
        }
    }

    public Validation validateSyntax(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return Validation.failed("Bitte einen absoluten Datenpfad angeben.");
        }
        String value = rawPath.trim();
        if (value.indexOf(';') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            return Validation.failed("Der Datenpfad enthält Zeichen, die von der Datenbank nicht sicher unterstützt werden.");
        }

        Path requested;
        try {
            requested = Path.of(value);
        } catch (InvalidPathException exception) {
            return Validation.failed("Der angegebene Datenpfad ist syntaktisch ungültig.");
        }
        if (!requested.isAbsolute()) {
            return Validation.failed("Der Datenpfad muss absolut sein.");
        }
        for (Path component : requested) {
            if ("..".equals(component.toString())) {
                return Validation.failed("Der Datenpfad darf keine '..'-Segmente enthalten.");
            }
        }

        Path normalized = requested.toAbsolutePath().normalize();
        if (normalized.getParent() == null) {
            return Validation.failed("Das Dateisystem-Stammverzeichnis darf nicht direkt als Datenpfad verwendet werden.");
        }
        return new Validation(true, normalized, "Der Datenpfad ist syntaktisch gültig.");
    }

    private String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }

    public record Validation(boolean success, Path path, String message) {
        private static Validation failed(String message) {
            return new Validation(false, null, message);
        }
    }
}
