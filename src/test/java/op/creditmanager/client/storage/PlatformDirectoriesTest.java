package op.creditmanager.client.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PlatformDirectoriesTest {
    @TempDir Path temporary;
    private final PlatformDirectories directories = new PlatformDirectories();

    @Test
    void windowsUsesRoamingLocationAndSupportsOtherVolumeLikeAbsoluteBases() {
        Path roaming = temporary.resolve("Roaming");
        assertEquals(roaming.resolve("CreditManager/BackupMirror"),
                directories.mirrorBase("Windows 11", Map.of("APPDATA", roaming.toString()), temporary.toString()));
    }

    @Test
    void linuxRespectsXdgAndHasStableFallback() {
        Path xdg = temporary.resolve("xdg-data");
        assertEquals(xdg.resolve("CreditManager/BackupMirror"),
                directories.mirrorBase("Linux", Map.of("XDG_DATA_HOME", xdg.toString()), temporary.toString()));
        assertEquals(temporary.resolve(".local/share/CreditManager/BackupMirror"),
                directories.mirrorBase("Linux", Map.of(), temporary.toString()));
    }

    @Test
    void macUsesApplicationSupportWithoutInferringGameDirectory() {
        assertEquals(temporary.resolve("Library/Application Support/CreditManager/BackupMirror"),
                directories.mirrorBase("Mac OS X", Map.of(), temporary.toString()));
    }

    @Test
    void missingStableBaseDisablesGuessing() {
        assertNull(directories.mirrorBase("Linux", Map.of("XDG_DATA_HOME", "relative"), ""));
    }
}
