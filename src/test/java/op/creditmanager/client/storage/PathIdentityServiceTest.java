package op.creditmanager.client.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PathIdentityServiceTest {
    @TempDir Path temporary;
    private final PathIdentityService identities = new PathIdentityService();

    @Test
    void siblingRootsAreDistinctButParentAndChildOverlap() throws Exception {
        Path first = Files.createDirectory(temporary.resolve("first"));
        Path second = Files.createDirectory(temporary.resolve("second"));
        assertFalse(identities.same(first, second));
        assertFalse(identities.overlaps(first, second));
        assertTrue(identities.overlaps(first, first.resolve("data")));
    }

    @Test
    void symbolicDirectoryAliasCannotBypassOverlapCheck() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("real"));
        Path alias = temporary.resolve("alias");
        try {
            Files.createSymbolicLink(alias, root);
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic links are not available: " + exception.getMessage());
        }
        assertTrue(identities.same(root, alias));
        assertTrue(identities.overlaps(root.resolve("data"), alias));
        assertTrue(identities.overlaps(root, alias.resolve("backups")));
        assertFalse(identities.overlaps(root.resolve("data"), alias.resolve("backups")));
    }

    @Test
    void danglingSymlinkIsNotTreatedAsAnOrdinaryMissingPath() throws Exception {
        Path alias = temporary.resolve("dangling");
        try {
            Files.createSymbolicLink(alias, temporary.resolve("missing"));
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic links are not available: " + exception.getMessage());
        }
        assertThrows(java.io.IOException.class, () -> identities.physicalPath(alias.resolve("data")));
    }
}
