package io.floci.core.docker;

import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * One kind of Docker object's legacy label keys, each mapped from the {@code io.floci.*} key
 * that replaced it. Writers set only the new key and pass the labels through
 * {@link #withLegacyAliases}; readers go through {@link #labelValue}, {@link #matches} and
 * {@link #consistent}; a Docker-side label filter goes through {@link #listByLabels}, since a
 * filter is an AND and cannot ask for "new key or legacy key".
 */
public final class LabelAliases {

    private static final Logger LOG = Logger.getLogger(LabelAliases.class);

    /**
     * A legacy key whose single value stood for several new labels at once, such as
     * {@code floci_component=ec2-vpc} for {@code io.floci.service=ec2} plus
     * {@code io.floci.component=vpc-network}.
     */
    public record Composite(Map<String, String> labels, String legacyKey, String legacyValue) {

        public Composite {
            labels = Map.copyOf(labels);
            Objects.requireNonNull(legacyKey, "legacyKey");
            Objects.requireNonNull(legacyValue, "legacyValue");
        }
    }

    private final Map<String, String> legacyByKey;
    private final List<Composite> composites;

    /**
     * @param legacyByKey each new {@code io.floci.*} key mapped to the legacy key it replaced
     * @param composites  legacy keys whose one value stood for several new labels
     */
    public LabelAliases(Map<String, String> legacyByKey, List<Composite> composites) {
        this.legacyByKey = Map.copyOf(legacyByKey);
        this.composites = List.copyOf(composites);
    }

    /** Every key this table names, new and legacy. */
    public Set<String> keys() {
        Set<String> keys = new LinkedHashSet<>();
        legacyByKey.forEach((key, legacy) -> {
            keys.add(key);
            keys.add(legacy);
        });
        for (Composite composite : composites) {
            keys.addAll(composite.labels().keySet());
            keys.add(composite.legacyKey());
        }
        return keys;
    }

    /** {@code labels} plus the legacy alias of each new key present, carrying the same value. */
    public Map<String, String> withLegacyAliases(Map<String, String> labels) {
        Map<String, String> aliased = new LinkedHashMap<>(labels);
        legacyByKey.forEach((key, legacy) -> {
            String value = labels.get(key);
            if (value != null) {
                aliased.put(legacy, value);
            }
        });
        for (Composite composite : composites) {
            if (containsAll(labels, composite.labels())) {
                aliased.put(composite.legacyKey(), composite.legacyValue());
            }
        }
        return aliased;
    }

    /** The value under {@code key}, or under its legacy alias when {@code key} is absent. */
    public String labelValue(Map<String, String> labels, String key) {
        if (labels == null) {
            return null;
        }
        String value = labels.get(key);
        return value != null ? value : legacyValue(labels, key);
    }

    /**
     * Whether {@code labels} carry {@code expected} under {@code key}, for a decision that
     * removes or trusts the object: at least one of the key and its legacy alias is present,
     * and every one present equals {@code expected}. An object whose new and legacy values
     * disagree never matches.
     */
    public boolean matches(Map<String, String> labels, String key, String expected) {
        if (labels == null) {
            return false;
        }
        String value = labels.get(key);
        String legacy = legacyValue(labels, key);
        if (value == null && legacy == null) {
            return false;
        }
        return (value == null || value.equals(expected)) && (legacy == null || legacy.equals(expected));
    }

    /**
     * False, with a warning, when any new key and its legacy alias are both present with
     * different values. Floci always writes the two together, so a disagreement means
     * something outside Floci relabelled the object, which a destructive path then leaves alone.
     */
    public boolean consistent(String objectId, Map<String, String> labels) {
        if (labels == null) {
            return true;
        }
        Set<String> keys = new LinkedHashSet<>(legacyByKey.keySet());
        composites.forEach(composite -> keys.addAll(composite.labels().keySet()));
        for (String key : keys) {
            String value = labels.get(key);
            String legacy = legacyValue(labels, key);
            if (value != null && legacy != null && !value.equals(legacy)) {
                LOG.warnv("Leaving Docker object {0} alone: label {1}={2} disagrees with its legacy alias ({3})",
                        objectId, key, value, legacy);
                return false;
            }
        }
        return true;
    }

    /**
     * The label filters that find an object labelled with {@code filter}: the filter itself
     * and, when any of its keys has a legacy alias, the same filter spelled with the legacy keys.
     */
    public List<Map<String, String>> labelFilters(Map<String, String> filter) {
        Map<String, String> legacy = new LinkedHashMap<>(filter);
        for (Composite composite : composites) {
            if (containsAll(filter, composite.labels())) {
                composite.labels().keySet().forEach(legacy::remove);
                legacy.put(composite.legacyKey(), composite.legacyValue());
            }
        }
        filter.forEach((key, value) -> {
            String legacyKey = legacyByKey.get(key);
            if (legacyKey != null) {
                legacy.remove(key);
                legacy.put(legacyKey, value);
            }
        });
        return legacy.equals(filter) ? List.of(filter) : List.of(filter, legacy);
    }

    /**
     * Runs {@code query} once per filter of {@link #labelFilters} and merges the results by
     * object id, so an object labelled with the new keys, the legacy keys or both is listed once.
     */
    public <T> List<T> listByLabels(Map<String, String> filter, Function<Map<String, String>, List<T>> query,
                                    Function<T, String> idOf) {
        Map<String, T> byId = new LinkedHashMap<>();
        for (Map<String, String> variant : labelFilters(filter)) {
            List<T> found = query.apply(variant);
            if (found != null) {
                found.forEach(object -> byId.putIfAbsent(idOf.apply(object), object));
            }
        }
        return new ArrayList<>(byId.values());
    }

    /** The value under {@code key}'s legacy alias, or null when it has none or the label is absent. */
    public String legacyValue(Map<String, String> labels, String key) {
        String legacyKey = legacyByKey.get(key);
        if (legacyKey != null) {
            return labels.get(legacyKey);
        }
        for (Composite composite : composites) {
            if (composite.labels().containsKey(key) && labels.containsKey(composite.legacyKey())) {
                String legacy = labels.get(composite.legacyKey());
                return composite.legacyValue().equals(legacy) ? composite.labels().get(key) : legacy;
            }
        }
        return null;
    }

    private static boolean containsAll(Map<String, String> labels, Map<String, String> expected) {
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            if (!Objects.equals(labels.get(entry.getKey()), entry.getValue())) {
                return false;
            }
        }
        return true;
    }
}
