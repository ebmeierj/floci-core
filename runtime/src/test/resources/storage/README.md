# Storage format fixtures

Files written by the emulators' storage code, read back by floci-core's backends. They are compared byte for
byte or by SHA-256: never edit or regenerate one to make a test pass, since a change here is a change to what
users have on disk.

| Directory | Written by | Read by |
|---|---|---|
| `persistent/`, `hybrid/`, `wal/` | floci-aws | `StorageFormatFixtureTest` |
| `gcp/` | floci-gcp 0.14.0 | `EmulatorFixtureCompatibilityTest` |
| `oci/` | floci-oci | `EmulatorFixtureCompatibilityTest` |
| `az/` | floci-az 0.18.0 | `EmulatorFixtureCompatibilityTest` |

## floci-aws: `persistent/`, `hybrid/`, `wal/`

Copied from [floci-io/floci](https://github.com/floci-io/floci) `src/test/resources/storage/{persistent,hybrid,wal}`
at `bece631041035bb2f76db3f2fb260071b1fa8330`, last changed by `1c9ed3f7066b348952514154bfbf987af06a61e0` (#9976).
Its partitioned-store fixtures (`partitioned/`) are not copied: the backend that reads them is not in floci-core.

`persistent/scoped-records.json` was copied later, from the same commit, last changed by
`78b60befe6819005a55366828185504966fc2b33` (#10023). It pins the keys a floci-aws account store keeps
(`<account>/<key>`, `<account>/<region>/<key>` and unprefixed keys from before multi-account support), which
floci-core reads through floci-aws's key codecs (`AwsAccountKeys`, `AwsRegionKeys` in the tests).

| File | SHA-256 |
|---|---|
| `persistent/scoped-records.json` | `cded434b9b9ce3e2fb2a7a5a2750cdf85456e06f6373ec832575973862f6ad65` |
