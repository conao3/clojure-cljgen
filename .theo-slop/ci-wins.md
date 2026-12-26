# CI execution time

The only root workflow is .github/workflows/ci.yml. The successful
[base run](https://github.com/conao3/clojure-cljgen/actions/runs/51913252954)
took 373 execution seconds from job setup through cleanup (07:06:46 to
07:12:59 UTC). GitHub's jobs API reports 3 s installing Nix, 367 s in
make check and 0 s in the final nix build. Queue time is excluded.

## One conditional win

Group pull_request runs by workflow and PR number and cancel in-progress
runs on newer commits. Keep master pushes independent. On this execution
profile, superseding a run 60 s into make check would avoid up to 307 s
of remaining check work (367 - 60), less cancellation latency. An
isolated run saves 0 s. This models one overlap using the measured master
run. No overlap frequency or realized saving is assumed.

## Other checks

- Makefile already builds the default package with --no-link to obtain
  the CLI. The final build reuses that store result. Removing it saves
  0 s at recorded resolution. Generated projects have distinct builds.
- No explicit cross-run Nix store cache. The 367 s combines dependency
  setup, compilation and tests. No cache savings credited without a
  warm comparison including restore cost.
- No --max-jobs 1 restriction. No explicit timeout-minutes. A job limit
  can bound hangs but saves 0 s on this successful run.
- No action or workflow edits. No actions.lock refresh needed.
