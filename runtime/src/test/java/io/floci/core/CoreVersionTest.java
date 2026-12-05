package io.floci.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoreVersionTest {

    private static final ClassLoader LOADER = CoreVersionTest.class.getClassLoader();

    @Test
    void readsTheStampedVersion() {
        assertEquals("1.2.3", new CoreVersion(LOADER, "core-version/stamped.properties").version());
    }

    @Test
    void theBuildStampsTheJarsOwnResource() {
        String version = new CoreVersion().version();

        assertFalse(version.isBlank());
        assertFalse(version.contains("${"), version);
    }

    @Test
    void aMissingResourceFailsLoudly() {
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new CoreVersion(LOADER, "core-version/absent.properties"));
        assertTrue(failure.getMessage().contains("missing"), failure.getMessage());
    }

    @Test
    void anUnfilteredOrBlankVersionFailsLoudly() {
        assertThrows(IllegalStateException.class, () -> new CoreVersion(LOADER, "core-version/unfiltered.properties"));
        assertThrows(IllegalStateException.class, () -> new CoreVersion(LOADER, "core-version/blank.properties"));
    }
}
