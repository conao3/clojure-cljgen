# AGENTS.md

Use JDK 25 and Clojure CLI with `deps.edn`. Place application code in `src/`, development helpers in `dev/`, and Kaocha tests in `test/`.

When cljember is available, use `cljember code slice --symbols {{ repo_name }}.core/-main --output text` for navigation, `cljember repl eval-code --code '(+ 1 2)'` for JVM evaluation and `cljember test run-changed --output text` for quick feedback. If it selects zero tests, run `make test`. Keep the full checks below for final verification.

- Run `nix develop --command make check` for formatting, lint, and tests.
- Run `nix build` to verify the native package and `nix run .` to run it.
- Run `make lock` after changing Nix inputs or Clojure dependencies.
