# Config key mapping

The canonical floci-core config keys, and the key each emulator uses today. It is the input for core's config key interceptor, which will accept each emulator's current keys while core reads the canonical ones.

Everything between the `GENERATED` markers below comes from `generate.py`, which reads each emulator's `origin/main` straight from git (see `README.md`). Edit the mapping rows in `SECTIONS` in `generate.py`, not the table. Text outside the markers is hand-written and kept on regeneration.

## How to read the table

Keys are relative to each emulator's prefix: `floci` (aws), `floci-az`, `floci-gcp`, `floci-oci`. A cell shows the emulator's key and its default. "none" means no `@WithDefault`. "(yml `x`)" means the bundled `src/main/resources/application.yml` sets a different value, which wins over `@WithDefault` at runtime. "hard-coded" cites the source line that fixes the value instead of reading a key. An empty cell means the emulator has no such setting.

`*` in a key is a Map key or one named per-service group (`storage.services.<service>.mode`); `[*]` is a List index.

The status under each canonical key:

- *decided*: the canonical name or shape chosen for core (the key review of 2026-12-03 is under "Decisions" below).
- *same key*: the same key in every emulator that has it. It is canonical as it stands and needs no alias.
- *aws only*: cloud-neutral, but its class moves to core only when a second emulator adopts it. Until then the key stays in floci-aws under the same name.
- *legacy alias*: an old key an emulator still reads, mapped to the canonical key in the row above.
- *stays per emulator*: cloud- or service-specific; not a core key.
- *core constant*: not configurable; listed because the value differs or must be kept.

## Environment variables

Every key also has the standard SmallRye environment form: the full property name upper-cased with each non-alphanumeric character turned into `_`. The prefixes are:

| Emulator | Property prefix | Env prefix | Example (`tls.https-port`) |
|---|---|---|---|
| aws | `floci.` | `FLOCI_` | `FLOCI_TLS_HTTPS_PORT` (today `FLOCI_TLS_AWS_HTTPS_PORT`) |
| az | `floci-az.` | `FLOCI_AZ_` | `FLOCI_AZ_TLS_HTTPS_PORT` |
| gcp | `floci-gcp.` | `FLOCI_GCP_` | `FLOCI_GCP_TLS_HTTPS_PORT` |
| oci | `floci-oci.` | `FLOCI_OCI_` | `FLOCI_OCI_TLS_HTTPS_PORT` |

List entries use an index with a double underscore before the field (`FLOCI_AZ_DOCKER_REGISTRY_CREDENTIALS_0__SERVER`). The env column of `dumps/*.tsv` gives the form for every key, with `*` standing for a Map key or list index.

The interceptor only needs to map property names: when it asks for a legacy property such as `floci.tls.aws-https-port`, SmallRye's env source also answers from `FLOCI_TLS_AWS_HTTPS_PORT`. Two cases need more than that:

- aws's `application.yml` also reads unprefixed env vars for the CORS keys (`EXTRA_CORS_ALLOWED_ORIGINS`, `EXTRA_CORS_ALLOWED_HEADERS`, `EXTRA_CORS_EXPOSE_HEADERS`). They survive only while aws keeps those `${...}` expressions in its own `application.yml`.
- A key whose Map segment contains a dash (a per-service storage key such as `key-vault`) cannot be resolved from an env var alone once core uses a Map; see the `storage.services.*.mode` row.

## Groups covered, and why

The table covers the config groups core is to own (`CoreDockerConfig`, `CoreStorageConfig`, `CoreDnsConfig`, `CoreTlsConfig`, `CoreInitHooksConfig`, `CoreJacksonConfig`), and these base settings:

- `port` and `hostname`: members of core's `FlociCoreConfig`.
- `base-url`: every emulator derives `effectiveBaseUrl()` from it and every `TlsConfigSource` reads it, so core cannot build URLs or SANs without it.
- The request size limit: all four set `quarkus.http.limits.max-body-size`, three of them from a key.
- CORS (`security.*cors*`): `GlobalCorsFilter` exists in aws and oci and is to move to core.
- `services.docker-network`, and the Docker host override keys that live under `services.`: core's container builder and `DockerHostResolver` read them.
- The aws-only, cloud-neutral keys of classes in these groups that move to core later (Docker resilience, `NetworkExposureGuard`, request log), so the table is complete when those classes move.

Not covered: cloud identity and region settings (`default-region`, `default-account-id`, `default-project-id`, `default-tenancy-id`, `partitions.*`, `cloud.*`, `tenants`, `subscriptions`), which stay per emulator or go through `EmulatorIdentity`; per-service settings under `services.*` (including per-service `docker-network` overrides); auth (`auth.*`); and the UI sidecar (az `ui.*`, aws `services.ui.*`), to map when it moves. All of these are in `dumps/`.

<!-- BEGIN GENERATED: python3 -I generate.py -->

Keys per emulator on `origin/main`: aws 816, az 245, gcp 123, oci 136. Rows: 27 decided, 26 same key, 19 aws only, 5 stays per emulator, 2 core constant, 1 legacy alias.

### Base and edge

| Canonical (core) | aws (`floci.`) | az (`floci-az.`) | gcp (`floci-gcp.`) | oci (`floci-oci.`) | Notes |
|---|---|---|---|---|---|
| `port`<br>*decided* | `port` = `4566` | `port` = `4577` | `port` = `4588` | `port` = `4599` | `FlociCoreConfig.port()`. Per-emulator default; the interceptor maps nothing. Each `application.yml` feeds it to `quarkus.http.port`. |
| `hostname`<br>*decided* | `hostname` = none | `hostname` = none | `hostname` = none | `hostname` = none | `FlociCoreConfig.hostname()`. Also read before CDI by each `TlsConfigSource` (SANs). |
| `base-url`<br>*decided* | `base-url` = `http://localhost:4566` | `base-url` = `http://localhost:4577` | `base-url` = `http://localhost:4588` | `base-url` = `http://localhost:4599` | Defaults differ. Needed by core for `effectiveBaseUrl()` and read by every `TlsConfigSource`. Behavior differs: aws and oci switch the scheme to https when TLS is on, az and gcp do not (az has a separate https helper). A `FlociCoreConfig` member next to `hostname()`. |
| `max-request-size`<br>*decided* | `protocols.max-request-size` = `2048` | hard-coded: `quarkus.http.limits.max-body-size: 2G` set directly (application.yml:9) | `max-request-size` = `512` | `max-request-size` = `2048` | Request body limit in MB, fed to `quarkus.http.limits.max-body-size`. aws moved it from the root to `protocols.` and keeps `floci.max-request-size` as a legacy alias in `FlociConfigRelocationsInterceptor`. The root key is canonical (gcp and oci need no alias), which reverses that move: `protocols.max-request-size` becomes aws's legacy key. Defaults differ: 2048 (aws, oci), 512 (gcp), 2 GB hard-coded (az). |
| `security.extra-cors-allowed-origins`<br>*decided* | `security.extra-cors-allowed-origins` = none (yml `${EXTRA_CORS_ALLOWED_ORIGINS:}`) | hard-coded: Quarkus CORS (`quarkus.http.cors`), permissive (application.yml:16) |  | `security.extra-cors-allowed-origins` = none | aws also reads env `EXTRA_CORS_ALLOWED_ORIGINS` through `application.yml`. `GlobalCorsFilter` exists in aws and oci. az uses Quarkus's own CORS filter instead; gcp has per-service CORS filters only (GCS, Firebase Auth). |
| `security.extra-cors-allowed-headers`<br>*decided* | `security.extra-cors-allowed-headers` = none (yml `${EXTRA_CORS_ALLOWED_HEADERS:}`) |  |  | `security.extra-cors-allowed-headers` = none | aws also reads env `EXTRA_CORS_ALLOWED_HEADERS` through `application.yml`. |
| `security.extra-cors-expose-headers`<br>*decided* | `security.extra-cors-expose-headers` = none (yml `${EXTRA_CORS_EXPOSE_HEADERS:}`) |  |  | `security.extra-cors-expose-headers` = none | aws also reads env `EXTRA_CORS_EXPOSE_HEADERS` through `application.yml`. |
| `security.disable-cors-headers`<br>*decided* | `security.disable-cors-headers` = `false` |  |  | `security.disable-cors-headers` = `false` |  |
| `security.cors-allow-private-network`<br>*decided* | `security.cors-allow-private-network` = `false` |  |  | `security.cors-allow-private-network` = `false` |  |
| `security.allow-unsafe-network-exposure`<br>*aws only* | `security.allow-unsafe-network-exposure` = `false` |  |  |  | `NetworkExposureGuard`. The aws compat image sets it to true (`docker/Dockerfile.compat`). |
| `security.allow-private-jwt-targets`<br>*stays per emulator* | `security.allow-private-jwt-targets` = `false` |  |  |  | API Gateway JWT authorizer setting. |
| `request-log.enabled`<br>*aws only* | `request-log.enabled` = `false` |  |  |  | `RequestLogFilter`. |
| `request-log.file`<br>*aws only* | `request-log.file` = none |  |  |  |  |

### Docker

| Canonical (core) | aws (`floci.`) | az (`floci-az.`) | gcp (`floci-gcp.`) | oci (`floci-oci.`) | Notes |
|---|---|---|---|---|---|
| `docker.docker-host`<br>*same key* | `docker.docker-host` = `unix:///var/run/docker.sock` | `docker.docker-host` = `unix:///var/run/docker.sock` | `docker.docker-host` = `unix:///var/run/docker.sock` | `docker.docker-host` = `unix:///var/run/docker.sock` | az's `TlsConfigSource` also reads it before CDI. |
| `docker.host-override`<br>*decided* | `docker.host-override` = none | `services.functions.docker-host-override` = none | hard-coded: no override; `host.docker.internal` or `172.17.0.1` chosen in code (DockerHostResolver.java:19) | `docker.host-override` = none | OCI's location is canonical, and aws has it since #10025. aws still reads its old key, `services.lambda.docker-host-override` (used for every sidecar, not only Lambda), as a deprecated alias in `EmulatorConfig.effectiveDockerHostOverride()`. gcp gains the key with core. |
| `services.lambda.docker-host-override`<br>*legacy alias* | `services.lambda.docker-host-override` = none |  |  |  | aws's old key for `docker.host-override`, still read with a one-time deprecation warning. |
| `docker.endpoint-mode`<br>*decided* |  | `docker.endpoint-mode` = `auto` |  | `docker.endpoint-mode` = `auto` | New for aws and gcp. Enum `DockerEndpointMode` (`auto`, `published`) in both az and oci. |
| `docker.log-max-size`<br>*same key* | `docker.log-max-size` = `10m` | `docker.log-max-size` = `10m` | `docker.log-max-size` = `10m` | `docker.log-max-size` = `10m` |  |
| `docker.log-max-file`<br>*same key* | `docker.log-max-file` = `3` | `docker.log-max-file` = `3` | `docker.log-max-file` = `3` | `docker.log-max-file` = `3` | A String holding a number, in all four. |
| `docker.docker-config-path`<br>*same key* | `docker.docker-config-path` = none | `docker.docker-config-path` = none | `docker.docker-config-path` = none | `docker.docker-config-path` = none |  |
| `docker.resource-namespace`<br>*same key* | `docker.resource-namespace` = none | `docker.resource-namespace` = none | `docker.resource-namespace` = none | `docker.resource-namespace` = none | aws's `HostDefaultsConfigSource` (ordinal 260) sets `host-${floci.port}` for a native binary run outside a container; the others have no such default. |
| `docker.registry-credentials[*].server`<br>*same key* | `docker.registry-credentials[*].server` = none | `docker.registry-credentials[*].server` = none | `docker.registry-credentials[*].server` = none | `docker.registry-credentials[*].server` = none | A List of groups. aws puts `@WithDefault("")` on the list. |
| `docker.registry-credentials[*].username`<br>*same key* | `docker.registry-credentials[*].username` = none | `docker.registry-credentials[*].username` = none | `docker.registry-credentials[*].username` = none | `docker.registry-credentials[*].username` = none |  |
| `docker.registry-credentials[*].password`<br>*same key* | `docker.registry-credentials[*].password` = none | `docker.registry-credentials[*].password` = none | `docker.registry-credentials[*].password` = none | `docker.registry-credentials[*].password` = none |  |
| `docker.image-registry-base`<br>*same key* | `docker.image-registry-base` = none |  | `docker.image-registry-base` = none | `docker.image-registry-base` = none | Missing in az (a deferred stub in the az docker convergence). |
| `docker.api-timeout`<br>*decided* | `docker.api-timeout-seconds` = `300` |  | `docker.api-timeout` = `30s` |  | Type differs: aws `int`, gcp `Duration`. Same setting, different name, type and default: aws `int` seconds (300), gcp `Duration` (30s). A `Duration`, like `storage.hybrid.flush-interval` (no unit suffix); aws's key becomes legacy and needs a seconds-to-Duration conversion in the interceptor. |
| `docker.connect-timeout`<br>*decided* | `docker.connect-timeout` = `30s` |  |  |  | New in aws #10132: `DockerClientProducer`'s connect timeout, hard-coded to 30 s before. A `Duration` from the start, per the units decision, so no legacy alias. Core takes it with `DockerClientProducer` ; the other three have no key. |
| `docker.image-pull-timeout-seconds`<br>*same key* | `docker.image-pull-timeout-seconds` = `300` |  |  | `docker.image-pull-timeout-seconds` = `300` |  |
| `docker.network`<br>*decided* | `services.docker-network` = none | `services.docker-network` = none | `services.docker-network` = none | `services.docker-network` = none | The shared network for every sidecar. Moves next to the other `docker.*` keys because core's container builder owns it; `services.docker-network` (the same key in all four) becomes a legacy alias in every emulator. Per-service `services.<svc>.docker-network` overrides stay per emulator. |
| `docker.allow-ssh-host`<br>*aws only* | `docker.allow-ssh-host` = `false` |  |  |  | `SshDockerEndpoint`. |
| `docker.max-connections`<br>*aws only* | `docker.max-connections` = `1024` |  |  |  | `FlociDockerHttpClient`. |
| `docker.streaming-max-connections`<br>*aws only* | `docker.streaming-max-connections` = `3072` |  |  |  |  |
| `docker.connection-request-timeout-seconds`<br>*aws only* | `docker.connection-request-timeout-seconds` = `30` |  |  |  |  |
| `docker.pool-gauge-interval-seconds`<br>*aws only* | `docker.pool-gauge-interval-seconds` = `60` |  |  |  |  |
| `docker.breaker-failure-threshold`<br>*aws only* | `docker.breaker-failure-threshold` = `3` |  |  |  | `DockerCircuitBreaker`. |
| `docker.breaker-probe-interval-seconds`<br>*aws only* | `docker.breaker-probe-interval-seconds` = `5` |  |  |  |  |
| `docker.max-concurrent-launches`<br>*aws only* | `docker.max-concurrent-launches` = `0` |  |  |  | `LaunchBulkheadDockerHttpClient`. |
| `docker.events-exit-detection`<br>*aws only* | `docker.events-exit-detection` = `false` |  |  |  | `DockerExitEvents`. |
| `docker.service-max-containers.*`<br>*aws only* | `docker.service-max-containers.*` = none |  |  |  | `Map<String, Integer>`. |
| `docker.log-poll-interval-millis`<br>*aws only* | `docker.log-poll-interval-millis` = `1000` |  |  |  |  |
| `docker.log-driver-mode`<br>*aws only* | `docker.log-driver-mode` = `false` |  |  |  |  |
| `docker.log-driver-host`<br>*aws only* | `docker.log-driver-host` = none |  |  |  |  |
| `docker.log-driver-port`<br>*aws only* | `docker.log-driver-port` = `12201` |  |  |  |  |
| `docker.extra-labels[*].key`<br>*aws only* | `docker.extra-labels[*].key` = none |  |  |  | A List of groups with `@WithDefault("")`. Likely core once the shared `io.floci.*` label constants move. |
| `docker.extra-labels[*].value`<br>*aws only* | `docker.extra-labels[*].value` = none |  |  |  |  |

### Storage

| Canonical (core) | aws (`floci.`) | az (`floci-az.`) | gcp (`floci-gcp.`) | oci (`floci-oci.`) | Notes |
|---|---|---|---|---|---|
| `storage.mode`<br>*same key* | `storage.mode` = `hybrid` (yml `memory`) | `storage.mode` = `memory` | `storage.mode` = `memory` | `storage.mode` = `memory` | aws declares `@WithDefault("hybrid")`, but its `application.yml` sets `memory`, so the effective default is `memory` in all four. |
| `storage.persistent-path`<br>*same key* | `storage.persistent-path` = `./data` | `storage.persistent-path` = `./data` | `storage.persistent-path` = `./data` | `storage.persistent-path` = `./data` | Every image sets `<PREFIX>STORAGE_PERSISTENT_PATH=/app/data` (`docker/Dockerfile*`). aws's `HostDefaultsConfigSource` uses a per-user data directory for a native binary outside a container. Read before CDI by every `TlsConfigSource` (aws falls back to `HostDataDir`, the others to `./data`). |
| `storage.host-persistent-path`<br>*same key* | `storage.host-persistent-path` = `${floci.storage.persistent-path}` (yml `./data`) | `storage.host-persistent-path` = `${floci-az.storage.persistent-path}` (yml `./data`) | `storage.host-persistent-path` = `./data` | `storage.host-persistent-path` = `${floci-oci.storage.persistent-path}` (yml `./data`) | Declared defaults differ (`${<prefix>.storage.persistent-path}` in aws, az, oci; `./data` in gcp), but aws, az and oci set `./data` in `application.yml`, so the effective default is `./data` in all four. aws's `HostDefaultsConfigSource` makes it follow `storage.persistent-path` for a native binary outside a container. A core default written as an expression must use the emulator prefix. |
| `storage.prune-volumes-on-delete`<br>*same key* | `storage.prune-volumes-on-delete` = `false` | `storage.prune-volumes-on-delete` = `false` | `storage.prune-volumes-on-delete` = `false` | `storage.prune-volumes-on-delete` = `false` |  |
| `storage.wal.compaction-interval-ms`<br>*same key* | `storage.wal.compaction-interval-ms` = `30000` | `storage.wal.compaction-interval-ms` = `30000` | `storage.wal.compaction-interval-ms` = `30000` | `storage.wal.compaction-interval-ms` = `30000` | Kept with its `-ms` suffix: the key review renames time keys to `Duration` only where the emulators already differ, and this one is identical in all four. |
| `storage.hybrid.flush-interval`<br>*decided* | hard-coded: 5000 ms fallback for services without a flush key (ServiceConfigAccess.java:34) | `storage.hybrid.flush-interval-ms` = `5000` | hard-coded: 5000 ms per service unless its descriptor sets one (ServiceDescriptor.java:53) | hard-coded: 5000 ms fallback for services without a map entry (ServiceConfigAccess.java:17) | Only az has a global key (`long` ms); canonical is unit-free, so presumably a `Duration`. In az the global value is reached only for a service missing from `storage.services` (each named service group has its own `@WithDefault("5000")`). |
| `storage.services.*.mode`<br>*decided* | `storage.services.*.mode` (49 keys) = none | `storage.services.*.mode` (15 keys) = none |  | `storage.services.*.mode` = none | Defaults differ. Per-service mode override. Same key shape in aws, az, oci, but aws and az declare a fixed group per service while oci uses `Map<String, ServiceStorageConfig>`. Core takes oci's Map shape, which accepts the aws and az keys unchanged. Caveat: from an env var SmallRye cannot tell where a dashed Map key ends (`FLOCI_AZ_STORAGE_SERVICES_KEY_VAULT_MODE`), so each dashed service key must also appear in `application.yml`, as aws already does for `resource-groups` with a `${FLOCI_...}` expression. gcp has no per-service override. aws's `application.yml` sets `resourceexplorer2` to `hybrid`. |
| `storage.services.*.flush-interval`<br>*decided* | `storage.services.*.flush-interval-ms` (42 keys) = `15000`, `5000` | `storage.services.*.flush-interval-ms` (15 keys) = `5000` |  | `storage.services.*.flush-interval-ms` = `5000` | A `Duration`, unit-free like `storage.hybrid.flush-interval`, with the `-ms` keys legacy (a pattern alias that converts milliseconds). aws defaults differ: `cloudwatchlogs` 15000, and several aws services have no flush key at all (they get the 5000 ms fallback). |
| `storage.services.dynamodb.item-layout`<br>*stays per emulator* | `storage.services.dynamodb.item-layout` = `single-file` |  |  |  | DynamoDB-specific. |
| `storage.services.dynamodb.item-shards`<br>*stays per emulator* | `storage.services.dynamodb.item-shards` = `1` |  |  |  |  |
| `storage.efs.*`<br>*stays per emulator* | `storage.efs.*` (6 keys) = `busybox:stable`, none |  |  |  | EFS-specific (`owner-uid`, `owner-gid`, `root-permissions`, `init-image`, `mount-user`, `mount-group-add`). |

### DNS

| Canonical (core) | aws (`floci.`) | az (`floci-az.`) | gcp (`floci-gcp.`) | oci (`floci-oci.`) | Notes |
|---|---|---|---|---|---|
| `dns.extra-suffixes`<br>*same key* | `dns.extra-suffixes` = none | `dns.extra-suffixes` = none | `dns.extra-suffixes` = none | `dns.extra-suffixes` = none |  |
| `dns.container-fallback-enabled`<br>*same key* | `dns.container-fallback-enabled` = `true` | `dns.container-fallback-enabled` = `true` | `dns.container-fallback-enabled` = `true` | `dns.container-fallback-enabled` = `true` |  |
| `dns.container-fallback-servers`<br>*same key* | `dns.container-fallback-servers` = `8.8.8.8,8.8.4.4` | `dns.container-fallback-servers` = `8.8.8.8,8.8.4.4` | `dns.container-fallback-servers` = `8.8.8.8,8.8.4.4` | `dns.container-fallback-servers` = `8.8.8.8,8.8.4.4` |  |
| `dns.host-port`<br>*same key* | `dns.host-port` = none |  |  | `dns.host-port` = none |  |
| `dns.bridge-listener-enabled`<br>*decided* | `dns.bridge-listener-enabled` = `true` |  |  |  | aws only, but cloud-neutral and part of the aws `EmbeddedDnsServer` that is core's base, so a core key under its current name. |
| `dns.spoof-aws-endpoints`<br>*stays per emulator* | `dns.spoof-aws-endpoints` = `false` |  |  |  | AWS-specific, so it stays per emulator. Also read before CDI by aws's `TlsConfigSource`. |
| (wildcard domain)<br>*core constant* | hard-coded: `localhost.floci.io` (EmbeddedDnsServer.java:101) | hard-coded: `localhost.floci.io` (EmbeddedDnsServer.java:60) | hard-coded: `localhost.floci.io` (EmbeddedDnsServer.java:58) | hard-coded: `localhost.floci.io` (EmbeddedDnsServer.java:65) | Settled as `localhost.floci.io` for all four; not a key. az now uses it in DNS and in its SANs, and keeps `localhost.floci-az.io` as a legacy SAN (az `TlsConfigSource` `LEGACY_WILDCARD_DOMAIN`). Besides aws, oci also answers `localhost.localstack.cloud` (oci `EmbeddedDnsServer` `LOCALSTACK_SUFFIX`), although LocalStack compatibility is meant to be aws-only. |

### TLS

| Canonical (core) | aws (`floci.`) | az (`floci-az.`) | gcp (`floci-gcp.`) | oci (`floci-oci.`) | Notes |
|---|---|---|---|---|---|
| `tls.enabled`<br>*same key* | `tls.enabled` = `false` | `tls.enabled` = `false` | `tls.enabled` = `false` | `tls.enabled` = `false` | All TLS keys are also read before CDI by each `TlsConfigSource` with hard-coded `<prefix>.tls.*` names, so the legacy-key interceptor must be in place before that `ConfigSource` runs, or `TlsConfigSource` must resolve aliases itself. |
| `tls.cert-path`<br>*same key* | `tls.cert-path` = none | `tls.cert-path` = none | `tls.cert-path` = none | `tls.cert-path` = none |  |
| `tls.key-path`<br>*same key* | `tls.key-path` = none | `tls.key-path` = none | `tls.key-path` = none | `tls.key-path` = none |  |
| `tls.self-signed`<br>*same key* | `tls.self-signed` = `true` | `tls.self-signed` = `true` | `tls.self-signed` = `true` | `tls.self-signed` = `true` |  |
| `tls.https-port`<br>*decided* | `tls.aws-https-port` = `443` | `tls.https-port` = `443` | `tls.https-port` = `443` | `tls.https-port` = `443` | Same type and default (443) everywhere; only aws's name differs. |
| `tls.extra-ca-path`<br>*decided* | `tls.extra-ca-path` = none |  |  |  | aws only today; a core key. |
| `tls.ca-cert-path`<br>*decided* |  | `tls.ca-cert-path` = none |  |  | Azure's user-supplied CA to sign with (merged into core's TLS); not extra trust. |
| `tls.ca-key-path`<br>*decided* |  | `tls.ca-key-path` = none |  |  |  |
| `tls.public-hosts`<br>*decided* |  | `tls.public-hosts` = `false` |  |  | Merged into core's TLS from Azure. |
| `tls.backend-http-port` / `tls.backend-https-port`<br>*decided* | hard-coded: 4510 / 4511 (TlsConfigSource.java:67) | hard-coded: 4570 / 4571 (TlsConfigSource.java:157) | hard-coded: 4580 / 4581 (TlsConfigSource.java:56) | hard-coded: 4510 / 4511 (TlsConfigSource.java:131) | Internal HTTP and HTTPS ports behind the TLS proxy. Hard-coded everywhere. gcp uses 4580/4581 and oci reuses aws's 4510/4511 (oci also repeats them in `TlsProxyServer`), so aws and oci collide when both run natively on one host with TLS on. Two `int` keys with per-emulator defaults (aws 4510/4511, az 4570/4571, gcp 4580/4581); oci moves to 4590/4591 to stop the collision. |
| (TLS certificate file names)<br>*decided* | hard-coded: `floci-server.*`, `floci-root-ca.*` (TlsConfigSource.java:70) | hard-coded: `floci-az-selfsigned*`, `floci-az-user-ca-issued.*` (TlsConfigSource.java:106) | hard-coded: `floci-gcp-selfsigned.*` (TlsConfigSource.java:48) | hard-coded: `floci-selfsigned.*` (TlsConfigSource.java:52) | Certificate file names under `<persistent-path>/tls`, a known core seam. Not a user key: a fixed `EmulatorIdentity` value holding each emulator's current names, so stored certificates keep loading. |

### Init hooks

| Canonical (core) | aws (`floci.`) | az (`floci-az.`) | gcp (`floci-gcp.`) | oci (`floci-oci.`) | Notes |
|---|---|---|---|---|---|
| `init-hooks.dir`<br>*decided* | `init-hooks.dir` = `/etc/floci/init` |  | hard-coded: `/etc/floci-gcp/init` (InitializationHook.java:9) | hard-coded: `/etc/floci-oci/init` (InitializationHook.java:9) | New for gcp and oci, defaulting to today's paths. aws also always reads `/etc/localstack/init` (`InitializationHook.COMPAT_ROOT`), a LocalStack hook only aws turns on. az has no init hooks yet (it gains them with core). |
| `init-hooks.shell-executable`<br>*same key* | `init-hooks.shell-executable` = `/bin/sh` |  | `init-hooks.shell-executable` = `/bin/sh` | `init-hooks.shell-executable` = `/bin/sh` |  |
| `init-hooks.shutdown-grace-period-seconds`<br>*same key* | `init-hooks.shutdown-grace-period-seconds` = `2` |  | `init-hooks.shutdown-grace-period-seconds` = `2` | `init-hooks.shutdown-grace-period-seconds` = `2` |  |
| `init-hooks.timeout-seconds`<br>*same key* | `init-hooks.timeout-seconds` = `30` |  | `init-hooks.timeout-seconds` = `30` | `init-hooks.timeout-seconds` = `30` |  |

### Jackson

| Canonical (core) | aws (`floci.`) | az (`floci-az.`) | gcp (`floci-gcp.`) | oci (`floci-oci.`) | Notes |
|---|---|---|---|---|---|
| `jackson.max-string-length`<br>*decided* | hard-coded: 100,000,000 (JacksonConfig.java:44) | hard-coded: 512 * 1024 * 1024 (536,870,912) (JacksonConfig.java:31) | hard-coded: 100,000,000 (JacksonConfig.java:29) | hard-coded: 100,000,000 (JacksonConfig.java:29) | Hard-coded in all four. "100 MB" is decimal (10^8) while az's "512 MB" is binary (2^29). In aws it applies only to the large-payload mappers; aws's other mappers keep Jackson 2's 20,000,000 (`JACKSON2_MAX_STRING_LENGTH`). aws and az are on Jackson 3 (`tools.jackson`), gcp and oci still on Jackson 2 (`com.fasterxml.jackson`). |
| (max nesting depth)<br>*core constant* | hard-coded: 1000 (JacksonConfig.java:49) | hard-coded: 1000 (JacksonConfig.java:34) | hard-coded: Jackson 2 default (1000) (JacksonConfig.java:128) | hard-coded: Jackson 2 default (1000) (JacksonConfig.java:128) | Core fixes it at 1000 (Azure's `JacksonConfig`); not a key. |

### Core-group keys not in the table

None. Every key in the core groups of the four dumps is mapped above.

<!-- END GENERATED -->

## Divergences found

Confirmed from the older read:

- `tls.aws-https-port` (aws) against `tls.https-port` (az, gcp, oci). Same type and default (443).
- Docker host override in three places: aws `services.lambda.docker-host-override` (read for every sidecar, not only Lambda), az `services.functions.docker-host-override`, oci `docker.host-override`. gcp has none: `DockerHostResolver` picks `host.docker.internal` or `172.17.0.1` in code. aws #10025 (merged 2026-12-03) added `floci.docker.host-override` and keeps the Lambda key as a deprecated alias.
- Hybrid flush interval: az has `storage.hybrid.flush-interval-ms` (5000). gcp hard-codes 5000 ms for every hybrid store. aws and oci have no global key either: each falls back to a hard-coded 5000 ms for services without a per-service key.
- Init hooks: aws has `init-hooks.dir` (`/etc/floci/init`); gcp and oci hard-code `/etc/floci-gcp/init` and `/etc/floci-oci/init`; az has no init hooks at all.
- TLS backend ports: 4510/4511 (aws) and 4570/4571 (az), as recorded. Also found: gcp uses 4580/4581 and oci reuses 4510/4511.
- Jackson string limit: 512 MB in az against 100 MB elsewhere. The units differ too: az's is 512 MiB (536,870,912 bytes), the others are 100,000,000 bytes, and aws applies its limit only to the large-payload mappers (its other mappers keep 20,000,000).

Corrected or new:

- The DNS domain is aligned: az now uses `localhost.floci.io` in DNS and certificates, keeping `localhost.floci-az.io` only as a legacy SAN.
- Docker API timeout: aws `docker.api-timeout-seconds` (`int`, 300) against gcp `docker.api-timeout` (`Duration`, 30s). Same setting, different name, type and default.
- Request size limit: aws `protocols.max-request-size` (2048, with the root key as a legacy alias), gcp and oci `max-request-size` (512 and 2048), az a hard-coded 2G in `application.yml`.
- `storage.mode`: aws declares `@WithDefault("hybrid")`, but its `application.yml` sets `memory`, like the others.
- `storage.host-persistent-path`: aws, az and oci declare `${<prefix>.storage.persistent-path}` and gcp declares `./data`, but aws, az and oci override it to `./data` in `application.yml`, so the effective default is `./data` in all four.
- `effectiveBaseUrl()` switches to `https` when TLS is on in aws and oci, not in az and gcp.
- oci also answers `localhost.localstack.cloud` in its DNS server, although LocalStack compatibility is meant to be aws-only.
- oci's `TlsConfigSource` logs the TLS proxy port with a fallback of `4566` (aws's port) instead of 4599 (`TlsConfigSource.java:130`); only the log line is affected.
- Every `TlsConfigSource` reads its TLS, port, hostname, base-url and persistent-path keys by hard-coded name before CDI starts, so aliases must be visible to that `ConfigSource` too (core is to make its prefix a build-time property).
- aws already has a relocation interceptor, `FlociConfigRelocationsInterceptor` (`floci.max-request-size` and `floci.ecr-base-uri`), which is prior art for core's interceptor and must keep working.

## Decisions (key review, 2026-12-03)

The 13 proposed keys and the open questions were settled:

- **Units.** Time settings in core are unit-free `Duration` keys, like `storage.hybrid.flush-interval`, but only where the emulators already differ: `docker.api-timeout` (aws's `docker.api-timeout-seconds` becomes legacy, converted from seconds) and `storage.services.*.flush-interval` (the `-ms` keys become a pattern alias, converted from milliseconds). `storage.wal.compaction-interval-ms` keeps its name, since it is identical in all four. New keys are `Duration` from the start: the aws Docker connect timeout added in aws #10132 is `docker.connect-timeout`, not `docker.connect-timeout-seconds`.
- **`max-request-size`** stays at the root. gcp and oci need no alias; aws's `protocols.max-request-size` becomes legacy (reversing aws's earlier move), next to the root key it already reads.
- **`docker.network`** replaces `services.docker-network`, which becomes a legacy alias in all four. Per-service `services.<svc>.docker-network` overrides stay per emulator.
- **TLS backend ports** are two `int` keys, `tls.backend-http-port` and `tls.backend-https-port`, with per-emulator defaults: aws 4510/4511, az 4570/4571, gcp 4580/4581, and oci moves from 4510/4511 to 4590/4591 so aws and oci no longer collide.
- **TLS certificate file names** are not a user key: a fixed `EmulatorIdentity` value holding each emulator's current names.
- **Kept as they are:** `base-url` (a `FlociCoreConfig` member), the five `security.*cors*` keys, `storage.services.*.mode` (core takes oci's `Map` shape) and `dns.bridge-listener-enabled`.

