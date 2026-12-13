## Makefile

PACKAGE_NAME := {{ pkg_name }}
EMACS ?= emacs
ELSMITH ?= elsmith
SRCS := $(filter-out %-autoloads.el,$(wildcard *.el))
{% if vow %}
VOW_URL := https://github.com/conao3/vow.el
{% endif %}

.PHONY: all
all: help

.PHONY: help
help:
	$(info )
	$(info Commands)
	$(info ========)
	$(info   - make               # Show this help)
{% if vow %}
	$(info   - make deps          # Install vow from GitHub into .keg)
{% endif %}
	$(info   - make build         # Compile Elisp files)
	$(info   - make lint          # Lint Elisp files)
	$(info   - make test          # Compile Elisp files and run the tests)
	$(info   - make version-check # Check uses of functions newer than the minimum Emacs)
	$(info   - make check         # Run lint, test and version-check)
	$(info   - make clean         # Clean compiled files)
	$(info )
{% if vow %}

.PHONY: deps
deps:
	$(EMACS) -Q --batch --eval "(progn (setq user-emacs-directory (expand-file-name (format \".keg/%s/\" emacs-version)) package-user-dir (expand-file-name \"elpa\" user-emacs-directory)) (make-directory user-emacs-directory t) (package-initialize) (unless (package-installed-p (quote vow)) (package-vc-install \"$(VOW_URL)\")))"

.PHONY: build
build: deps
	keg build

.PHONY: lint
lint: deps
	keg lint
{% else %}

.PHONY: build
build:
	keg build

.PHONY: lint
lint:
	keg lint
{% endif %}

.PHONY: test
test: build
	keg exec $(EMACS) --batch -L . -l test/$(PACKAGE_NAME)-tests.el -f cort-test-run

.PHONY: version-check
version-check:
	@status=0; for f in $(SRCS); do \
	  json=$$($(ELSMITH) check check-file --file "$$f" --output json) || exit 1; \
	  out=$$(printf '%s' "$$json" | jq -r '.Diagnostics[] | select(.Code == "emacs-version-requirement") | "\(.Line + 1):\(.Character + 1): \(.Message)"') || exit 1; \
	  if [ -n "$$out" ]; then printf '%s\n' "$$out" | sed "s|^|$$f:|"; status=1; fi; \
	done; exit $$status

.PHONY: check
check: lint test version-check

.PHONY: clean
clean:
	keg clean
