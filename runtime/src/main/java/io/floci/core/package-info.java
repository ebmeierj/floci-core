/**
 * floci-core: the infrastructure the Floci emulators share, as one Quarkus extension.
 *
 * <p>Each emulator keeps its wire protocols, auth, error mapping and cloud catalogs; this extension carries what
 * they do the same way (storage, Docker, DNS, TLS, lifecycle, the {@code /_floci} control plane), so a fix there
 * reaches every cloud through one version bump.
 */
package io.floci.core;
