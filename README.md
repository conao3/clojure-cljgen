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

### Commands

#### `list`

List all available template names:

```bash
cljgen list
```

#### `gen`

Generate files from a template:

```bash
cljgen gen --template <template-name> [options] [params]
```

**Options:**

| Option | Default | Description |
|--------|---------|-------------|
| `--template <template>` | (required) | Template name to generate |
| `-C, --change-dir <dir>` | Current directory | Base directory for generated output |

**Parameters:**

Pass template parameters using EDN syntax:

```bash
cljgen gen --template project/clojure '{:repo-name "cljgen"}'
```

Inside templates, each EDN key becomes a snake_case variable: `-` in the key name is replaced with `_`, at every level of nested maps. `{:repo-name "cljgen" :deps [{:artifact-id "a"}]}` gives `repo_name` and `deps[0].artifact_id`. Two keys that map to the same variable, such as `:repo-name` and `:repo_name`, are an error.

### Global Options

| Option | Default | Description |
|--------|---------|-------------|
| `-h, --help` | - | Show help information |
| `--config-dir <dir>` | `~/.config/cljgen` | Configuration directory path |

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
- `.cljgen.yml` marks the root of each template. Its `args` list names the EDN parameters the template expects, in their EDN (kebab-case) form

### Template Syntax

Templates are rendered with [Jinjava](https://github.com/HubSpot/jinjava), a Java implementation of [Jinja2](https://jinja.palletsprojects.com/en/stable/templates/). Both file contents and relative file paths are templates, so `src/{{repo_name|replace("-","_")}}/core.clj` with `{:repo-name "demo-cli"}` writes `src/demo_cli/core.clj`. The `.cljgen.yml` file is not copied.

cljgen configures Jinjava for generating code:

- Output is never HTML-escaped. `{{ s }}` with `a<b & "c"` writes `a<b & "c"`.
- Every top-level variable a template uses must be passed. An undefined variable, including one inside a larger expression such as `{{ name ~ '.core' }}`, stops generation with an error that names it, and no file is written. A `nil` value counts as undefined, and `is defined` and `default` also report the variable as undefined, so pass `false` or `""` for options that are off. Jinjava has no `none` literal; write `null` instead. A missing key of a nested map fails when it is output or tested directly (`{{ opts.name }}`, `{% if opts.name %}`), but not inside a larger expression such as `{{ opts.name|default('x') }}`.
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

From a checkout of cljgen, choose a fresh destination. The generator writes each rendered file directly and can overwrite existing files.

```bash
nix run . -- gen --config-dir sample --template project/clojure -C ./demo-cli '{:repo-name "demo-cli"}'
cd demo-cli
git init
git add .
nix develop --command make check
nix run .
```

The [Clojure template](sample/templates/project/clojure) uses JDK 25, Clojure CLI and Kaocha. The namespace `demo-cli.core` lives in `src/demo_cli/core.clj`. The test checks that the program prints `Hello, world!`. Both Nix and Clojure dependencies have lockfiles.

Run `make check` from the cljgen repository root to run the unit tests (`make test`), build the native CLI, generate a temporary project and run its checks.

## License

See LICENSE file for details.
