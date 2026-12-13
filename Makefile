all:

.PHONY: check
check: test
	@set -eu; \
	mkdir -p .claude-dev/scratch; \
	tmp=$$(mktemp -d "$$PWD/.claude-dev/scratch/cljgen.XXXXXXXX"); \
	trap 'rm -rf "$$tmp"' EXIT; \
	cli=$$(nix build --no-link --print-out-paths .)/bin/cljgen; \
	mkdir -p "$$tmp/home/.config"; \
	ln -s "$$PWD/sample" "$$tmp/home/.config/cljgen"; \
	HOME="$$tmp/home" "$$cli" list | grep -Fx project/clojure; \
	"$$cli" list --config-dir sample | grep -Fx project/clojure; \
	if "$$cli" gen --config-dir "$$tmp/empty" --template project/clojure -C "$$tmp/missing" '{}'; then exit 1; fi; \
	HOME="$$tmp/home" "$$cli" gen --template project/clojure -C "$$tmp/project" '{:repo-name "demo-cli"}'; \
	cd "$$tmp/project"; \
	test -f src/demo_cli/core.clj; \
	test -f test/demo_cli/core_test.clj; \
	git init -q; \
	git add -f .; \
	nix develop --command make check

.PHONY: test
test:
	nix develop --command clojure -M:test

.PHONY: format
format:
	nix fmt -- flake.nix

.PHONY: build
build:
	nix build

.PHONY: lock
lock: deps-lock.json

deps-lock.json: deps.edn
	nix run github:jlesquembre/clj-nix#deps-lock -- --deps-include $<
