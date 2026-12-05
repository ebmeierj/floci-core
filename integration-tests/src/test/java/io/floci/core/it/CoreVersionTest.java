package io.floci.core.it;

import io.floci.core.CoreVersion;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** An application that only adds floci-core boots, and the core beans are there without any setup of its own. */
@QuarkusTest
class CoreVersionTest {

    @Inject
    CoreVersion coreVersion;

    @Test
    void theApplicationSeesTheCoreVersion() {
        assertFalse(coreVersion.version().isBlank());
        assertFalse(coreVersion.version().contains("${"), coreVersion.version());
    }
}
