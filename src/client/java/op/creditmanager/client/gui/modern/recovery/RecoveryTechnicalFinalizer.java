package op.creditmanager.client.gui.modern.recovery;

import op.creditmanager.client.CreditManagerClient;
import op.creditmanager.client.storage.DataHealth;

import java.util.Objects;
import java.util.function.BooleanSupplier;

public final class RecoveryTechnicalFinalizer implements RecoveryActionController.TechnicalCompletion {
    private static final String FAILURE_REASON = "Runtime-Komponenten konnten nach einer Storage-/Recovery-Aktion nicht neu gebunden werden.";
    private final BooleanSupplier runtimeRebind;

    public RecoveryTechnicalFinalizer(BooleanSupplier runtimeRebind) {
        this.runtimeRebind = Objects.requireNonNull(runtimeRebind, "runtimeRebind");
    }

    public static RecoveryTechnicalFinalizer production() {
        return new RecoveryTechnicalFinalizer(CreditManagerClient::rebindAfterStorageRecovery);
    }

    @Override
    public RecoveryActionController.Result complete(RecoveryActionController.Result result) {
        if (!result.success() || !requiresRuntimeRebind(result.action())) return result;
        try {
            if (runtimeRebind.getAsBoolean()) {
                DataHealth.clearReason(FAILURE_REASON);
                return result;
            }
        } catch (RuntimeException exception) {
            DataHealth.reportRecoveryRequired(FAILURE_REASON);
            CreditManagerClient.LOGGER.error("Technical runtime rebind after {} failed", result.action(), exception);
            return new RecoveryActionController.Result(result.action(), false,
                    new TechnicalCompletionException(FAILURE_REASON, exception));
        }
        DataHealth.reportRecoveryRequired(FAILURE_REASON);
        CreditManagerClient.LOGGER.error("Technical runtime rebind after {} did not complete", result.action());
        return new RecoveryActionController.Result(result.action(), false,
                new TechnicalCompletionException(FAILURE_REASON));
    }

    static boolean requiresRuntimeRebind(RecoveryActionController.Action action) {
        return switch (action) {
            case REPAIR_STORAGE_CONFIG, REPAIR, RECHECK, RETRY_PRIMARY, RESTORE, CREATE_EMPTY, APPLY_STORAGE, AUTO_DETECT -> true;
            case HEALTHY_BACKUP, SNAPSHOT, PATH_CHECK -> false;
        };
    }

    public static final class TechnicalCompletionException extends RuntimeException {
        public TechnicalCompletionException(String message) {
            super(message);
        }

        public TechnicalCompletionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
