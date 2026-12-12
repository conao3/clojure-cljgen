all:

.PHONY: check
check:
	@set -eu; \
	mkdir -p .claude-dev/scratch; \
	project=$$(mktemp -d "$$PWD/.claude-dev/scratch/cljgen.XXXXXXXX"); \
	trap 'rm -rf "$$project"' EXIT; \
	nix run . -- gen --config-dir sample --template project/clojure -C "$$project" '{:repo-name "demo-cli"}'; \
	cd "$$project"; \
	test -f src/demo_cli/core.clj; \
	test -f test/demo_cli/core_test.clj; \
	git init -q; \
	git add -f .; \
	nix develop --command make check

.PHONY: format
format:
	nix fmt

.PHONY: build
build:
	nix build

.PHONY: lock
lock: deps-lock.json

deps-lock.json: deps.edn
	nix run github:jlesquembre/clj-nix#deps-lock -- --deps-include $<
