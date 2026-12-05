package io.floci.core.docker;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The Docker labels every Floci emulator writes on the containers, networks and volumes it creates.
 *
 * <p>Two families:
 * <ul>
 *   <li>The emulator labels ({@link #defaultLabels}): {@code floci=true}, {@code floci_emulator=floci-<cloud>} and,
 *       when the emulator runs under a resource namespace, {@code floci_namespace}. They mark an object as created by
 *       a Floci emulator, and by which one, so several emulators can share one Docker daemon.</li>
 *   <li>The resource identity labels ({@link #identityLabels}) in the {@code io.floci.*} namespace: the cloud
 *       ({@code io.floci=<cloud>}), the emulated service and resource, then the cloud's own scope (an account and
 *       Region, a subscription and resource group, a project and location, a compartment and Region). Each emulator
 *       names its scope labels with {@link #key}, so they all share the namespace.</li>
 * </ul>
 *
 * <p>Labels an emulator wrote before it took the {@code io.floci.*} namespace are mapped with {@link LabelAliases}.
 */
public final class FlociLabels {

    /** The namespace of every resource identity label. */
    public static final String NAMESPACE = "io.floci";

    /** The cloud the object belongs to, such as {@code io.floci=gcp}. */
    public static final String CLOUD = NAMESPACE;

    /** The emulated service, such as {@code rds} or {@code cloudsql}. */
    public static final String SERVICE = NAMESPACE + ".service";

    /** The emulated resource, in the form a user of the cloud's own tools names it. */
    public static final String RESOURCE_ID = NAMESPACE + ".resource-id";

    /** The emulator process that owns the object, for cleanup that must leave other processes' objects alone. */
    public static final String OWNER = NAMESPACE + ".owner";

    /** The Region of the emulated resource, for clouds that call it a Region. */
    public static final String REGION = NAMESPACE + ".region";

    /** The location of the emulated resource, for clouds that call it a location. */
    public static final String LOCATION = NAMESPACE + ".location";

    /** Marks an object as created by a Floci emulator; always {@code true}. */
    public static final String MANAGED = "floci";

    /** The emulator that created the object, {@code floci-<cloud>}. */
    public static final String EMULATOR = "floci_emulator";

    /** The resource namespace the emulator ran under, when it had one. */
    public static final String RESOURCE_NAMESPACE = "floci_namespace";

    /** A label name inside the namespace: lowercase words, joined by dots or hyphens. */
    private static final Pattern NAME = Pattern.compile("[a-z0-9]+(?:[.-][a-z0-9]+)*");

    /** A cloud token, as it appears in {@code floci-<cloud>} and {@code io.floci=<cloud>}. */
    private static final Pattern CLOUD_TOKEN = Pattern.compile("[a-z0-9]+");

    private FlociLabels() {
    }

    /**
     * The label key {@code io.floci.<name>}, for a label only one cloud writes, such as {@code key("account")} or
     * {@code key("compartment")}.
     *
     * @throws IllegalArgumentException when {@code name} is not lowercase words joined by dots or hyphens
     */
    public static String key(String name) {
        Objects.requireNonNull(name, "name");
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Not a Floci label name (lowercase words joined by dots or hyphens): "
                    + name);
        }
        return NAMESPACE + "." + name;
    }

    /**
     * The name an emulator gives itself, {@code floci-<cloud>}: the value of {@link #EMULATOR}, and the start of every
     * container, network and volume name it creates.
     *
     * @throws IllegalArgumentException when {@code cloud} is not one lowercase word, such as {@code aws}
     */
    public static String emulatorName(String cloud) {
        return "floci-" + cloudToken(cloud);
    }

    /**
     * The emulator labels: {@code floci=true}, {@code floci_emulator=floci-<cloud>}, and {@code floci_namespace} when
     * {@code resourceNamespace} is not blank. A new, modifiable map in that order.
     */
    public static Map<String, String> defaultLabels(String cloud, String resourceNamespace) {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(MANAGED, "true");
        labels.put(EMULATOR, emulatorName(cloud));
        if (resourceNamespace != null && !resourceNamespace.isBlank()) {
            labels.put(RESOURCE_NAMESPACE, resourceNamespace);
        }
        return labels;
    }

    /**
     * The resource identity labels: {@code io.floci=<cloud>}, {@link #SERVICE}, {@link #RESOURCE_ID}, then the cloud's
     * scope labels in the order given. A null or blank value leaves its key out, as a container that backs no single
     * resource has no resource id. A new, modifiable map in that order.
     *
     * @param scope the cloud's scope labels, keys from {@link #key} or the shared {@link #REGION} and
     *              {@link #LOCATION}; iterated in its own order
     */
    public static Map<String, String> identityLabels(String cloud, String service, String resourceId,
                                                     Map<String, String> scope) {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(CLOUD, cloudToken(cloud));
        putIfNotBlank(labels, SERVICE, service);
        putIfNotBlank(labels, RESOURCE_ID, resourceId);
        if (scope != null) {
            scope.forEach((key, value) -> putIfNotBlank(labels, requireNamespaced(key), value));
        }
        return labels;
    }

    /**
     * The emulator label keys, which a user-supplied label must never set, so it cannot pass an object off as another
     * emulator's. An emulator adds the keys of its {@link LabelAliases}.
     */
    public static Set<String> reservedKeys() {
        return Set.of(MANAGED, EMULATOR, RESOURCE_NAMESPACE);
    }

    private static String cloudToken(String cloud) {
        Objects.requireNonNull(cloud, "cloud");
        if (!CLOUD_TOKEN.matcher(cloud).matches()) {
            throw new IllegalArgumentException("Not a cloud token (one lowercase word, such as aws): " + cloud);
        }
        return cloud;
    }

    private static String requireNamespaced(String key) {
        Objects.requireNonNull(key, "scope label key");
        if (!key.startsWith(NAMESPACE + ".") || !NAME.matcher(key.substring(NAMESPACE.length() + 1)).matches()) {
            throw new IllegalArgumentException("A scope label must be in the " + NAMESPACE + " namespace: " + key);
        }
        return key;
    }

    private static void putIfNotBlank(Map<String, String> labels, String key, String value) {
        if (value != null && !value.isBlank()) {
            labels.put(key, value);
        }
    }
}
