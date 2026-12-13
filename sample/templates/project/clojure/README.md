# {{ repo_name }}

Run the starter with `nix run .`. It prints `Hello, world!`.

## Development

If this project is inside an existing Git checkout, initialize its own repository with `git init`. Stage the generated files with `git add .` so Nix sees them.

- `nix develop --command make check` checks formatting, lints, and runs the Kaocha suite.
- `nix fmt` formats Nix and Clojure files.
- `nix build` builds the native executable. `nix build .#jar` builds the JVM package.
- `make lock` creates or refreshes the lockfiles after changes to flake inputs or Clojure dependencies. Include both lockfiles when committing those changes.
- For optional pre-commit checks, call `sh .githooks/pre-commit` from your existing hook. If you have no hooks configured, run `chmod +x .githooks/pre-commit` and `git config core.hooksPath .githooks` in this repository.
