package op.creditmanager.client.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.UUID;

public final class DurableFileOps {
    private final StepObserver observer;

    public DurableFileOps() {
        this(step -> { });
    }

    DurableFileOps(StepObserver observer) {
        this.observer = observer;
    }

    public void publish(Path target, byte[] content) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent == null) throw new IOException("Publish target has no parent");
        Files.createDirectories(parent);
        requireRegularOrMissing(target);
        Path temporary = parent.resolve("." + target.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            observer.before("write");
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer data = ByteBuffer.wrap(content);
                while (data.hasRemaining()) channel.write(data);
                observer.before("force");
                channel.force(true);
            }
            observer.before("verify");
            if (!Arrays.equals(content, Files.readAllBytes(temporary))) throw new IOException("Published bytes failed readback");
            requireRegularOrMissing(target);
            observer.before("publish");
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            forceDirectoryIfAvailable(parent);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public void copyNewVerified(Path source, Path target) throws IOException {
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Copy source is not a regular file");
        Path parent = target.toAbsolutePath().getParent();
        if (parent == null) throw new IOException("Copy target has no parent");
        Files.createDirectories(parent);
        byte[] before = digest(source);
        long size = Files.size(source);
        observer.before("copy");
        Files.copy(source, target);
        try {
            observer.before("verify-copy");
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) || Files.size(target) != size
                    || !Arrays.equals(before, digest(target)) || !Arrays.equals(before, digest(source))) {
                throw new IOException("Copied data did not match the source");
            }
            try (FileChannel channel = FileChannel.open(target, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                observer.before("force-copy");
                channel.force(true);
            }
            forceDirectoryIfAvailable(parent);
        } catch (IOException exception) {
            try {
                Files.deleteIfExists(target);
            } catch (IOException cleanup) {
                exception.addSuppressed(cleanup);
            }
            throw exception;
        }
    }

    private void requireRegularOrMissing(Path path) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Publish target is not a regular file");
        }
    }

    private byte[] digest(Path path) throws IOException {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) hash.update(buffer, 0, count);
            }
            return hash.digest();
        } catch (NoSuchAlgorithmException exception) {
            throw new IOException("SHA-256 is unavailable", exception);
        }
    }

    public static void forceDirectoryIfAvailable(Path directory) throws IOException {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (java.nio.file.AccessDeniedException | UnsupportedOperationException exception) {
            if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("windows")) {
                throw new IOException("Directory sync failed", exception);
            }
        }
    }

    interface StepObserver {
        void before(String step) throws IOException;
    }
}
