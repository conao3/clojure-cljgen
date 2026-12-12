.PHONY: check
check:
	nix fmt -- --ci
	cljstyle check
	clj-kondo --lint src test
	clojure -M:dev:test

.PHONY: test
test:
	clojure -M:dev:test

.PHONY: format
format:
	nix fmt

.PHONY: lock
lock:
	nix flake lock
	nix run .#deps-lock -- --deps-include deps.edn

.PHONY: build
build:
	nix build
