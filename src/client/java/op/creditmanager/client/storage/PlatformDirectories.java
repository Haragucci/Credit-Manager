package op.creditmanager.client.storage;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

public final class PlatformDirectories {
    public Path mirrorBase(String osName, Map<String, String> environment, String userHome) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        Map<String, String> values = environment == null ? Map.of() : environment;
        Path home = absolute(userHome);
        Path base;
        if (os.contains("win")) {
            base = absolute(values.get("APPDATA"));
            if (base == null) base = absolute(values.get("LOCALAPPDATA"));
            if (base == null && home != null) base = home.resolve("AppData").resolve("Roaming");
        } else if (os.contains("mac") || os.contains("darwin")) {
            base = home == null ? null : home.resolve("Library").resolve("Application Support");
        } else if (os.contains("linux")) {
            base = absolute(values.get("XDG_DATA_HOME"));
            if (base == null && home != null) base = home.resolve(".local").resolve("share");
        } else {
            base = home;
        }
        return base == null ? null : base.resolve("CreditManager").resolve("BackupMirror").normalize();
    }

    private Path absolute(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            Path path = Path.of(value);
            return path.isAbsolute() ? path.normalize() : null;
        } catch (RuntimeException exception) {
            return null;
        }
    }
}
