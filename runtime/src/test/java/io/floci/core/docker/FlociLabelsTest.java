package io.floci.core.docker;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The labels each emulator writes today, rebuilt with core: the expected maps are the ones each emulator's own
 * {@code ContainerStorageHelper} builds on its main branch, key for key and in the same order.
 */
class FlociLabelsTest {

    @Test
    void sharedKeysAreInTheNamespace() {
        assertEquals("io.floci", FlociLabels.CLOUD);
        assertEquals("io.floci.service", FlociLabels.SERVICE);
        assertEquals("io.floci.resource-id", FlociLabels.RESOURCE_ID);
        assertEquals("io.floci.owner", FlociLabels.OWNER);
        assertEquals("io.floci.region", FlociLabels.REGION);
        assertEquals("io.floci.location", FlociLabels.LOCATION);
    }

    @Test
    void keyNamesACloudsOwnLabel() {
        assertEquals("io.floci.account", FlociLabels.key("account"));
        assertEquals("io.floci.resource-group", FlociLabels.key("resource-group"));
        assertEquals("io.floci.ecs.credentials-proxy", FlociLabels.key("ecs.credentials-proxy"));
        for (String bad : List.of("", "Account", "account_id", ".account", "account.", "a..b", "a b")) {
            assertThrows(IllegalArgumentException.class, () -> FlociLabels.key(bad), bad);
        }
    }

    @Test
    void defaultLabelsMarkTheEmulator() {
        for (String cloud : List.of("aws", "az", "gcp", "oci")) {
            assertEquals(List.of(Map.entry("floci", "true"), Map.entry("floci_emulator", "floci-" + cloud)),
                    List.copyOf(FlociLabels.defaultLabels(cloud, "").entrySet()), cloud);
            assertEquals(List.of(Map.entry("floci", "true"), Map.entry("floci_emulator", "floci-" + cloud),
                            Map.entry("floci_namespace", "alpha")),
                    List.copyOf(FlociLabels.defaultLabels(cloud, "alpha").entrySet()), cloud);
        }
        assertEquals(2, FlociLabels.defaultLabels("aws", null).size());
        assertThrows(IllegalArgumentException.class, () -> FlociLabels.emulatorName("AWS"));
        assertThrows(IllegalArgumentException.class, () -> FlociLabels.emulatorName("floci-aws"));
    }

    @Test
    void awsIdentityLabels() {
        assertEquals(entries("io.floci", "aws", "io.floci.service", "rds", "io.floci.resource-id", "db-1",
                        "io.floci.account", "000000000000", "io.floci.region", "us-east-1"),
                List.copyOf(FlociLabels.identityLabels("aws", "rds", "db-1",
                        scope(FlociLabels.key("account"), "000000000000", FlociLabels.REGION, "us-east-1")).entrySet()));
    }

    @Test
    void azureIdentityLabels() {
        assertEquals(entries("io.floci", "az", "io.floci.service", "postgres", "io.floci.resource-id", "srv",
                        "io.floci.subscription", "sub", "io.floci.resource-group", "rg", "io.floci.location", "eastus"),
                List.copyOf(FlociLabels.identityLabels("az", "postgres", "srv",
                        scope(FlociLabels.key("subscription"), "sub", FlociLabels.key("resource-group"), "rg",
                                FlociLabels.LOCATION, "eastus")).entrySet()));
    }

    @Test
    void gcpIdentityLabels() {
        assertEquals(entries("io.floci", "gcp", "io.floci.service", "cloudsql", "io.floci.resource-id", "inst",
                        "io.floci.project", "demo", "io.floci.location", "us-central1"),
                List.copyOf(FlociLabels.identityLabels("gcp", "cloudsql", "inst",
                        scope(FlociLabels.key("project"), "demo", FlociLabels.LOCATION, "us-central1")).entrySet()));
    }

    @Test
    void ociIdentityLabels() {
        assertEquals(entries("io.floci", "oci", "io.floci.service", "psql", "io.floci.resource-id", "ocid1.x",
                        "io.floci.compartment", "ocid1.c", "io.floci.region", "us-ashburn-1"),
                List.copyOf(FlociLabels.identityLabels("oci", "psql", "ocid1.x",
                        scope(FlociLabels.key("compartment"), "ocid1.c", FlociLabels.REGION, "us-ashburn-1")).entrySet()));
    }

    @Test
    void blankOrMissingValuesAreLeftOut() {
        Map<String, String> scope = new LinkedHashMap<>();
        scope.put(FlociLabels.key("account"), null);
        scope.put(FlociLabels.REGION, " ");
        assertEquals(entries("io.floci", "aws", "io.floci.service", "ecr"),
                List.copyOf(FlociLabels.identityLabels("aws", "ecr", "", scope).entrySet()));
        assertEquals(entries("io.floci", "aws"), List.copyOf(FlociLabels.identityLabels("aws", null, null, null).entrySet()));
    }

    @Test
    void scopeLabelsMustBeInTheNamespace() {
        assertThrows(IllegalArgumentException.class,
                () -> FlociLabels.identityLabels("aws", "rds", "db", Map.of("account", "1")));
        assertThrows(IllegalArgumentException.class,
                () -> FlociLabels.identityLabels("aws", "rds", "db", Map.of("io.floci.Account", "1")));
    }

    @Test
    void reservedKeysAreTheEmulatorLabels() {
        assertEquals(Set.of("floci", "floci_emulator", "floci_namespace"), FlociLabels.reservedKeys());
    }

    private static Map<String, String> scope(String... keyValues) {
        Map<String, String> scope = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            scope.put(keyValues[i], keyValues[i + 1]);
        }
        return scope;
    }

    private static List<Map.Entry<String, String>> entries(String... keyValues) {
        return List.copyOf(scope(keyValues).entrySet());
    }
}
