# Stage 2 independent disproof

Reviewed `2a82dab06c178a0b1059684708c96cdcd3ed33e5`. Five findings survived and one was disproved.
No vetoes. A1 through A4 come from audit.json. P1 and CI1 label the
separate performance and CI proposals.

I verified all 74 locked jars against their SHA-256 hashes and ran Kaocha
on OpenJDK 21.0.13. All 37 tests passed with 414 assertions, matching
the Stage 1 counts. The CLI probes used cljgen.test-util/cli with isolated
home, state, cache and Git fixtures. The benchmark used the same classpath
and a fixed 256 MiB heap. disproof.json records the paired nanoseconds.
Native builds and generated-project integration checks were outside this run.

## A1 (survived) Root marker breaks Git listing

`src/cljgen/git.clj:235-244`

Committed empty markers under templates, templates/demo and templates/x. list --repo threw StringIndexOutOfBoundsException (range [10, 9)). Removing only the root marker and committing restored both names. The prefix and suffix share a slash. Local discovery already excludes the root (main.clj:42-52).

Keep git/list-templates returning a set and main/run sorting names. Skip only the nameless marker. Preserve the Unicode and config subdirectory cases in main_test.clj:101-112 and gen_test.clj:137.

## A2 (survived) Local list silently ignores a requested revision

`src/cljgen/main.clj:55-60`

On the same Git worktree, list --config-dir DIR --rev missing printed demo and x with exit 0. Local inspect rejected it with --rev needs --repo (source.clj:82). Even a Git-backed local directory bypasses resolve-rev. Help and README.md:127 scope list revisions to --repo.

Reject this invalid CLI combination only. Preserve uncommitted local discovery and explicit repository revisions. main_test.clj:36-45 exercises that distinction for inspect.

## A3 (survived) A parent record blocks a nested project

`src/cljgen/store.clj:54-88`

With separate home and state, gen demo into ~/p succeeded. Generating x into ~/p/demo.edn failed before writing its output. The regular file answers/home/p/demo.edn would have to contain x.edn. The control ~/p/other.edn succeeded and answers --all showed both successful records. Escaping template slashes cannot prevent this component collision.

Only the bug survives. Preserve documented paths (README.md:161,197 and test/e2e-update.sh:75,142), existing records, record-path and record-template, answers lookup, and update selection and relocation (update.clj:239-260, update_test.clj:227-265). Require compatibility checks in both creation orders before changing storage.

## A4 (survived) Recovery reaches state with unrelated options

`src/cljgen/update.clj:376-382`

For both --resume and --rollback, each of --force, --all, --allow-dirty, --skip-tasks and explicit --config-dir DIR reached No interrupted update and the run left an updates lock. The --dry-run control failed at option validation. Exit 1 alone hides the difference. README.md:136 limits recovery to the mode and optional project directory.

Validate explicit CLI flags before main/run injects a default config directory. Preserve direct update! callers and ordinary recovery. Check diagnostics and absence of state creation alongside the journal tests in update_test.clj:456-478,533-538.

## P1 (survived) Indexed NUL scan for large text

`10wh.md and src/cljgen/template.clj:241-253`

Repeated the supplied fast predicate with alternating AB and BA order. Median paired speedup was 25.63x and minimum was 22.80x. All 65536 two-byte arrays and the six supplied fixtures agreed. Both implementations retain strict UTF-8 decoding.

Keep public text? and boolean results for byte arrays. Preserve malformed, NUL and Unicode behavior (template_test.clj:70-72), copy bypass (template.clj:312) and three-way merge classification (update.clj:63). No native or whole-command speedup inferred.

## CI1 (disproved) Cancel superseded pull request runs

`ci-wins.md and .github/workflows/ci.yml`

The 307 seconds are the remainder of a 367-second check assuming cancellation after 60 seconds. The cited run was a master push. No measured overlapping PR pair or realized saving supports the change. Isolated savings are zero.

Leave CI unchanged. Makefile already builds the CLI before integration checks. The final nix build took zero reported seconds and no warm-cache comparison supports a separate win.

## API and Victim-Sleep Veto

Retain all 76 public Vars and their arglists in api-surface.before.txt.
The review authorizes no symbol removal or record migration. No sleep
calls appeared in src or test, including test/e2e-update.sh. There is no
wait to shorten or victim test to remove. Keep the preflight and recovery
assertions. No dead code, test purge or workflow change qualified.
