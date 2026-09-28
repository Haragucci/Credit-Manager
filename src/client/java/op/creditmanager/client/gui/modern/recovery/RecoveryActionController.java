package op.creditmanager.client.gui.modern.recovery;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class RecoveryActionController {
    private long sequence;
    private long activeTicket;
    private boolean disposed;
    private boolean running;
    private State state = State.idle();

    public synchronized void reopen() {
        disposed = false;
    }

    public boolean start(Action action, Supplier<Boolean> operation, Executor executor,
                         Consumer<Runnable> publication, TechnicalCompletion technicalCompletion,
                         Consumer<Result> uiCompletion) {
        Objects.requireNonNull(action);
        Objects.requireNonNull(operation);
        Objects.requireNonNull(executor);
        Objects.requireNonNull(publication);
        Objects.requireNonNull(technicalCompletion);
        Objects.requireNonNull(uiCompletion);
        long ticket;
        synchronized (this) {
            if (disposed || running) return false;
            running = true;
            ticket = ++sequence;
            activeTicket = ticket;
            state = State.running(action);
        }
        AtomicBoolean finalized = new AtomicBoolean();
        AtomicBoolean uiPublished = new AtomicBoolean();
        try {
            CompletableFuture.supplyAsync(operation, executor).whenComplete((success, error) -> {
                Result result = finalizeOperation(ticket, action,
                        new Result(action, error == null && Boolean.TRUE.equals(success), error),
                        technicalCompletion, finalized);
                if (result != null) dispatchUi(publication, ticket, result, uiCompletion, uiPublished);
            });
        } catch (RuntimeException submissionFailure) {
            Result result = finalizeOperation(ticket, action, new Result(action, false, submissionFailure),
                    technicalCompletion, finalized);
            if (result != null) dispatchUi(publication, ticket, result, uiCompletion, uiPublished);
        }
        return true;
    }

    private void dispatchUi(Consumer<Runnable> publication, long ticket, Result result,
                            Consumer<Result> uiCompletion, AtomicBoolean uiPublished) {
        try {
            publication.accept(() -> publishUi(ticket, result, uiCompletion, uiPublished));
        } catch (RuntimeException publicationFailure) {
            if (!uiPublished.compareAndSet(false, true)) return;
            synchronized (this) {
                if (!disposed && ticket == sequence) state = State.error(result.action());
            }
        }
    }

    private Result finalizeOperation(long ticket, Action action, Result operationResult,
                                     TechnicalCompletion technicalCompletion, AtomicBoolean finalized) {
        if (!finalized.compareAndSet(false, true)) return null;
        Result result;
        try {
            result = Objects.requireNonNull(technicalCompletion.complete(operationResult), "technicalCompletion result");
        } catch (RuntimeException technicalFailure) {
            result = new Result(action, false, technicalFailure);
        }
        synchronized (this) {
            if (ticket == activeTicket) {
                running = false;
                activeTicket = 0L;
            }
            if (!disposed && ticket == sequence) {
                state = result.success() ? State.success(result.action()) : State.error(result.action());
            }
        }
        return result;
    }

    private void publishUi(long ticket, Result result, Consumer<Result> uiCompletion, AtomicBoolean uiPublished) {
        if (!uiPublished.compareAndSet(false, true)) return;
        synchronized (this) {
            if (disposed || ticket != sequence) return;
        }
        uiCompletion.accept(result);
    }

    public synchronized State state() {
        return state;
    }

    public synchronized boolean isRunning() {
        return running;
    }

    public synchronized void close() {
        disposed = true;
        sequence++;
        state = State.idle();
    }

    public enum Action { REPAIR_STORAGE_CONFIG, REPAIR, RECHECK, RETRY_PRIMARY, HEALTHY_BACKUP, SNAPSHOT, RESTORE, CREATE_EMPTY, APPLY_STORAGE, AUTO_DETECT, PATH_CHECK }
    public enum Status { IDLE, RUNNING, SUCCESS, ERROR }
    public record State(Status status, Action action) {
        public static State idle() { return new State(Status.IDLE, null); }
        public static State running(Action action) { return new State(Status.RUNNING, action); }
        public static State success(Action action) { return new State(Status.SUCCESS, action); }
        public static State error(Action action) { return new State(Status.ERROR, action); }
    }
    public record Result(Action action, boolean success, Throwable error) { }

    @FunctionalInterface
    public interface TechnicalCompletion {
        Result complete(Result result);
    }
}
