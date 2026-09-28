package op.creditmanager.client.storage.db;

import org.junit.jupiter.api.Test;

import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StorageFailureClassifierTest {
    private final StorageFailureClassifier classifier = new StorageFailureClassifier();

    @Test
    void documentedH2ErrorCodesAreSeparatedFromCorruption() {
        assertEquals(StorageFailureClassifier.Kind.DATABASE_LOCKED,
                classifier.classify(new SQLException("in use", "90020", 90020)).kind());
        assertEquals(StorageFailureClassifier.Kind.LOCKING_UNSUPPORTED,
                classifier.classify(new SQLException("locking", "90060", 90060)).kind());
    }

    @Test
    void filesystemFailuresRemainActionable() {
        assertEquals(StorageFailureClassifier.Kind.PERMISSION_DENIED,
                classifier.classify(new AccessDeniedException("database")).kind());
        assertEquals(StorageFailureClassifier.Kind.DISCONNECTED,
                classifier.classify(new NoSuchFileException("database")).kind());
        assertEquals(StorageFailureClassifier.Kind.LOW_SPACE,
                classifier.classify(new FileSystemException("database", null, "No space left on device")).kind());
        assertEquals(StorageFailureClassifier.Kind.READ_ONLY,
                classifier.classify(new FileSystemException("database", null, "Read-only file system")).kind());
        assertEquals(StorageFailureClassifier.Kind.RESOURCE_BUSY,
                classifier.classify(new FileSystemException("database", null, "resource busy")).kind());
    }

    @Test
    void unrecognizedFailureIsNotMistakenForKnownCorruption() {
        assertEquals(StorageFailureClassifier.Kind.UNKNOWN,
                classifier.classify(new IllegalStateException("unexpected")).kind());
    }
}
