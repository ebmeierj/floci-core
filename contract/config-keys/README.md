# Config key inventory

The canonical floci-core config keys, the key each emulator uses today, and the generator that keeps the table in step with the emulators. This is the input for core's config key interceptor.

| File | What it is |
|---|---|
| `config-keys.md` | The mapping table: canonical core key against each emulator's key, default and notes. The table part is generated; the prose around it is hand-written. |
| `core-relevant.md` | Generated. Every key of the core groups, per emulator, with env var, type, default, bundled value and source line. |
| `dumps/<emulator>.tsv` | Generated. Every config key of each emulator, so nothing is lost. |
| `dumps/refs.tsv` | Generated. The commit each dump was read from. |
| `generate.py` | The generator (Python 3 standard library only). |

## Regenerate

```sh
python3 -I generate.py --fetch   # git fetch -q origin in the four repos, then regenerate
python3 -I generate.py           # regenerate from the refs as they are
```

The script reads `origin/main` of `floci-aws`, `floci-az`, `floci-gcp` and `floci-oci` with `git show` and `git grep`, never the working trees, so whatever branch is checked out does not matter. It expects the four repos next to this floci-core checkout (`../floci-aws` and so on), or, in a git worktree, next to the main checkout; use `--root DIR` or `FLOCI_ROOT` for another location, and `--ref REF` for another ref.

To change the mapping, edit the rows in `SECTIONS` in `generate.py` and regenerate. Do not edit the generated files or the part of `config-keys.md` between the `GENERATED` markers.

## Check

```sh
python3 -I generate.py --check            # exit 1 on drift
python3 -I generate.py --check --strict   # also compare source line numbers
```

`--check` needs the four emulator repos, so it runs on a developer machine, not in floci-core's CI. Run it before changing a mapping row and after an emulator adds or renames a key.

`--check` regenerates everything in memory and diffs it against the files on disk. A key added, removed, renamed, retyped or given a new default shows up as a diff, and a new key in a core group also appears under "Core-group keys not in the table" in `config-keys.md` until a row claims it. By default line numbers are ignored, so an unrelated edit to `EmulatorConfig.java` is not drift.

## Sources used

`dumps/refs.tsv` holds the commit of each emulator the files were last generated from.

## What the parser handles

It reads every file under `src/main/java` that carries `@ConfigMapping`, plus any file that defines a group type those reference, and walks from the root mapping:

- property names in SmallRye's kebab case (checked against `StringUtil.skewer` for all 803 method names in the four repos), `@WithName`, `@WithParentName`;
- nested group interfaces, resolved by lexical scope first and then by simple name, including groups declared as siblings of the root and inside other groups;
- `Optional<Group>`, `Map<String, Group>` (`.*.`), `List<Group>` (`[*].`), and leaf `Optional`, `OptionalInt`, `List`, `Map`, enums;
- `@WithDefault` string constants (concatenations of literals too), `@Deprecated`, and `@WithDefault` on a group (recorded as a flag);
- interface inheritance (`extends`);
- the bundled `application.yml` values for each key, and any key under the prefix there that matches no mapping method.

## Known limits

- It is a lexer and a brace matcher, not a Java compiler. A `@WithDefault` that is not a string literal (a constant reference) is kept as source text in `<...>`; none exist today.
- `@WithConverter` (aws's `docker.connect-timeout`) is reported but does not change the key name. Not handled because no repo uses them today: `@WithDefaults`, `@WithUnnamedKey`, `@WithKeys` (flagged if they appear, but names are not adjusted), a naming strategy other than kebab case, and `@ConfigMapping(namingStrategy = ...)`.
- Keys read outside `@ConfigMapping` are not inventoried: `@ConfigProperty` injections (for example aws's `localstack.parity`) and the `resolveProperty("floci....")` calls in each `TlsConfigSource`. Hard-coded values are found only where a row in `SECTIONS` names a regex for them.
- Values set by other config sources are not reflected in the defaults: aws's `HostDefaultsConfigSource` (native binary outside a container), the `ENV` lines of the images (`STORAGE_PERSISTENT_PATH=/app/data` in all four), and `%profile` sections of `application.yml`, which the YAML reader skips.
- The YAML reader covers the block style the four `application.yml` files use (mappings, scalar and mapping sequences, flow lists, block scalars); anchors, aliases and multi-document files are not supported.
- The env column turns a Map key or list index into `*`. For a Map key containing a dash the real env var is ambiguous, which SmallRye resolves only if the key also appears in another source.
