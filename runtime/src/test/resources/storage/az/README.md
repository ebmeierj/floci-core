# floci-az fixtures

Copied unchanged from [floci-io/floci-az](https://github.com/floci-io/floci-az) `src/test/resources/storage/` at
`a28d5dd46d6b5f29a70cd25fd7bfab91597c3363`, last changed by `3c3a05959292b5db5a1e75156d24c03cf6540171` (#860).
Written by floci-az 0.18.0's `WalStorage`; floci-az's `WalGoldenLogTest` pins it and documents the operations
behind it.

| File | SHA-256 |
|---|---|
| `wal-0.18.0.wal` | `818f44f60c8c3a80c7fa0dd4355f8ca1c1528a0a214ce3310c7d265c65fd17a3` |

Its PUT (`0x01`) and DELETE (`0x02`) records are the format floci-core writes. Its two `0x03` records are not:
floci-az frames a batch as delete count, key frames, put count and key/value frames, where floci-aws's and
floci-core's `0x03` is one CBOR map of puts. floci-core reads them in the `AZURE_BINARY` dialect only.
