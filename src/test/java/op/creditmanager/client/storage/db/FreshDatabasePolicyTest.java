package op.creditmanager.client.storage.db;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FreshDatabasePolicyTest {
    @TempDir Path temporary;
    private final FreshDatabasePolicy policy = new FreshDatabasePolicy();

    @Test
    void emptyStorageWithOnlyStaleRegularLockCanBootstrap() throws Exception {
        Path root = temporary.resolve("empty");
        Files.createDirectories(root);
        Files.writeString(root.resolve(".creditmanager.lock"), "old metadata");

        FreshDatabasePolicy.Decision decision = policy.inspect(root, null, null, true);

        assertEquals(FreshDatabasePolicy.BootstrapMode.FRESH, decision.mode());
    }

    @Test
    void unrelatedLargeDirectoryBlocksFreshBootstrapWithoutTraversingIt() throws Exception {
        Path root = temporary.resolve("selected-user-folder");
        Path unrelated = root.resolve("photos");
        Files.createDirectories(unrelated);
        Files.writeString(unrelated.resolve("one-file"), "user data");

        FreshDatabasePolicy.Decision decision = policy.inspect(root, null, null, true);

        assertFalse(decision.allowsBootstrap());
        assertTrue(decision.evidence().contains("prior-data:photos"));
    }

    @Test
    void interruptedTemporaryFileIsPriorDataEvidence() throws Exception {
        Path root = temporary.resolve("interrupted");
        Files.createDirectories(root);
        Files.writeString(root.resolve("creditmanager.mv.db.tmp"), "possible database data");

        assertFalse(policy.inspect(root, null, null, true).allowsBootstrap());
    }

    @Test
    void symlinkLoopIsRejectedWithoutFollowingIt() throws Exception {
        Path root = temporary.resolve("symlink-loop");
        Files.createDirectories(root);
        try {
            Files.createSymbolicLink(root.resolve("loop"), root);
        } catch (IOException | UnsupportedOperationException | SecurityException exception) {
            Assumptions.assumeTrue(false, "Symbolic links are unavailable: " + exception);
        }

        FreshDatabasePolicy.Decision decision = policy.inspect(root, null, null, true);

        assertFalse(decision.allowsBootstrap());
        assertTrue(decision.evidence().contains("prior-data:loop"));
    }

    @Test
    void unreadableMirrorRootCannotBeInterpretedAsEmpty() throws Exception {
        Path root = temporary.resolve("empty-primary");
        Path mirror = temporary.resolve("mirror-is-a-file");
        Files.createDirectories(root);
        Files.writeString(mirror, "backup evidence");

        FreshDatabasePolicy.Decision decision = policy.inspect(root, null, mirror, true);

        assertFalse(decision.allowsBootstrap());
        assertTrue(decision.evidence().contains("mirror:unsafe-root"));
    }
}
