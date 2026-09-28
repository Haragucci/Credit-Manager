package op.creditmanager.client.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.UUID;

public final class StorageCapabilityProbe {
    private final PathIdentityService identities = new PathIdentityService();
    private final StepObserver observer;

    public StorageCapabilityProbe() {
        this(step -> { });
    }

    StorageCapabilityProbe(StepObserver observer) {
        this.observer = observer;
    }

    public Result probe(Path root) {
        Path scratch = null;
        PathIdentityService.Identity initial;
        Result result;
        try {
            initial = identities.captureExisting(root);
            scratch = Files.createDirectory(initial.realPath().resolve(".creditmanager-capability-" + UUID.randomUUID()));
            byte[] payload = UUID.randomUUID().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            Path source = scratch.resolve("source");
            Path destination = scratch.resolve("destination");
            Path lockPath = scratch.resolve("lock");
            step("write");
            writeAndForce(source, payload);
            if (!Arrays.equals(payload, Files.readAllBytes(source))) throw new IOException("Storage readback differs from written data");
            step("atomic-move");
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
            if (!Arrays.equals(payload, Files.readAllBytes(destination))) throw new IOException("Storage rename changed data");
            step("replace");
            writeAndForce(source, payload);
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (!Arrays.equals(payload, Files.readAllBytes(destination))) throw new IOException("Storage replacement changed data");
            step("lock");
            try (FileChannel first = FileChannel.open(lockPath, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                 FileChannel second = FileChannel.open(lockPath, StandardOpenOption.WRITE);
                 FileLock held = first.tryLock()) {
                if (held == null) throw new IOException("Exclusive file lock is unavailable");
                try (FileLock unexpected = second.tryLock()) {
                    if (unexpected != null) throw new IOException("Exclusive file lock was not enforced");
                } catch (OverlappingFileLockException expected) {
                }
            }
            step("identity");
            if (!initial.matches(identities.captureExisting(root))) throw new IOException("Storage root identity changed during capability check");
            result = new Result(true, initial.realPath(), "Storage-Funktionen verifiziert.");
        } catch (IOException | RuntimeException exception) {
            result = new Result(false, null, "Storage-Funktion nicht sicher verfügbar: " + message(exception));
        }
        if (scratch != null) {
            try (var paths = Files.newDirectoryStream(scratch)) {
                for (Path child : paths) Files.deleteIfExists(child);
                Files.delete(scratch);
            } catch (IOException exception) {
                return new Result(false, null, "Storage-Testdateien konnten nicht sicher entfernt werden: " + message(exception));
            }
        }
        return result;
    }

    private void step(String name) throws IOException {
        observer.before(name);
    }

    private void writeAndForce(Path path, byte[] payload) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer bytes = ByteBuffer.wrap(payload);
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(true);
        }
    }

    private String message(Exception exception) {
        String value = exception.getMessage();
        return value == null || value.isBlank() ? exception.getClass().getSimpleName() : value;
    }

    interface StepObserver {
        void before(String step) throws IOException;
    }

    public record Result(boolean success, Path path, String message) {
    }
}
