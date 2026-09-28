package op.creditmanager.client.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class StorageCapabilityProbeTest {
    @TempDir Path temporary;

    @Test
    void checksRealStorageOperationsWithoutChangingExistingData() throws Exception {
        Path existing = temporary.resolve("creditmanager.mv.db");
        byte[] bytes = "existing-data".getBytes(StandardCharsets.UTF_8);
        Files.write(existing, bytes);

        StorageCapabilityProbe.Result result = new StorageCapabilityProbe().probe(temporary);

        assertTrue(result.success(), result.message());
        assertArrayEquals(bytes, Files.readAllBytes(existing));
        assertNoScratchDirectory();
    }

    @Test
    void injectionAtEveryPhaseFailsClosedAndPreservesExistingData() throws Exception {
        Path existing = temporary.resolve("creditmanager.mv.db");
        byte[] bytes = "existing-data".getBytes(StandardCharsets.UTF_8);
        Files.write(existing, bytes);
        for (String phase : new String[]{"write", "atomic-move", "replace", "lock", "identity"}) {
            StorageCapabilityProbe.Result result = new StorageCapabilityProbe(step -> {
                if (step.equals(phase)) throw new IOException("injected " + phase);
            }).probe(temporary);
            assertFalse(result.success(), phase);
            assertArrayEquals(bytes, Files.readAllBytes(existing), phase);
            assertNoScratchDirectory();
        }
    }

    @Test
    void nonDirectoryRootIsRejectedWithoutTouchingIt() throws Exception {
        Path root = temporary.resolve("file");
        Files.writeString(root, "protected");
        assertFalse(new StorageCapabilityProbe().probe(root).success());
        assertEquals("protected", Files.readString(root));
    }

    private void assertNoScratchDirectory() throws IOException {
        try (var paths = Files.newDirectoryStream(temporary, ".creditmanager-capability-*")) {
            assertFalse(paths.iterator().hasNext());
        }
    }
}
