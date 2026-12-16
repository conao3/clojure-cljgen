all:

.PHONY: check
check: test
	@set -eu; \
	mkdir -p .claude-dev/scratch; \
	tmp=$$(mktemp -d "$$PWD/.claude-dev/scratch/cljgen.XXXXXXXX"); \
	trap 'rm -rf "$$tmp"' EXIT; \
	export CLJGEN_STATE_DIR="$$tmp/state"; \
	cli=$$(nix build --no-link --print-out-paths .)/bin/cljgen; \
	mkdir -p "$$tmp/home/.config"; \
	ln -s "$$PWD/sample" "$$tmp/home/.config/cljgen"; \
	HOME="$$tmp/home" "$$cli" list | grep -Fx project/clojure; \
	"$$cli" list --config-dir sample | grep -Fx project/clojure; \
	"$$cli" list --config-dir sample | grep -Fx project/elisp; \
	"$$cli" inspect --config-dir sample --template project/clojure | grep -F ':name :repo-name'; \
	test/e2e-update.sh "$$cli"; \
	if "$$cli" gen --config-dir "$$tmp/empty" --template project/clojure -C "$$tmp/missing" '{}'; then exit 1; fi; \
	HOME="$$tmp/home" "$$cli" gen --template project/clojure -C "$$tmp/project" '{:repo-name "demo-cli"}'; \
	if "$$cli" gen --config-dir sample --template project/clojure -C "$$tmp/project" '{:repo-name "demo-cli"}'; then exit 1; fi; \
	(cd "$$tmp/project"; \
	 test -f src/demo_cli/core.clj; \
	 test -f test/demo_cli/core_test.clj; \
	 test ! -e .cljgen-answers.edn; \
	 HOME="$$tmp/home" "$$cli" answers | grep -F ':template "project/clojure"'; \
	 git init -q; \
	 git add -f .; \
	 nix develop --command make check); \
	for vow in false true; do \
	  dir="$$tmp/elisp-$$vow"; \
	  "$$cli" gen --config-dir sample --template project/elisp --skip-tasks -C "$$dir" \
	    "{:pkg-name \"cljgen-demo\" :description \"Demo package\" :vow $$vow}"; \
	  (cd "$$dir"; \
	   test -f cljgen-demo.el; \
	   test -f test/cljgen-demo-tests.el; \
	   test -f flake.lock; \
	   if [ "$$vow" = true ]; then grep -F '(vow "0.0.1")' cljgen-demo.el; \
	   elif grep -F vow cljgen-demo.el; then exit 1; fi; \
	   git init -q; \
	   git add -f .; \
	   nix develop --command make check; \
	   git diff --exit-code flake.lock; \
	   nix build --no-link); \
	done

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
