package io.floci.core;

import jakarta.enterprise.context.ApplicationScoped;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;

/**
 * The floci-core version an emulator runs, as the build stamped it into {@code META-INF/floci-core.properties}.
 *
 * <p>An emulator reports it next to its own version, so a bug report names both.
 */
@ApplicationScoped
public class CoreVersion {

    static final String RESOURCE = "META-INF/floci-core.properties";

    private final String version;

    public CoreVersion() {
        this(CoreVersion.class.getClassLoader(), RESOURCE);
    }

    CoreVersion(ClassLoader loader, String resource) {
        this.version = read(loader, resource);
    }

    /** The version, such as {@code 0.1.0}. */
    public String version() {
        return version;
    }

    private static String read(ClassLoader loader, String resource) {
        try (InputStream in = loader.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(resource + " is missing from the floci-core jar");
            }
            Properties properties = new Properties();
            properties.load(in);
            String version = properties.getProperty("version", "").strip();
            if (version.isEmpty() || version.startsWith("${")) {
                throw new IllegalStateException(resource + " holds no version: " + version);
            }
            return version;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + resource, e);
        }
    }
}
