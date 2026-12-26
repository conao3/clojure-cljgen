# Stage 1 evidence

The API snapshot captures --help and 76 public Vars from the ten source
namespaces loaded by cljgen.main. All ten fresh Kaocha runs passed with
37 tests and 414 assertions each. Median wall time was 5.242 s.
See baseline.json for the JVM invocation and exclusions.

## Findings for independent verification

### A1 Git list crashes on a root marker

`src/cljgen/git.clj:235-244`

Commit empty templates/.cljgen.yml and templates/good/.cljgen.yml in a temporary Git repo. Run list --repo DIR. StringIndexOutOfBoundsException, range [10, 9) for length 21. The marker has no name between prefix and suffix. Skip the root marker and list good, matching local discovery.

### A2 Local list ignores revision

`src/cljgen/main.clj:55-60`

Run list --config-dir DIR --rev missing on the same fixture. Printed good and returned 0. Local discovery never consumes rev. Reject --rev without --repo as open-template does for inspect and gen.

### A3 Nested project collides with an answers record

`src/cljgen/store.clj:54-88`

In a fresh home with separate state, generate template demo into p, then template x into p/demo.edn. Both templates have empty configs and one plain file. First gen exited 0. Second exited 1 with Not a directory. answers/home/p/demo.edn must be both the first record and the parent of x.edn. Allow both records to coexist. Check backward compatibility before changing the layout.

### A4 Recovery accepts unrelated flags

`src/cljgen/update.clj:376-382`

Run update --resume --force -C DIR with a fresh state directory. Reached recovery and reported No interrupted update for this project. The option check omits force, all, allow-dirty, skip-tasks and config-dir. Reject unrelated flags before opening state, consistent with README line 136.

## Purge review

All 37 deftest bodies were distinct after dropping their names. Repeated
absence checks in generation preflight cover different failure paths.
Permission tests conditionally skip when permissions do not bind the user.
No vacuous test or redundant body justified removal. No sleep calls were
found in source, JVM tests or the shell integration test.

No confirmed dead code. Repeated parameter normalization crosses public
entry points that also accept direct callers. Removing a check would need
separate evidence. No source or test changes proposed for this stage.
