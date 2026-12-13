# AGENTS.md

`{{ pkg_name }}.el` is an Emacs Lisp package: {{ description }}.

## Layout

- `{{ pkg_name }}.el`: the package.
- `test/{{ pkg_name }}-tests.el`: tests written with cort. The test file does not provide a feature, as MELPA requires.
- `Keg`: package recipe and development dependencies for keg.
{% if vow %}
- `Makefile`: the deps (vow from GitHub), build, lint, test, version-check, and check targets.
- `flake.nix`: the development shell (Emacs, GNU Make, jq, keg, elsmith), `nix run` (Emacs with the package and vow loaded), and `nix fmt`.
{% else %}
- `Makefile`: the build, lint, test, version-check, and check targets.
- `flake.nix`: the development shell (Emacs, GNU Make, jq, keg, elsmith), `nix run` (Emacs with the package loaded), and `nix fmt`.
{% endif %}
- `.github/workflows/ci.yml`: runs `make lint test` on every Emacs version in the matrix, and `make version-check` and `nix build` with Nix.

## Verification

Run the checks inside the development shell:

```sh
nix develop --command make check
```

`make check` runs `keg lint`, the cort tests, and `make version-check`, which reports uses of functions and macros newer than the Emacs version in `Package-Requires` (elsmith). CI runs the same checks.

## Conventions

- Prefix every symbol with `{{ pkg_name }}-`.
- Keep the lower bound of `Package-Requires` in the CI matrix. The lower bound is the latest stable Emacs release at the time the package is created.
- When a workflow or a `uses:` line changes, run `gh actions-lock` and commit `.github/workflows/actions.lock` together with the workflow.
