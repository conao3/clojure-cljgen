<p align="center"><img src="docs/assets/banner.png" alt="cljgen: Generates project files from your own templates, with parameters in EDN" width="880"></p>

<p align="center"><strong>Generates project files from your own templates, with parameters in EDN</strong></p>

<p align="center"><a href="LICENSE"><img src="https://img.shields.io/github/license/conao3/clojure-cljgen" alt="License"></a> <a href="https://github.com/conao3/clojure-cljgen/stargazers"><img src="https://img.shields.io/github/stars/conao3/clojure-cljgen?style=flat" alt="GitHub stars"></a></p>

<p align="center"><a href="#installation">Installation</a> | <a href="#usage">Usage</a> | <a href="#license">License</a></p>

<h1>cljgen</h1>

A flexible template generator for Clojure projects and files.

## Overview

cljgen is a command-line tool that generates project scaffolding and files from customizable templates. It supports parameterized templates with EDN-style configuration, making it easy to create consistent project structures.

## Installation

With Nix and flakes enabled, run `nix run github:conao3/clojure-cljgen -- list` to list your installed templates. In a checkout, build the native CLI with `nix build` and run `./result/bin/cljgen`.

## Usage

Every command is non-interactive. Results go to stdout, one line per file or command (`write README.md`, `run git init`, `update Makefile`, `conflict src/a.clj: ...`). Warnings and errors go to stderr as `cljgen: ...`. The exit code is 0 on success and 1 on an error or an update conflict.

`git` must be on `PATH` to generate from a git repository and to update. Generating from a plain directory does not need it.

### Commands

#### `list`

List the template names, one per line:

```bash
cljgen list                                  # ~/.config/cljgen/templates
cljgen list --config-dir sample              # ./sample/templates
cljgen list --repo https://github.com/conao3/clojure-cljgen --config-dir sample
```

#### `inspect`

Print one EDN map containing a template's `:args`, `:copy` patterns, and `:tasks`:

```bash
cljgen inspect --config-dir sample --template project/clojure
cljgen inspect --repo /path/to/templates --rev v2 --template project/clojure
```

Each item in `:args` has a normalized keyword `:name`; an item with no `:default` is required. Defaults and tasks are shown as declared, without parameter substitution. The command uses the same source selection as `gen`, but it doesn't render template files, run tasks, or write an answers record. A remote `--repo` can still update the template cache.

#### `gen`

Generate files from a template:

```bash
cljgen gen --template <name> [source options] [-C <dir>] [--answers-file <path>] [--force] [--dry-run] [--skip-tasks] ['<EDN map>']
cljgen gen --template project/clojure -C demo-cli '{:repo-name "demo-cli"}'
```

`gen` renders every file in memory first. It writes nothing if rendering or path validation fails, or if a file, its directory or the answers record is not writable. Existing regular files are listed and left alone unless you pass `--force`. `--force` replaces the contents and the executable bits. Even with `--force`, output paths cannot use symbolic links below the selected output directory, replace directories, or overlap the answers record. `--dry-run` prints the `write` and `run` lines and changes nothing; it does not check write permissions. After writing, `gen` saves an [answers record](#answers-records) in the state directory (never in the output directory) and runs the template's [tasks](#tasks) in the output directory; `--skip-tasks` skips them. A dry run saves no record.

If provided, template parameters must be exactly one EDN map. Inside templates, each EDN key becomes a snake_case variable: `-` in the key name is replaced with `_`, at every level of nested maps. `{:repo-name "cljgen" :deps [{:artifact-id "a"}]}` gives `repo_name` and `deps[0].artifact_id`. `:repo-name` and `:repo_name` name the same parameter, so passing both is an error. A top-level key must be a name that EDN reads back as a keyword, so `"foo bar"` is an error.

#### `update`

Merge the changes of a template into a project generated from it, like `copier update`:

```bash
cd demo-cli
cljgen update                          # to the latest commit of the template's default branch
cljgen update --rev v2                 # to a branch, tag or commit
cljgen update '{:license "Apache-2.0"}'  # change or add parameters
cljgen update --template project/clojure  # when several templates were generated here
```

`update` reads the [answers record](#answers-records) of the project directory and renders the template twice: once at the recorded revision with the recorded answers (base), and once at the target revision with the recorded answers plus the parameters given on the command line (theirs). A parameter the new revision declares that has no recorded answer takes its default, or `update` fails and names it. `update` then merges each file three ways into the project (ours):

| Case | Result |
|------|--------|
| Changed only in the template | The template version is written |
| Changed only locally | The local version is kept |
| Changed on both sides | `git merge-file` merges it; overlapping changes get conflict markers (`<<<<<<< local`, `>>>>>>> template <sha>`, in diff3 style if git's `merge.conflictStyle` says so) |
| Binary file changed on both sides | The local version is kept and reported as a conflict |
| Added by the template | Written; if a different file already exists there, it is merged as a conflict |
| Removed by the template | Deleted if unchanged locally; otherwise kept and reported as `keep` |
| Deleted locally, changed in the template | The template version is written and reported as a conflict |
| Output path changed (for example by a parameter that appears in a path) | The merged file moves to the new path, also when another file moves away from it or is deleted in the same update. If a different file stays there, both are left unchanged and reported as a conflict |

Files are matched by their path in the template, so a parameter change that renames `src/{{ name }}.clj` moves the file and keeps its local edits.

The record stores every answer, including the defaults resolved at generation time. A later change to a default in `.cljgen.yml`, or a default computed from another parameter (`package-name` from `repo-name`), does not change the project on update; pass the new value explicitly, for example `cljgen update '{:repo-name "new" :package-name "new"}'`.

`update` refuses to run when the project has uncommitted or untracked changes, or is not in a git worktree, so the result can be reviewed with `git diff` and undone. `--allow-dirty` skips this check, but both update and dry run still reject symbolic links and file/directory conflicts on paths used by the template. `update` changes nothing if a file to write or delete, or the record, is not writable. `--dry-run` prints the planned changes, exits 1 if there would be conflicts, and changes nothing.

Before rendering, `update` reports required arguments missing from the saved answers, saved keys absent from the target arguments, and differences between saved value types and target default types. These diagnostics also appear with `--dry-run` and when supplying overrides. Arguments without defaults have no inferred type. Saved values, including undeclared parameters, are retained without coercion. Supply a parameter map to answer new questions or change types.

After merging, `update` saves the new revision and answers in the record, also when there are conflicts: resolve the markers, then commit. Running `update` again from the old revision would redo the merge and conflict again on the hunks already resolved. When there are conflicts, `update` lists the files on stderr and exits 1.

The record is outside the project, so undoing an update with git (`git checkout -- .`, `git reset`) does not restore the old revision in the record, and the next `update` changes nothing. To redo the update, set `:revision` back to the old commit in the record file (`cljgen answers` prints its path).

#### Recovering an interrupted update

Run `cljgen update -C DIR --resume` to finish the staged merge or `cljgen update -C DIR --rollback` to restore the previous files and answers. Use the same state directory and project location. Recovery needs neither the template repository nor the original options, even with a custom answers file. A resumed merge with conflicts exits 1.

Before changing project files, cljgen stages the old and new contents and permissions in a private journal under `$CLJGEN_STATE_DIR/updates` (or the default state directory). It replaces each file atomically and writes the answers last. An interruption can leave a mix of complete old and new files. Normal updates stop while a journal is pending. Recovery checks each file against both versions and refuses to overwrite unrelated edits. Save such edits separately and restore a matching version before retrying recovery. The journal is removed when the merge or rollback completes.

Tasks run outside the transaction. Recovery never runs them.

Tasks do not run on update by default, because they usually create files once (a banner, a lockfile) and later runs would overwrite the local versions. `--run-tasks` runs the new revision's tasks after merging.

#### `answers`

Print the answers records of a directory, each preceded by its path as an EDN comment, or the paths of every record:

```bash
cljgen answers                         # records of the current directory
cljgen answers -C ~/ghq/github.com/conao3/foo.el --template project/elisp
cljgen answers --all                   # every record path, one per line
```

### Options

| Option | Default | Description |
|--------|---------|-------------|
| `--template <name>` | (required for `gen`) | Template name, as printed by `list`. Also required for `inspect`. With `update` and `answers`, the record to use when several templates were generated into the directory |
| `--config-dir <dir>` | `~/.config/cljgen` | Directory that contains `templates/`. With `--repo`, a path inside the repository (default: its root) |
| `--repo <url-or-path>` | - | Git repository to read templates from. With `update`, replaces the recorded repository (for example after it moved) |
| `--rev <rev>` | Latest commit of the default branch | Branch, tag or commit of `--repo` (`gen`, `list`, `inspect`) or the target revision (`update`) |
| `-C, --change-dir <dir>` | `.` | Output directory (`gen`) or project directory (`update`, `answers`) |
| `--answers-file <path>` | - | `gen`, `update`: read and write the answers record in this file (relative to the current directory) instead of the state directory. `gen` refuses to overwrite it without `--force` |
| `--answers-from <path>` | - | `update`: read the answers record from this file and save the updated record for the project directory, for example after the project [moved](#moved-or-renamed-projects) |
| `--all` | - | `answers`: print the path of every record |
| `--force` | - | `gen`: overwrite existing files |
| `--dry-run` | - | Print what would be written or run; change nothing |
| `--skip-tasks` | - | `gen`: do not run tasks |
| `--run-tasks` | - | `update`: run tasks after merging |
| `--resume`, `--rollback` | - | Finish or undo an interrupted update. Use one with `update` and optionally `-C DIR` |
| `--allow-dirty` | - | `update`: run with uncommitted changes or outside git |
| `-h, --help` | - | Show help |

### Template Sources

`update` needs the exact template revision a project was generated from, so `gen` records where the template came from:

- **`--repo <url>`**: a git URL (`https://...`, `git@...`, `file://...`). cljgen fetches every branch and tag into a bare repository under `$CLJGEN_CACHE_DIR`, else `$XDG_CACHE_HOME/cljgen`, else `~/.cache/cljgen` (empty variables and a relative `$XDG_CACHE_HOME` are ignored), and renders the template from the commit. The URL is recorded.
- **`--repo <path>`**: a local git repository, read in place. Its `HEAD` is the latest revision. The absolute path is recorded.
- **`--config-dir <dir>`** (or the default `~/.config/cljgen`): if the template directory is committed in a git checkout and has no uncommitted or untracked changes, cljgen renders its `HEAD` commit and records the checkout and commit. Otherwise, for example for a copy installed into `~/.config/cljgen` by Home Manager (no `.git`) or a template with uncommitted edits, cljgen renders the directory as it is and records why the project cannot be updated. `update` then fails with that reason. To keep a project updatable, generate it from a git source:

```bash
cljgen gen --repo https://github.com/conao3/clojure-cljgen --config-dir sample \
  --template project/clojure -C demo-cli '{:repo-name "demo-cli"}'
```

### Answers Records

`gen` saves the template source and the answers in an answers record, and `update` reads it. Records live in the state directory, never in the generated directory: `$CLJGEN_STATE_DIR`, else `$XDG_STATE_HOME/cljgen`, else `~/.local/state/cljgen`. Empty variables and a relative `$XDG_STATE_HOME` are ignored.

Each record is one file per generated directory and template. The directory is canonicalized (symbolic links resolved). Inside `$HOME` it is keyed by its path relative to `$HOME`, so records can be copied between hosts with the same layout; elsewhere by its absolute path:

| Directory | Template | Record |
|-----------|----------|--------|
| `~/ghq/github.com/conao3/foo.el` | `project/elisp` | `<state>/answers/home/ghq/github.com/conao3/foo.el/project%2Felisp.edn` |
| `/srv/demo` | `file/readme` | `<state>/answers/abs/srv/demo/file%2Freadme.edn` |

`/` in a template name is written `%2F` (and `%` is written `%25`). Several templates generated into one directory get one record each; `update` and `answers` then need `--template` to choose one. Generating a template into a directory again replaces its record.

If a project directory such as `~/p/demo.edn` would collide with the record for template `demo` in `~/p`, the existing record stays in place. The new record goes under `<state>/answers/overflow/`. Run `cljgen answers --all` to see the exact paths.

```clojure
;; Written by cljgen; `cljgen update` reads it to merge template changes.
{:template "project/clojure"
 :repo "https://github.com/conao3/clojure-cljgen"
 :path "sample/templates/project/clojure"
 :revision "c4b7e40f24c79f8f803cb980d69148960dd3796b"
 :builtins {:year 2026, :date "2026-12-12"}
 :answers
 {:repo-name "demo-cli"}}
```

| Key | Meaning |
|-----|---------|
| `:template` | Template name given to `gen` |
| `:repo` | Git URL or local repository path; `nil` when the template was not a clean git checkout |
| `:path` | Template directory inside the repository (or the absolute directory when `:repo` is `nil`) |
| `:revision` | Full commit SHA the files were rendered from |
| `:not-updatable` | Why `update` is not possible, when `:repo` is `nil` |
| `:builtins` | [Built-in variables](#built-in-variables) at generation time; `update` reuses them |
| `:answers` | Every parameter used, including defaults, as EDN |

`--answers-file <path>` keeps the record of `gen` and `update` in a file of your choice instead.

If `update` finds no record for the directory, it fails and prints the record directory it looked in. A `.cljgen-answers.edn` in the project, written by older cljgen versions, is not read; the error names it so it can be imported with `--answers-from`, after which the file can be deleted. A `.cljgen-answers.edn` at the root of a template is not a template file.

#### Moved or Renamed Projects

A record is keyed by the directory the project was generated into. After moving or renaming the project, `update` finds no record. Find the old record with `cljgen answers --all` and pass it once:

```bash
cd ~/ghq/github.com/conao3/new-name
cljgen update --answers-from ~/.local/state/cljgen/answers/home/ghq/github.com/conao3/old-name/project%2Fclojure.edn
```

`update` saves the updated record for the new directory; later runs need no option. The old record is left in place and can be deleted.

## Configuration

### Directory Structure

The configuration directory follows this structure:

```
<config-dir>/
└── templates/
    └── <path/to/template>/
        └── <template-name>/
            ├── .cljgen.yml
            └── ... (template files)
```

**Key points:**

- The `templates` folder is required
- Nested directories are supported and become part of the template name
- `.cljgen.yml` marks the root of each template and is not copied

### `.cljgen.yml`

```yaml
args:
  - repo-name                      # required
  - name: description
    default: ""
    description: One-line description of the project
  - name: package-name
    default: "{{ repo_name|replace('emacs-', '') }}"
  - name: ci
    default: true
copy:
  - docs/assets/**
tasks:
  - git init -q
  - [placeholder-banner, --repo, "conao3/{{ repo_name }}", --name, "{{ repo_name }}",
     --tagline, "{{ description }}", --out, docs/assets/banner.png]
```

| Key | Description |
|-----|-------------|
| `args` | The parameters, in their EDN (kebab-case) form. A plain name is required. A map has `name`, an optional `default` and an optional `description`. A missing parameter without a default stops `gen` with its name and description. A string default is a template that can use the parameters before it and the built-in variables; other defaults (numbers, booleans, lists, maps) are used as they are. An unquoted YAML date such as `2026-01-02` is an ISO 8601 string. Parameters given but not declared produce a warning |
| `copy` | Glob patterns, relative to the template directory, of files to copy without rendering (their paths are still rendered). `*` does not cross `/`; `**` does |
| `tasks` | Commands to run in the generated directory after `gen` writes the files, in order. A string is rendered and run with `sh -c`. A list is rendered element by element and run without a shell, so values with spaces or quotes need no quoting. Each task is printed as `run <command>` before it runs, with no stdin. If a task fails, `gen` exits 1 and reports the task’s exit code and command; files already written stay |

Unknown keys, duplicate YAML keys, and duplicate argument names (including aliases such as `repo-name` and `repo_name`) are errors.

### Template Files

- **Text and binary files**: a file is rendered only if it is valid UTF-8 and contains no NUL byte. Any other file, such as `docs/assets/banner.png`, is copied byte for byte. Use `copy` for text files that should not be rendered.
- **Paths**: relative paths are templates too, so `src/{{repo_name|replace("-","_")}}/core.clj` with `{:repo-name "demo-cli"}` writes `src/demo_cli/core.clj`. If a path renders to an empty string or has an empty segment, the file is skipped: `{% if ci %}.github{% endif %}/workflows/ci.yml` is only written when `ci` is true. Paths with `.`, `..`, or `.git` segments are errors. Rendered files cannot share a path or use another file as a directory.
- **Executable bits** are kept.
- **Symbolic links** inside templates are not supported. Select the real template directory with `--config-dir` if needed.
- **Trust**: only run tasks from templates you trust. Use `inspect` to read task definitions, and `--skip-tasks` to generate without running them.

### Built-in Variables

| Variable | Value |
|----------|-------|
| `cljgen.year` | Current year, for example `2026` (license headers) |
| `cljgen.date` | Current date, ISO 8601 (`2026-12-12`) |

They are kept in the answers record at generation time, and `update` renders both revisions with the recorded values, so a copyright year does not change on update. `cljgen` is therefore not a valid parameter name.

### Template Syntax

Templates are rendered with [Jinjava](https://github.com/HubSpot/jinjava), a Java implementation of [Jinja2](https://jinja.palletsprojects.com/en/stable/templates/).

cljgen configures Jinjava for generating code:

- Output is never HTML-escaped. `{{ s }}` with `a<b & "c"` writes `a<b & "c"`.
- Every top-level variable a template uses must be passed or have a default in `.cljgen.yml`. An undefined variable, including one inside a larger expression such as `{{ name ~ '.core' }}`, stops generation with an error that names it, and no file is written. A `nil` value counts as undefined, and `is defined` and `default` also report the variable as undefined, so pass `false` or `""` for options that are off. Jinjava has no `none` literal; write `null` instead. A missing key of a nested map fails when it is output or tested directly (`{{ opts.name }}`, `{% if opts.name %}`), but not inside a larger expression such as `{{ opts.name|default('x') }}`.
- An unclosed `{{`, `{%` or `{#` and an end tag without a start tag stop generation with an error. Shell code such as `${#array[@]}` contains `{#`, so write it in a `{% raw %}` block or a string literal, or list the file in `copy`.
- `trim_blocks` and `lstrip_blocks` are on, so `{% ... %}` tags on their own lines leave no blank lines or indentation behind. Jinjava's `lstrip_blocks` also removes spaces and tabs just before a tag in the middle of a line: `a {% if x %}b{% endif %}` renders `ab`. Put block tags on their own lines, or write the space as `{{ ' ' }}`.
- `{%-`, `-%}`, `{{-`, `-}}`, `{#-` and `-#}` remove the whitespace next to a tag as in Jinja2.
- The final newline of a file is kept.
- Output is not rendered again, so a value or a string literal that contains `{{` is written as is.

To write `{{` literally, for example in GitHub Actions workflows, use `{% raw %}` blocks with the tags on their own lines, or a string literal inside one line:

```yaml
{% raw %}
      - run: echo ${{ matrix.version }}
{% endraw %}
      - run: echo {{ '${{ matrix.version }}' }}
```

## Examples

### Simple File Template

A single-file README template:

```
sample/templates/file/readme/
├── .cljgen.yml
└── README.md
```

### Basic Project Template

A C project with standard structure:

```
sample/templates/project/c/
├── .cljgen.yml
├── Makefile
└── src/
    └── main.c
```

### Generate a Clojure CLI

From a checkout of cljgen, choose a fresh destination (`gen` refuses to overwrite existing files without `--force`):

```bash
nix run . -- gen --config-dir sample --template project/clojure -C ./demo-cli '{:repo-name "demo-cli"}'
cd demo-cli
git init
git add .
nix develop --command make check
nix run .
```

Commit the project. When the template changes later, run `cljgen update` in `demo-cli`.

The [Clojure template](sample/templates/project/clojure) uses JDK 25, Clojure CLI and Kaocha. The namespace `demo-cli.core` lives in `src/demo_cli/core.clj`. The test checks that the program prints `Hello, world!`. Both Nix and Clojure dependencies have lockfiles.

### Generate an Emacs Lisp Package

The [Emacs Lisp template](sample/templates/project/elisp) writes the package files directly into the `-C` directory, which is the repository `conao3/<pkg-name>.el`:

```bash
cljgen gen --repo https://github.com/conao3/clojure-cljgen --config-dir sample \
  --template project/elisp -C ~/ghq/github.com/conao3/foo.el \
  '{:pkg-name "foo" :description "Do foo in Emacs"}'
cd ~/ghq/github.com/conao3/foo.el
git init
git add .
nix develop --command make check
```

| Parameter | Default | Description |
|-----------|---------|-------------|
| `:pkg-name` | (required) | Package name without `.el`; the files are `foo.el` and `test/foo-tests.el` |
| `:description` | (required) | One-line description without a final period, used in the package header, README, flake and banner |
| `:vow` | `false` | Depend on [vow](https://github.com/conao3/vow.el): adds `(vow "0.0.1")` to `Package-Requires`, a `make deps` target that installs vow into keg's `.keg/<emacs-version>/elpa`, the vow flake input, and an install note in the README. Raises the minimum Emacs to 31.1 |
| `:emacs-min` | `"31.1"` | Minimum Emacs in `Package-Requires`, the README badge and the CI matrix (a string) |

The package has a cort test, a `Keg` file, GPL-3.0 `LICENSE`, `README.org`, `AGENTS.md` and a Nix flake with its lockfile. Its development shell has Emacs 31, GNU Make, jq, [keg](https://github.com/conao3/keg.el) and [elsmith](https://github.com/conao3/rust-elsmith). `make check` runs `keg lint`, the cort tests and `make version-check`, which fails on uses of functions newer than the minimum Emacs. `nix run .` starts `emacs -Q` with the package loaded. CI runs `make lint test` on the minimum Emacs, the latest release of each newer major version and the snapshot, and `make version-check` and `nix build` in a Nix job.

The task runs `placeholder-banner` to write `docs/assets/banner.png`, so it must be on `PATH`; pass `--skip-tasks` otherwise.

### Checks of cljgen

Run `make check` from the cljgen repository root to run the unit tests (`make test`), build the native CLI, run the end-to-end update test (`test/e2e-update.sh`) with it, generate temporary projects from the Clojure template and the Emacs Lisp template (with `:vow` false and true) and run their checks.

## License

See LICENSE file for details.
