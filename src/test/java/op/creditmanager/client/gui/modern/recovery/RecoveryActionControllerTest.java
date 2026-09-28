package op.creditmanager.client.gui.modern.recovery;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecoveryActionControllerTest {
    @Test
    void doubleSubmissionAndConcurrentActionAreRejected() {
        RecoveryActionController controller = new RecoveryActionController();
        controller.reopen();
        List<Runnable> work = new ArrayList<>();
        AtomicInteger operations = new AtomicInteger();

        assertTrue(controller.start(RecoveryActionController.Action.RESTORE, () -> {
            operations.incrementAndGet();
            return true;
        }, work::add, Runnable::run, result -> result, result -> { }));
        assertFalse(controller.start(RecoveryActionController.Action.REPAIR, () -> true,
                work::add, Runnable::run, result -> result, result -> { }));

        work.getFirst().run();
        assertEquals(1, operations.get());
        assertEquals(RecoveryActionController.Status.SUCCESS, controller.state().status());
    }

    @Test
    void closingSuppressesPublicationWithoutCancellingCriticalOperation() {
        RecoveryActionController controller = new RecoveryActionController();
        controller.reopen();
        List<Runnable> work = new ArrayList<>();
        List<Runnable> publications = new ArrayList<>();
        AtomicInteger operations = new AtomicInteger();
        AtomicInteger technicalCompletions = new AtomicInteger();
        AtomicInteger completions = new AtomicInteger();

        controller.start(RecoveryActionController.Action.SNAPSHOT, () -> {
            operations.incrementAndGet();
            return true;
        }, work::add, publications::add, result -> {
            technicalCompletions.incrementAndGet();
            return result;
        }, result -> completions.incrementAndGet());
        controller.close();
        controller.reopen();
        assertFalse(controller.start(RecoveryActionController.Action.REPAIR, () -> true,
                work::add, publications::add, result -> result, result -> completions.incrementAndGet()));
        work.getFirst().run();
        publications.forEach(Runnable::run);

        assertEquals(1, operations.get());
        assertEquals(1, technicalCompletions.get());
        assertEquals(0, completions.get());
        assertFalse(controller.isRunning());
    }

    @Test
    void closingAfterWorkerCompletionStillRunsTechnicalCompletionExactlyOnce() {
        RecoveryActionController controller = new RecoveryActionController();
        controller.reopen();
        List<Runnable> work = new ArrayList<>();
        List<Runnable> publications = new ArrayList<>();
        AtomicInteger technicalCompletions = new AtomicInteger();
        AtomicInteger uiCompletions = new AtomicInteger();

        assertTrue(controller.start(RecoveryActionController.Action.APPLY_STORAGE, () -> true,
                work::add, publications::add, result -> {
                    technicalCompletions.incrementAndGet();
                    return result;
                }, result -> uiCompletions.incrementAndGet()));
        work.getFirst().run();
        assertEquals(1, publications.size());
        controller.close();
        publications.getFirst().run();
        publications.getFirst().run();

        assertEquals(1, technicalCompletions.get());
        assertEquals(0, uiCompletions.get());
        assertFalse(controller.isRunning());
        assertEquals(RecoveryActionController.Status.IDLE, controller.state().status());
    }

    @Test
    void duplicatedPublicationCannotFinalizeOrPublishTwice() {
        RecoveryActionController controller = new RecoveryActionController();
        controller.reopen();
        List<Runnable> publications = new ArrayList<>();
        AtomicInteger technicalCompletions = new AtomicInteger();
        AtomicInteger uiCompletions = new AtomicInteger();

        assertTrue(controller.start(RecoveryActionController.Action.RECHECK, () -> true,
                Runnable::run, runnable -> {
                    publications.add(runnable);
                    publications.add(runnable);
                }, result -> {
                    technicalCompletions.incrementAndGet();
                    return result;
                }, result -> uiCompletions.incrementAndGet()));
        publications.forEach(Runnable::run);

        assertEquals(1, technicalCompletions.get());
        assertEquals(1, uiCompletions.get());
        assertEquals(RecoveryActionController.Status.SUCCESS, controller.state().status());
    }

    @Test
    void acceptedButDroppedUiPublicationCannotSkipTechnicalCompletion() {
        RecoveryActionController controller = new RecoveryActionController();
        controller.reopen();
        AtomicInteger acceptedPublications = new AtomicInteger();
        AtomicInteger technicalCompletions = new AtomicInteger();
        AtomicInteger uiCompletions = new AtomicInteger();

        assertTrue(controller.start(RecoveryActionController.Action.APPLY_STORAGE, () -> true,
                Runnable::run, runnable -> acceptedPublications.incrementAndGet(), result -> {
                    technicalCompletions.incrementAndGet();
                    return result;
                }, result -> uiCompletions.incrementAndGet()));

        assertEquals(1, acceptedPublications.get());
        assertEquals(1, technicalCompletions.get());
        assertEquals(0, uiCompletions.get());
        assertFalse(controller.isRunning());
        assertEquals(RecoveryActionController.Status.SUCCESS, controller.state().status());
    }

    @Test
    void failedOperationPublishesDeterministicErrorState() {
        RecoveryActionController controller = new RecoveryActionController();
        controller.reopen();
        List<RecoveryActionController.Result> results = new ArrayList<>();

        controller.start(RecoveryActionController.Action.REPAIR, () -> {
            throw new IllegalStateException("injected");
        }, Runnable::run, Runnable::run, result -> result, results::add);

        assertEquals(RecoveryActionController.Status.ERROR, controller.state().status());
        assertEquals(1, results.size());
        assertFalse(results.getFirst().success());
    }

    @Test
    void rejectedPublicationReleasesRunningAndAllowsNextAction() {
        RecoveryActionController controller = new RecoveryActionController();
        controller.reopen();
        AtomicInteger operations = new AtomicInteger();
        AtomicInteger technicalCompletions = new AtomicInteger();
        AtomicInteger uiCompletions = new AtomicInteger();

        assertTrue(controller.start(RecoveryActionController.Action.SNAPSHOT, () -> {
            operations.incrementAndGet();
            return true;
        }, Runnable::run, runnable -> { throw new IllegalStateException("injected"); }, result -> {
            technicalCompletions.incrementAndGet();
            return result;
        }, result -> uiCompletions.incrementAndGet()));

        assertFalse(controller.isRunning());
        assertEquals(RecoveryActionController.Status.ERROR, controller.state().status());
        assertEquals(1, technicalCompletions.get());
        assertEquals(0, uiCompletions.get());
        assertTrue(controller.start(RecoveryActionController.Action.RECHECK, () -> {
            operations.incrementAndGet();
            return true;
        }, Runnable::run, Runnable::run, result -> result, result -> { }));
        assertEquals(2, operations.get());
        assertFalse(controller.isRunning());
        assertEquals(RecoveryActionController.Status.SUCCESS, controller.state().status());
    }

    @Test
    void saturatedExecutorReportsFailureAndFinalizesExactlyOnce() {
        RecoveryActionController controller = new RecoveryActionController();
        controller.reopen();
        AtomicInteger operations = new AtomicInteger();
        AtomicInteger technicalCompletions = new AtomicInteger();
        List<RecoveryActionController.Result> results = new ArrayList<>();

        assertTrue(controller.start(RecoveryActionController.Action.APPLY_STORAGE,
                () -> { operations.incrementAndGet(); return true; },
                runnable -> { throw new RejectedExecutionException("queue full"); },
                Runnable::run,
                result -> { technicalCompletions.incrementAndGet(); return result; }, results::add));

        assertEquals(0, operations.get());
        assertEquals(1, technicalCompletions.get());
        assertEquals(1, results.size());
        assertFalse(results.getFirst().success());
        assertTrue(results.getFirst().error() instanceof RejectedExecutionException);
        assertFalse(controller.isRunning());
    }
}
