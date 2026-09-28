package op.creditmanager.client.storage;

import java.util.Objects;

public record StorageConfig(Mode mode, String customPath) {
    public StorageConfig {
        mode = Objects.requireNonNull(mode, "mode");
        customPath = customPath == null ? "" : customPath;
    }

    public static StorageConfig auto() {
        return new StorageConfig(Mode.AUTO, "");
    }

    public static StorageConfig custom(String customPath) {
        return new StorageConfig(Mode.CUSTOM, customPath);
    }

    public enum Mode {
        AUTO,
        CUSTOM
    }
}
