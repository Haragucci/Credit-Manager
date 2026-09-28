package op.creditmanager.client.gui.modern.recovery;

import op.creditmanager.client.storage.db.DatabaseManager;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecoveryActionPolicyTest {
    private final RecoveryActionPolicy policy = new RecoveryActionPolicy();

    @Test
    void unresolvedStorageOffersPathChangeAutoDetectionAndRecheck() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.STORAGE_LOCATION_UNRESOLVED, false);

        assertEquals(List.of(
                RecoveryActionPolicy.Action.CHANGE_PATH,
                RecoveryActionPolicy.Action.AUTO_DETECT,
                RecoveryActionPolicy.Action.RECHECK,
                RecoveryActionPolicy.Action.COPY_DIAGNOSTICS
        ), decision.visibleActions());
        assertEquals(decision.visibleActions(), decision.enabledActions());
    }

    @Test
    void invalidBootstrapConfigurationOffersExplicitQuarantineRepair() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.STORAGE_CONFIGURATION_INVALID, false);

        assertEquals(List.of(
                RecoveryActionPolicy.Action.REPAIR_STORAGE_CONFIG,
                RecoveryActionPolicy.Action.RECHECK,
                RecoveryActionPolicy.Action.COPY_DIAGNOSTICS
        ), decision.visibleActions());
        assertTrue(decision.isEnabled(RecoveryActionPolicy.Action.REPAIR_STORAGE_CONFIG));
        assertTrue(decision.isEnabled(RecoveryActionPolicy.Action.RECHECK));
        assertFalse(decision.isVisible(RecoveryActionPolicy.Action.CHANGE_PATH));
        assertFalse(decision.isVisible(RecoveryActionPolicy.Action.AUTO_DETECT));
        assertFalse(decision.isVisible(RecoveryActionPolicy.Action.RETRY_PRIMARY));
    }

    @Test
    void secondaryInstanceOffersPrimaryRetryAndPathChange() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.SECONDARY_INSTANCE, false);

        assertEquals(List.of(
                RecoveryActionPolicy.Action.RETRY_PRIMARY,
                RecoveryActionPolicy.Action.CHANGE_PATH,
                RecoveryActionPolicy.Action.COPY_DIAGNOSTICS
        ), decision.visibleActions());
        assertEquals(decision.visibleActions(), decision.enabledActions());
    }

    @Test
    void storageIoFailureOffersPathChangeAndRecheck() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.STORAGE_IO_FAILED, false);

        assertEquals(List.of(
                RecoveryActionPolicy.Action.CHANGE_PATH,
                RecoveryActionPolicy.Action.RECHECK,
                RecoveryActionPolicy.Action.COPY_DIAGNOSTICS
        ), decision.visibleActions());
        assertEquals(decision.visibleActions(), decision.enabledActions());
    }

    @Test
    void storageFailuresExposeStateSpecificUserGuidance() {
        String unresolved = policy.description(DatabaseManager.DatabaseAvailability.STORAGE_LOCATION_UNRESOLVED);
        String secondary = policy.description(DatabaseManager.DatabaseAvailability.SECONDARY_INSTANCE);
        String ioFailure = policy.description(DatabaseManager.DatabaseAvailability.STORAGE_IO_FAILED);

        assertTrue(policy.title(DatabaseManager.DatabaseAvailability.STORAGE_LOCATION_UNRESOLVED)
                .contains("Datenpfad"));
        assertTrue(unresolved.contains("Instanzsignale"));
        assertTrue(secondary.contains("anderer Prozess"));
        assertTrue(ioFailure.contains("beschrieben oder gesperrt"));
        assertFalse(unresolved.equals(secondary));
        assertFalse(secondary.equals(ioFailure));
    }

    @Test
    void runningRecoveryKeepsActionsVisibleButDisablesAllOfThem() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.STORAGE_LOCATION_UNRESOLVED, true);

        assertEquals(List.of(
                RecoveryActionPolicy.Action.CHANGE_PATH,
                RecoveryActionPolicy.Action.AUTO_DETECT,
                RecoveryActionPolicy.Action.RECHECK,
                RecoveryActionPolicy.Action.COPY_DIAGNOSTICS
        ), decision.visibleActions());
        assertTrue(decision.enabledActions().isEmpty());
        assertFalse(decision.isEnabled(RecoveryActionPolicy.Action.CHANGE_PATH));
        assertFalse(decision.isEnabled(RecoveryActionPolicy.Action.AUTO_DETECT));
        assertFalse(decision.isEnabled(RecoveryActionPolicy.Action.RECHECK));
    }

    @Test
    void healthyStateOffersNoRecoveryAction() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.HEALTHY, false);

        assertTrue(decision.visibleActions().isEmpty());
        assertTrue(decision.enabledActions().isEmpty());
    }

    @Test
    void databaseRecoveryStatesRetainRecheck() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.SCHEMA_REPAIRABLE, false);

        assertEquals(List.of(
                RecoveryActionPolicy.Action.CHANGE_PATH,
                RecoveryActionPolicy.Action.REPAIR,
                RecoveryActionPolicy.Action.RECHECK,
                RecoveryActionPolicy.Action.SNAPSHOT,
                RecoveryActionPolicy.Action.RESTORE,
                RecoveryActionPolicy.Action.COPY_DIAGNOSTICS
        ), decision.visibleActions());
        assertTrue(decision.isEnabled(RecoveryActionPolicy.Action.RECHECK));
    }

    @Test
    void missingDatabaseOffersPathCorrectionRecheckAndRestore() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.MISSING_DATABASE, false);

        assertEquals(List.of(
                RecoveryActionPolicy.Action.CHANGE_PATH,
                RecoveryActionPolicy.Action.RECHECK,
                RecoveryActionPolicy.Action.RESTORE,
                RecoveryActionPolicy.Action.COPY_DIAGNOSTICS
        ), decision.visibleActions());
        assertFalse(decision.isVisible(RecoveryActionPolicy.Action.SNAPSHOT));
        assertFalse(decision.isVisible(RecoveryActionPolicy.Action.CREATE_EMPTY));
    }

    @Test
    void identityMismatchAllowsForensicSnapshotAndValidatedRestore() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.STORAGE_IDENTITY_MISMATCH, false);

        assertEquals(List.of(
                RecoveryActionPolicy.Action.CHANGE_PATH,
                RecoveryActionPolicy.Action.RECHECK,
                RecoveryActionPolicy.Action.SNAPSHOT,
                RecoveryActionPolicy.Action.RESTORE,
                RecoveryActionPolicy.Action.COPY_DIAGNOSTICS
        ), decision.visibleActions());
        assertFalse(decision.isVisible(RecoveryActionPolicy.Action.REPAIR));
        assertFalse(decision.isVisible(RecoveryActionPolicy.Action.HEALTHY_BACKUP));
    }

    @Test
    void storageConflictDoesNotOfferGuaranteedFailingRestore() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.STORAGE_CONFLICT, false);

        assertEquals(List.of(
                RecoveryActionPolicy.Action.CHANGE_PATH,
                RecoveryActionPolicy.Action.RECHECK,
                RecoveryActionPolicy.Action.SNAPSHOT,
                RecoveryActionPolicy.Action.COPY_DIAGNOSTICS
        ), decision.visibleActions());
        assertFalse(decision.isVisible(RecoveryActionPolicy.Action.RESTORE));
    }

    @Test
    void degradedBackupProtectionOffersHealthyBackupAndSnapshot() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.BACKUP_PROTECTION_CRITICAL, false);

        assertEquals(List.of(
                RecoveryActionPolicy.Action.RECHECK,
                RecoveryActionPolicy.Action.HEALTHY_BACKUP,
                RecoveryActionPolicy.Action.SNAPSHOT,
                RecoveryActionPolicy.Action.COPY_DIAGNOSTICS
        ), decision.visibleActions());
    }

    @Test
    void createEmptyIsOfferedOnlyForExplicitUserRecoveryState() {
        for (DatabaseManager.DatabaseAvailability availability : DatabaseManager.DatabaseAvailability.values()) {
            RecoveryActionPolicy.Decision decision = policy.evaluate(availability, false);
            assertEquals(availability == DatabaseManager.DatabaseAvailability.NEEDS_USER_RECOVERY,
                    decision.isVisible(RecoveryActionPolicy.Action.CREATE_EMPTY), availability.name());
        }
    }

    @Test
    void runningDatabaseRecoveryKeepsEveryActionVisibleAndDisablesIt() {
        RecoveryActionPolicy.Decision decision = policy.evaluate(
                DatabaseManager.DatabaseAvailability.NEEDS_USER_RECOVERY, true);

        assertEquals(List.of(
                RecoveryActionPolicy.Action.CHANGE_PATH,
                RecoveryActionPolicy.Action.RECHECK,
                RecoveryActionPolicy.Action.RESTORE,
                RecoveryActionPolicy.Action.CREATE_EMPTY,
                RecoveryActionPolicy.Action.COPY_DIAGNOSTICS
        ), decision.visibleActions());
        assertTrue(decision.enabledActions().isEmpty());
        for (RecoveryActionPolicy.Action action : decision.visibleActions()) assertFalse(decision.isEnabled(action));
    }
}
