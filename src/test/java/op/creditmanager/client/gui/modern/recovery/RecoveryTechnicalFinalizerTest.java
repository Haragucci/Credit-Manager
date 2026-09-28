package op.creditmanager.client.gui.modern.recovery;

import op.creditmanager.client.storage.DataHealth;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecoveryTechnicalFinalizerTest {
    @AfterEach
    void clearHealthState() {
        DataHealth.clearReasons();
    }

    @Test
    void successfulStorageActionRebindsRuntimeOnce() {
        AtomicInteger rebinds = new AtomicInteger();
        RecoveryTechnicalFinalizer finalizer = new RecoveryTechnicalFinalizer(() -> {
            rebinds.incrementAndGet();
            return true;
        });
        RecoveryActionController.Result input = new RecoveryActionController.Result(
                RecoveryActionController.Action.APPLY_STORAGE, true, null);

        RecoveryActionController.Result result = finalizer.complete(input);

        assertSame(input, result);
        assertEquals(1, rebinds.get());
    }

    @Test
    void failedOperationAndNonRebindingActionDoNotTouchRuntime() {
        AtomicInteger rebinds = new AtomicInteger();
        RecoveryTechnicalFinalizer finalizer = new RecoveryTechnicalFinalizer(() -> {
            rebinds.incrementAndGet();
            return true;
        });

        RecoveryActionController.Result failed = finalizer.complete(new RecoveryActionController.Result(
                RecoveryActionController.Action.RECHECK, false, new IllegalStateException("failed")));
        RecoveryActionController.Result snapshot = finalizer.complete(new RecoveryActionController.Result(
                RecoveryActionController.Action.SNAPSHOT, true, null));

        assertFalse(failed.success());
        assertTrue(snapshot.success());
        assertEquals(0, rebinds.get());
    }

    @Test
    void failedRuntimeRebindTurnsTechnicalCompletionIntoFailure() {
        RecoveryTechnicalFinalizer finalizer = new RecoveryTechnicalFinalizer(() -> false);

        RecoveryActionController.Result result = finalizer.complete(new RecoveryActionController.Result(
                RecoveryActionController.Action.REPAIR_STORAGE_CONFIG, true, null));

        assertFalse(result.success());
        assertTrue(result.error() instanceof RecoveryTechnicalFinalizer.TechnicalCompletionException);
        assertFalse(DataHealth.reasons().isEmpty());
    }
}
