package op.creditmanager.client.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DurableFileOpsTest {
    @TempDir Path temporary;

    @Test
    void publishFailuresBeforeCommitPreserveTheEarlierValidFile() throws Exception {
        Path target = temporary.resolve("state.json");
        Files.writeString(target, "previous");
        for (String phase : new String[]{"write", "force", "verify", "publish"}) {
            DurableFileOps operations = new DurableFileOps(step -> {
                if (step.equals(phase)) throw new IOException("injected " + phase);
            });
            assertThrows(IOException.class, () -> operations.publish(target, "replacement".getBytes(StandardCharsets.UTF_8)));
            assertEquals("previous", Files.readString(target), phase);
            try (var files = Files.list(temporary)) {
                assertEquals(1, files.count(), phase);
            }
        }
    }

    @Test
    void verifiedCopyNeverOverwritesAnExistingArtifact() throws Exception {
        Path source = temporary.resolve("source");
        Path target = temporary.resolve("target");
        Files.writeString(source, "new");
        Files.writeString(target, "old");
        assertThrows(java.nio.file.FileAlreadyExistsException.class,
                () -> new DurableFileOps().copyNewVerified(source, target));
        assertEquals("old", Files.readString(target));
        assertEquals("new", Files.readString(source));
    }

    @Test
    void failedCopyVerificationRemovesOnlyTheNewTarget() throws Exception {
        Path source = temporary.resolve("source");
        Path target = temporary.resolve("target");
        Files.writeString(source, "protected-source");
        for (String phase : new String[]{"verify-copy", "force-copy"}) {
            DurableFileOps operations = new DurableFileOps(step -> {
                if (step.equals(phase)) throw new IOException("injected " + phase);
            });
            assertThrows(IOException.class, () -> operations.copyNewVerified(source, target));
            assertFalse(Files.exists(target));
            assertEquals("protected-source", Files.readString(source));
        }
    }

    @Test
    void unsafePublishTargetIsNotFollowed() throws Exception {
        Path outside = temporary.resolve("outside");
        Files.writeString(outside, "protected");
        Path target = temporary.resolve("state.json");
        try {
            Files.createSymbolicLink(target, outside);
        } catch (UnsupportedOperationException | IOException | SecurityException exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic links are not available: " + exception.getMessage());
        }
        assertThrows(IOException.class, () -> new DurableFileOps().publish(target, "new".getBytes(StandardCharsets.UTF_8)));
        assertEquals("protected", Files.readString(outside));
    }
}
