#!/usr/bin/env bash
# End-to-end test of `cljgen gen` and `cljgen update` with the CLI in $1
# (for example the native binary): a template repository with two commits,
# a project generated from the first, local edits, and an update to the second.
set -euo pipefail

cli=$(realpath "$1")
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
export GIT_AUTHOR_NAME=cljgen-test GIT_AUTHOR_EMAIL=test@example.com
export GIT_COMMITTER_NAME=cljgen-test GIT_COMMITTER_EMAIL=test@example.com
export CLJGEN_CACHE_DIR="$tmp/cache"

fail() {
  echo "e2e-update: FAIL: $*" >&2
  exit 1
}

expect_file() {
  [ "$(cat "$1")" = "$2" ] || fail "$1: expected $(printf %q "$2"), got $(printf %q "$(cat "$1")")"
}

repo="$tmp/template-repo"
t="$repo/templates/proj"
mkdir -p "$t/src"
git init -q -b main "$repo"

cat > "$t/.cljgen.yml" <<'EOF'
args:
  - name
tasks:
  - [sh, -c, 'printf "%s" "$1" > task.txt', sh, '{{ name }} {{ cljgen.year }}']
EOF
printf '# {{ name }}\n\nintro\n\n## Usage\n\nusage\n' > "$t/README.md"
printf 'all:\n\techo {{ name }}\n' > "$t/Makefile"
printf 'value = 1\n' > "$t/conflict.txt"
printf 'remove me\n' > "$t/obsolete.txt"
printf 'remove me too\n' > "$t/obsolete-edited.txt"
printf 'hello {{ name }}\n' > "$t/src/{{ name }}.txt"
printf '\x89PNG\0\x01{{ name }}' > "$t/logo.png"
git -C "$repo" add -A
git -C "$repo" commit -q -m v1
v1=$(git -C "$repo" rev-parse HEAD)

cat > "$t/.cljgen.yml" <<'EOF'
args:
  - name
  - name: license
    default: MIT
EOF
printf '# {{ name }}\n\nintro\n\n## Usage\n\nusage\n\n## License\n\n{{ license }}\n' > "$t/README.md"
printf 'all:\n\techo {{ name }}\n\ncheck:\n\ttrue\n' > "$t/Makefile"
printf 'value = 2\n' > "$t/conflict.txt"
rm "$t/obsolete.txt" "$t/obsolete-edited.txt"
printf 'new {{ name }}\n' > "$t/new.txt"
git -C "$repo" add -A
git -C "$repo" commit -q -m v2
v2=$(git -C "$repo" rev-parse HEAD)

# Generate from v1 through a git URL (fetched into the cache).
project="$tmp/project"
"$cli" gen --repo "file://$repo" --rev "$v1" --template proj -C "$project" '{:name "demo"}' > /dev/null
expect_file "$project/task.txt" "demo $(date +%Y)"
cmp -s <(printf '\x89PNG\0\x01{{ name }}') "$project/logo.png" || fail "logo.png was not copied byte for byte"
grep -Fq ":revision \"$v1\"" "$project/.cljgen-answers.edn" || fail "answers file does not record v1"

cd "$project"
rm task.txt
git init -q -b main
git add -A
git commit -q -m generate
printf '# demo\n\nintro\nLocal note.\n\n## Usage\n\nusage\n' > README.md
printf 'value = 3\n' > conflict.txt
printf 'remove me too\nlocal\n' > obsolete-edited.txt
git commit -q -am "local edits"

# A dirty worktree is refused.
echo dirty >> Makefile
if "$cli" update 2> "$tmp/err"; then fail "update ran on a dirty worktree"; fi
grep -q "uncommitted changes" "$tmp/err" || { cat "$tmp/err" >&2; fail "no dirty worktree message"; }
git checkout -q -- .

# Update to v2: merged, with one conflict.
if "$cli" update > "$tmp/out" 2> "$tmp/err"; then fail "update with a conflict exited 0"; fi
grep -Fq "conflict.txt" "$tmp/err" || fail "conflicted file not listed"
expect_file README.md "$(printf '# demo\n\nintro\nLocal note.\n\n## Usage\n\nusage\n\n## License\n\nMIT')"
expect_file Makefile "$(printf 'all:\n\techo demo\n\ncheck:\n\ttrue')"
expect_file new.txt "new demo"
grep -q '^<<<<<<< local$' conflict.txt || fail "no conflict markers"
grep -q '^>>>>>>> template ' conflict.txt || fail "no conflict markers"
[ ! -e obsolete.txt ] || fail "unchanged file deleted by the template was kept"
expect_file obsolete-edited.txt "$(printf 'remove me too\nlocal')"
grep -Fq ":revision \"$v2\"" .cljgen-answers.edn || fail "answers file does not record v2"
grep -Fq ':license "MIT"' .cljgen-answers.edn || fail "answers file does not record the new default"

# Resolve, commit: a second update changes nothing.
printf 'value = 3\n' > conflict.txt
git add -A
git commit -q -m "update to v2"
"$cli" update > /dev/null 2>&1 || fail "second update failed"
[ -z "$(git status --porcelain)" ] || fail "second update changed files"

# A parameter change renames paths.
"$cli" update '{:name "renamed"}' > /dev/null 2>&1 || fail "update with a new parameter failed"
expect_file src/renamed.txt "hello renamed"
[ ! -e src/demo.txt ] || fail "old path kept after rename"

# A template in a local checkout records the checkout; one without git cannot be updated.
"$cli" gen --config-dir "$repo" --template proj -C "$tmp/local" '{:name "x"}' > /dev/null
grep -Fq ":repo \"$(realpath "$repo")\"" "$tmp/local/.cljgen-answers.edn" || fail "local checkout not recorded"
cp -r "$repo/templates" "$tmp/plain"
mkdir "$tmp/plain-config" && mv "$tmp/plain" "$tmp/plain-config/templates"
"$cli" gen --config-dir "$tmp/plain-config" --template proj -C "$tmp/plain-project" '{:name "x"}' > /dev/null 2>&1
if "$cli" update -C "$tmp/plain-project" 2> "$tmp/err"; then fail "update of a non-git template succeeded"; fi
grep -q "cannot be updated" "$tmp/err" || fail "no message for a non-git template"

echo "e2e-update: ok"
