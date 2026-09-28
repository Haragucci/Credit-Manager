package op.creditmanager.client.storage.db;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

final class StorageMigrationSpaceCheck {
    private static final long RESERVE_BYTES = 64L * 1024 * 1024;
    private final SpaceProvider provider;

    StorageMigrationSpaceCheck() {
        this(path -> {
            FileStore store = Files.getFileStore(path);
            return new Space(store.name(), store.type(), store.getUsableSpace());
        });
    }

    StorageMigrationSpaceCheck(SpaceProvider provider) {
        this.provider = provider;
    }

    void requireCapacity(Path source, Path target, long sourceBytes, long databaseBytes) throws IOException {
        if (sourceBytes < databaseBytes || databaseBytes <= 0L) {
            throw new IOException("Storage migration source size is inconsistent");
        }
        Space sourceSpace = provider.inspect(source);
        Space targetSpace = provider.inspect(target);
        boolean sameOrUnknownVolume = Objects.equals(sourceSpace.name(), targetSpace.name())
                && Objects.equals(sourceSpace.type(), targetSpace.type());
        long sourceRequired;
        long targetRequired;
        try {
            sourceRequired = Math.addExact(databaseBytes, RESERVE_BYTES);
            targetRequired = Math.addExact(Math.addExact(sourceBytes, sourceBytes), RESERVE_BYTES);
            if (sameOrUnknownVolume) {
                targetRequired = Math.addExact(targetRequired, sourceRequired);
            }
        } catch (ArithmeticException exception) {
            throw new IOException("Storage migration capacity calculation overflowed", exception);
        }
        if (sourceSpace.usableBytes() < sourceRequired || targetSpace.usableBytes() < targetRequired) {
            throw new IOException("Für Backup und validierte Storage-Migration ist nicht ausreichend freier Speicherplatz verfügbar.");
        }
    }

    interface SpaceProvider {
        Space inspect(Path path) throws IOException;
    }

    record Space(String name, String type, long usableBytes) { }
}
