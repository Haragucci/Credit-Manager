package op.creditmanager.client.storage.db;

import op.creditmanager.client.storage.DurableFileOps;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

class RecoveryFileOps {
    void createDirectories(Path directory) throws IOException {
        Files.createDirectories(directory);
    }

    void copy(Path source, Path target, CopyOption... options) throws IOException {
        new DurableFileOps().copyNewVerified(source, target);
    }

    void moveWithoutReplacing(Path source, Path target) throws IOException {
        createDirectories(target.getParent());
        if (Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            new DurableFileOps().copyNewVerified(source, target);
            Files.delete(source);
            return;
        }
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Recovery move source is not a regular file or directory");
        }
        var sourceStore = Files.getFileStore(source);
        var targetStore = Files.getFileStore(target.getParent());
        if (!sourceStore.name().equals(targetStore.name()) || !sourceStore.type().equals(targetStore.type())) {
            throw new IOException("Cross-volume directory move requires explicit staged recovery");
        }
        Files.move(source, target);
    }

    void moveReplacing(Path source, Path target) throws IOException {
        createDirectories(target.getParent());
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Recovery publish source is not regular");
        new DurableFileOps().publish(target, Files.readAllBytes(source));
        Files.delete(source);
    }

    void writeString(Path target, String value, Charset charset) throws IOException {
        byte[] bytes = value.getBytes(charset);
        try (FileChannel channel = FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        if (!Arrays.equals(bytes, Files.readAllBytes(target))) throw new IOException("Recovery staging write failed verification");
    }

    void deleteIfExists(Path target) throws IOException {
        Files.deleteIfExists(target);
    }
}
