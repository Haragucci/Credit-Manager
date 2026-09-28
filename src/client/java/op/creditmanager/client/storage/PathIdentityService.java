package op.creditmanager.client.storage;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

public final class PathIdentityService {
    public Path physicalPath(Path path) throws IOException {
        if (path == null) throw new IOException("Path is missing");
        Path absolute = path.toAbsolutePath().normalize();
        Path existing = absolute;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        if (existing == null) throw new IOException("Path has no existing ancestor");
        Path real = existing.toRealPath();
        return real.resolve(existing.relativize(absolute)).normalize();
    }

    public Identity captureExisting(Path path) throws IOException {
        Path real = path.toRealPath();
        BasicFileAttributes attributes = Files.readAttributes(real, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory()) throw new IOException("Storage root is not a directory");
        return new Identity(real, attributes.fileKey(), Files.getFileStore(real));
    }

    public boolean same(Path left, Path right) throws IOException {
        Path physicalLeft = physicalPath(left);
        Path physicalRight = physicalPath(right);
        if (physicalLeft.equals(physicalRight)) return true;
        if (!Files.exists(physicalLeft, LinkOption.NOFOLLOW_LINKS)
                || !Files.exists(physicalRight, LinkOption.NOFOLLOW_LINKS)) return false;
        BasicFileAttributes leftAttributes = Files.readAttributes(physicalLeft, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        BasicFileAttributes rightAttributes = Files.readAttributes(physicalRight, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (leftAttributes.fileKey() == null || rightAttributes.fileKey() == null) return false;
        FileStore leftStore = Files.getFileStore(physicalLeft);
        FileStore rightStore = Files.getFileStore(physicalRight);
        return leftAttributes.fileKey().equals(rightAttributes.fileKey())
                && Objects.equals(leftStore.name(), rightStore.name())
                && Objects.equals(leftStore.type(), rightStore.type());
    }

    public boolean overlaps(Path left, Path right) throws IOException {
        Path physicalLeft = physicalPath(left);
        Path physicalRight = physicalPath(right);
        if (physicalLeft.startsWith(physicalRight) || physicalRight.startsWith(physicalLeft)) return true;
        for (Path ancestor = physicalLeft; ancestor != null; ancestor = ancestor.getParent()) {
            if (same(ancestor, physicalRight)) return true;
        }
        for (Path ancestor = physicalRight; ancestor != null; ancestor = ancestor.getParent()) {
            if (same(ancestor, physicalLeft)) return true;
        }
        return false;
    }

    public record Identity(Path realPath, Object fileKey, FileStore fileStore) {
        public boolean matches(Identity other) {
            return other != null && realPath.equals(other.realPath)
                    && Objects.equals(fileStore.name(), other.fileStore.name())
                    && Objects.equals(fileStore.type(), other.fileStore.type())
                    && (fileKey == null || other.fileKey == null || fileKey.equals(other.fileKey));
        }
    }
}
