package io.floci.core.docker;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * floci-aws's alias tests, run against its container and network tables rebuilt here exactly as floci-aws declares
 * them, plus floci-gcp's table.
 */
class LabelAliasesTest {

    /** floci-aws's container aliases. */
    static final LabelAliases CONTAINERS = new LabelAliases(
            Map.of(FlociLabels.OWNER, "floci_owner_port",
                    FlociLabels.key("ecs.run"), "floci.ecs-run",
                    FlociLabels.key("ecs.credentials-proxy"), "floci.ecs-task-role-credentials-proxy",
                    FlociLabels.key("security-group.helper"), "floci.security-group-helper",
                    FlociLabels.key("security-group.workload"), "floci.security-group-workload",
                    FlociLabels.key("component"), "floci.component"),
            List.of());

    /** floci-aws's VPC network aliases, with the one composite. */
    static final LabelAliases NETWORKS = new LabelAliases(
            Map.of(FlociLabels.OWNER, "floci_vpc_owner_port",
                    FlociLabels.RESOURCE_ID, "floci_vpc_id",
                    FlociLabels.REGION, "floci_vpc_region"),
            List.of(new LabelAliases.Composite(
                    Map.of(FlociLabels.SERVICE, "ec2", FlociLabels.key("component"), "vpc-network"),
                    "floci_component", "ec2-vpc")));

    @Test
    void containerAliasesWriteEachLegacyKeyWithTheNewKeysValue() {
        Map<String, String> labels = CONTAINERS.withLegacyAliases(Map.of(
                "io.floci.owner", "alpha/4566",
                "io.floci.ecs.run", "run-1",
                "io.floci.ecs.credentials-proxy", "true",
                "io.floci.security-group.helper", "true",
                "io.floci.security-group.workload", "true",
                "io.floci.component", "pipes-kafka-rest-bridge",
                "io.floci.service", "ecs"));

        assertEquals("alpha/4566", labels.get("floci_owner_port"));
        assertEquals("run-1", labels.get("floci.ecs-run"));
        assertEquals("true", labels.get("floci.ecs-task-role-credentials-proxy"));
        assertEquals("true", labels.get("floci.security-group-helper"));
        assertEquals("true", labels.get("floci.security-group-workload"));
        assertEquals("pipes-kafka-rest-bridge", labels.get("floci.component"));
        assertEquals("alpha/4566", labels.get("io.floci.owner"), "the new key stays");
        assertEquals("ecs", labels.get("io.floci.service"));
        assertEquals(13, labels.size(), "a key without an alias gains nothing");
    }

    @Test
    void networkAliasesUseTheirOwnLegacyKeysAndTheComposite() {
        Map<String, String> labels = NETWORKS.withLegacyAliases(Map.of(
                "io.floci.owner", "alpha/4566",
                "io.floci.resource-id", "vpc-1",
                "io.floci.region", "us-east-1",
                "io.floci.service", "ec2",
                "io.floci.component", "vpc-network"));

        assertEquals("alpha/4566", labels.get("floci_vpc_owner_port"));
        assertFalse(labels.containsKey("floci_owner_port"), "the container alias of the owner is not a network's");
        assertEquals("vpc-1", labels.get("floci_vpc_id"));
        assertEquals("us-east-1", labels.get("floci_vpc_region"));
        assertEquals("ec2-vpc", labels.get("floci_component"));
    }

    @Test
    void theCompositeAliasNeedsEveryOneOfItsNewLabels() {
        Map<String, String> labels = NETWORKS.withLegacyAliases(Map.of(
                "io.floci.service", "ec2", "io.floci.component", "something-else"));

        assertFalse(labels.containsKey("floci_component"));
    }

    @Test
    void labelValuePrefersTheNewKeyAndFallsBackToTheLegacyOne() {
        LabelAliases aliases = CONTAINERS;

        assertEquals("4566", aliases.labelValue(Map.of("io.floci.owner", "4566"), "io.floci.owner"));
        assertEquals("4566", aliases.labelValue(Map.of("floci_owner_port", "4566"), "io.floci.owner"));
        assertEquals("4566", aliases.labelValue(
                Map.of("io.floci.owner", "4566", "floci_owner_port", "4566"), "io.floci.owner"));
        assertEquals("4566", aliases.labelValue(
                Map.of("io.floci.owner", "4566", "floci_owner_port", "4567"), "io.floci.owner"));
        assertNull(aliases.labelValue(Map.of(), "io.floci.owner"));
        assertNull(aliases.labelValue(null, "io.floci.owner"));
        assertEquals("run-1", CONTAINERS.labelValue(Map.of("floci.ecs-run", "run-1"), "io.floci.ecs.run"));
    }

    @Test
    void labelValueReadsTheCompositeBackIntoEachOfItsNewKeys() {
        LabelAliases aliases = NETWORKS;
        Map<String, String> legacy = Map.of("floci_component", "ec2-vpc", "floci_vpc_id", "vpc-1");

        assertEquals("ec2", aliases.labelValue(legacy, "io.floci.service"));
        assertEquals("vpc-network", aliases.labelValue(legacy, "io.floci.component"));
        assertEquals("vpc-1", aliases.labelValue(legacy, "io.floci.resource-id"));
    }

    @Test
    void matchesRequiresEveryOwnerKeyPresentToAgree() {
        LabelAliases aliases = CONTAINERS;

        assertTrue(aliases.matches(Map.of("io.floci.owner", "4566"), "io.floci.owner", "4566"));
        assertTrue(aliases.matches(Map.of("floci_owner_port", "4566"), "io.floci.owner", "4566"));
        assertTrue(aliases.matches(
                Map.of("io.floci.owner", "4566", "floci_owner_port", "4566"), "io.floci.owner", "4566"));
        assertFalse(aliases.matches(
                Map.of("io.floci.owner", "4566", "floci_owner_port", "4567"), "io.floci.owner", "4566"));
        assertFalse(aliases.matches(
                Map.of("io.floci.owner", "4567", "floci_owner_port", "4566"), "io.floci.owner", "4566"));
        assertFalse(aliases.matches(Map.of(), "io.floci.owner", "4566"), "an unowned object matches nobody");
    }

    @Test
    void consistentRejectsAnObjectWhoseNewAndLegacyLabelsDisagree() {
        LabelAliases containers = CONTAINERS;
        LabelAliases networks = NETWORKS;

        assertTrue(containers.consistent("c", Map.of("io.floci.owner", "4566")));
        assertTrue(containers.consistent("c", Map.of("floci_owner_port", "4566")));
        assertTrue(containers.consistent("c", Map.of("io.floci.owner", "4566", "floci_owner_port", "4566")));
        assertFalse(containers.consistent("c", Map.of("io.floci.owner", "4566", "floci_owner_port", "4567")));
        assertFalse(containers.consistent("c", Map.of("io.floci.ecs.run", "a", "floci.ecs-run", "b")));
        assertTrue(networks.consistent("n", Map.of(
                "io.floci.service", "ec2", "io.floci.component", "vpc-network", "floci_component", "ec2-vpc")));
        assertFalse(networks.consistent("n", Map.of("io.floci.component", "other", "floci_component", "ec2-vpc")));
        assertFalse(networks.consistent("n", Map.of("io.floci.resource-id", "vpc-1", "floci_vpc_id", "vpc-2")));
    }

    @Test
    void labelFiltersSpellTheSameFilterWithTheLegacyKeys() {
        assertEquals(
                List.of(Map.of("io.floci.service", "ecs", "io.floci.owner", "4566"),
                        Map.of("io.floci.service", "ecs", "floci_owner_port", "4566")),
                CONTAINERS.labelFilters(
                        Map.of("io.floci.service", "ecs", "io.floci.owner", "4566")));
        assertEquals(
                List.of(Map.of("io.floci.service", "ec2", "io.floci.component", "vpc-network"),
                        Map.of("floci_component", "ec2-vpc")),
                NETWORKS.labelFilters(
                        Map.of("io.floci.service", "ec2", "io.floci.component", "vpc-network")));
        assertEquals(
                List.of(Map.of("io.floci.service", "ec2")),
                CONTAINERS.labelFilters(Map.of("io.floci.service", "ec2")),
                "a filter with no aliased key is queried once");
    }

    @Test
    void listByLabelsQueriesEachKeySetAndListsEveryObjectOnce() {
        Map<Map<String, String>, List<String>> daemon = Map.of(
                Map.of("io.floci.owner", "4566"), List.of("new-only", "both"),
                Map.of("floci_owner_port", "4566"), List.of("legacy-only", "both"));

        List<String> found = CONTAINERS.listByLabels(
                Map.of("io.floci.owner", "4566"), daemon::get, id -> id);

        assertEquals(List.of("new-only", "both", "legacy-only"), found);
    }

    @Test
    void gcpAliasesWriteItsLegacyKeys() {
        LabelAliases gcp = new LabelAliases(Map.of(
                FlociLabels.SERVICE, "floci_service",
                FlociLabels.RESOURCE_ID, "floci_resource",
                FlociLabels.key("project"), "floci_project",
                FlociLabels.LOCATION, "floci_location"), List.of());

        Map<String, String> labels = gcp.withLegacyAliases(FlociLabels.identityLabels("gcp", "cloudsql", "inst",
                Map.of(FlociLabels.key("project"), "demo", FlociLabels.LOCATION, "us-central1")));

        assertEquals("cloudsql", labels.get("floci_service"));
        assertEquals("inst", labels.get("floci_resource"));
        assertEquals("demo", labels.get("floci_project"));
        assertEquals("us-central1", labels.get("floci_location"));
        assertEquals("gcp", labels.get("io.floci"));
        assertEquals(9, labels.size());
    }

    @Test
    void aCompositeCopiesItsLabels() {
        Map<String, String> source = new HashMap<>(Map.of(FlociLabels.SERVICE, "ec2"));
        LabelAliases.Composite composite = new LabelAliases.Composite(source, "floci_component", "ec2-vpc");
        source.put(FlociLabels.SERVICE, "changed");

        assertEquals(Map.of(FlociLabels.SERVICE, "ec2"), composite.labels());
    }
}
