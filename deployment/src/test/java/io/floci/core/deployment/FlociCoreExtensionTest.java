package io.floci.core.deployment;

import io.floci.core.CoreVersion;
import io.quarkus.test.QuarkusExtensionTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.util.List;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An application that adds floci-core gets the feature installed and the core beans injectable. */
class FlociCoreExtensionTest {

    @RegisterExtension
    static final QuarkusExtensionTest APP = new QuarkusExtensionTest()
            .setLogRecordPredicate(record -> record.getMessage() != null
                    && record.getMessage().contains("Installed features"))
            .assertLogRecords(FlociCoreExtensionTest::listsTheFeature);

    @Inject
    CoreVersion coreVersion;

    @Test
    void coreVersionIsInjectable() {
        assertFalse(coreVersion.version().isBlank());
        assertFalse(coreVersion.version().contains("${"), coreVersion.version());
    }

    private static void listsTheFeature(List<LogRecord> records) {
        assertTrue(records.stream().anyMatch(record -> String.valueOf(record.getParameters() == null
                        ? record.getMessage()
                        : List.of(record.getParameters())).contains(FlociCoreProcessor.FEATURE)),
                "startup did not list " + FlociCoreProcessor.FEATURE + " among the installed features");
    }
}
