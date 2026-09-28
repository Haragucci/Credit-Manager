package op.creditmanager.client.storage.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecoveryFileOpsTest {
    @TempDir Path temporary;

    @Test
    void moveWithoutReplacingNeverOverwritesExistingTarget() throws Exception {
        Path source = temporary.resolve("source.bin");
        Path target = temporary.resolve("target.bin");
        byte[] sourceBytes = "source".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] targetBytes = "target-must-stay".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(source, sourceBytes);
        Files.write(target, targetBytes);

        assertThrows(IOException.class, () -> new RecoveryFileOps().moveWithoutReplacing(source, target));

        assertTrue(Files.isRegularFile(source));
        assertArrayEquals(sourceBytes, Files.readAllBytes(source));
        assertArrayEquals(targetBytes, Files.readAllBytes(target));
    }

    @Test
    void successfulFileMovePublishesVerifiedCopyBeforeRemovingSource() throws Exception {
        Path source = temporary.resolve("source.bin");
        Path target = temporary.resolve("target.bin");
        byte[] bytes = "validated-source".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(source, bytes);

        new RecoveryFileOps().moveWithoutReplacing(source, target);

        assertTrue(Files.isRegularFile(target));
        assertArrayEquals(bytes, Files.readAllBytes(target));
        assertTrue(Files.notExists(source));
    }
}
