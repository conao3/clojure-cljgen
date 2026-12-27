<p align="center"><img src="docs/assets/banner.png" alt="cljgen: Generates project files from your own templates, with parameters in EDN" width="880"></p>
<p align="center"><strong>Generates project files from your own templates, with parameters in EDN</strong></p>
<p align="center"><a href="LICENSE"><img src="https://img.shields.io/github/license/conao3/clojure-cljgen" alt="License"></a> <a href="https://github.com/conao3/clojure-cljgen/stargazers"><img src="https://img.shields.io/github/stars/conao3/clojure-cljgen?style=flat" alt="GitHub stars"></a></p>
<p align="center"><a href="#quick-start">Quick Start</a> | <a href="#example">Example</a> | <a href="#capabilities">Capabilities</a> | <a href="#documentation">Documentation</a> | <a href="#license">License</a></p>

Interactive project scaffolds break down in CI pipelines and make it hard to propagate template updates into existing repositories. `cljgen` renders Jinjava templates non-interactively using parameters stored in EDN or YAML files. When a template changes later, it merges upstream updates back into generated projects using three-way Git merges.

## Quick Start

Run `cljgen` directly with Nix, or build a local binary from a checkout:

```bash
# Run directly with Nix
nix run github:conao3/clojure-cljgen -- list

# Or build locally
git clone https://github.com/conao3/clojure-cljgen.git
cd clojure-cljgen
nix build
./result/bin/cljgen list
```

## Example

Inspect a template, generate a project from an answers file, and preview an update:

```bash
cljgen inspect my-template
cljgen gen my-template ./my-app --dry-run
cljgen gen my-template ./my-app
cljgen update ./my-app --answers-from ./answers.edn
```

Sample EDN parameters file:

```edn
{:project/name "my-app"
 :project/author "conao3"
 :license "Apache-2.0"}
```

## Capabilities

- **Template discovery**: `list` enumerates available templates and `inspect` prints expected variables and metadata.
- **Non-interactive generation**: `gen` renders Jinjava templates with EDN or YAML parameters, supporting `--force`, `--dry-run`, and `--skip-tasks`.
- **Three-way updates**: `update` applies upstream template revisions via `git merge-file` with `--resume`, `--rollback`, `--allow-dirty`, and `--answers-from`.
- **Answer tracking**: `answers` inspects recorded generation parameters for reproducible re-runs.

## Documentation

Full template syntax, template source configuration, answers record formats, and update flags are documented in [docs/reference.md](docs/reference.md).

## License

Apache-2.0. See [LICENSE](LICENSE) for details. Copyright (c) conao3.
