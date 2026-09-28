package op.creditmanager.client.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public final class ProcessStorageLease implements AutoCloseable {
    private final Path lockFile;
    private final FileChannel channel;
    private final FileLock lock;
    private final Path storageRoot;
    private final PathIdentityService.Identity rootIdentity;
    private final Object lockFileKey;

    private ProcessStorageLease(Path lockFile, FileChannel channel, FileLock lock, Path storageRoot,
                                PathIdentityService.Identity rootIdentity, Object lockFileKey) {
        this.lockFile = lockFile;
        this.channel = channel;
        this.lock = lock;
        this.storageRoot = storageRoot;
        this.rootIdentity = rootIdentity;
        this.lockFileKey = lockFileKey;
    }

    public static Optional<ProcessStorageLease> tryAcquire(Path storageRoot) throws IOException {
        Path root = storageRoot.toAbsolutePath().normalize();
        Files.createDirectories(root);
        PathIdentityService identityService = new PathIdentityService();
        PathIdentityService.Identity before = identityService.captureExisting(root);
        Path file = root.resolve(".creditmanager.lock");
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)
                && (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("CreditManager storage lock path is not a regular file");
        }
        FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (OverlappingFileLockException exception) {
            channel.close();
            return Optional.empty();
        }
        if (lock == null) {
            channel.close();
            return Optional.empty();
        }
        try {
            PathIdentityService.Identity after = identityService.captureExisting(root);
            if (!before.matches(after)) throw new IOException("Storage root identity changed during lease acquisition");
            Object fileKey = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
            String host = System.getenv("COMPUTERNAME");
            if (host == null || host.isBlank()) host = System.getenv("HOSTNAME");
            if (host == null || host.isBlank()) host = "unknown";
            byte[] payload = ("pid=" + ProcessHandle.current().pid() + "\nhost=" + host
                    + "\njvmStart=" + ProcessHandle.current().info().startInstant().orElse(Instant.EPOCH)
                    + "\nleaseId=" + UUID.randomUUID() + "\nacquiredAt=" + Instant.now() + '\n')
                    .getBytes(StandardCharsets.UTF_8);
            channel.truncate(0L);
            channel.position(0L);
            ByteBuffer buffer = ByteBuffer.wrap(payload);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
            return Optional.of(new ProcessStorageLease(file, channel, lock, root, after, fileKey));
        } catch (IOException exception) {
            lock.release();
            channel.close();
            throw exception;
        }
    }

    public Path lockFile() {
        return lockFile;
    }

    public boolean isHeld() {
        if (!lock.isValid() || !channel.isOpen()) return false;
        try {
            PathIdentityService.Identity current = new PathIdentityService().captureExisting(storageRoot);
            if (!rootIdentity.matches(current) || !Files.isRegularFile(lockFile, LinkOption.NOFOLLOW_LINKS)) return false;
            Object currentKey = Files.readAttributes(lockFile, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS).fileKey();
            return lockFileKey == null || lockFileKey.equals(currentKey);
        } catch (IOException | SecurityException exception) {
            return false;
        }
    }

    @Override
    public void close() throws IOException {
        IOException failure = null;
        try {
            if (lock.isValid()) lock.release();
        } catch (IOException exception) {
            failure = exception;
        }
        try {
            channel.close();
        } catch (IOException exception) {
            if (failure == null) failure = exception;
            else failure.addSuppressed(exception);
        }
        if (failure != null) throw failure;
    }
}
