(ns cljgen.git
  "Run git: identify template sources, cache remote repositories, export a
  template directory at a commit and merge files."
  (:require
    [babashka.fs :as fs]
    [cljgen.paths :as paths]
    [clojure.string :as string])
  (:import
    (java.io
      IOException)
    (java.nio.charset
      StandardCharsets)
    (java.security
      MessageDigest)))


(set! *warn-on-reflection* true)


;; Processes

(defn run
  "Run `argv` with stdin closed and return `{:exit :out :err}`.
  `:out` is a byte array and `:err` a string.  Throws when the program
  cannot be started."
  [argv & {:keys [dir env]}]
  (let [pb (ProcessBuilder. ^java.util.List (mapv str argv))]
    (when dir (.directory pb (fs/file dir)))
    (let [penv (.environment pb)]
      (doseq [[k v] env] (.put penv (str k) (str v))))
    (let [^Process p (try
                       (.start pb)
                       (catch IOException e
                         (throw (ex-info (format "Cannot run %s: %s" (first argv) (ex-message e))
                                         {:argv argv}))))
          _ (.close (.getOutputStream p))
          err (future (slurp (.getErrorStream p)))
          out (with-open [in (.getInputStream p)] (.readAllBytes in))]
      {:exit (.waitFor p) :out out :err @err})))


(def ^:private git-env
  ;; Never ask for credentials or anything else on a terminal.
  {"GIT_TERMINAL_PROMPT" "0"})


(defn- git*
  [args & {:keys [env] :as opts}]
  (try
    (run (cons "git" args) (assoc opts :env (merge git-env env)))
    (catch clojure.lang.ExceptionInfo e
      (throw (ex-info "git is required for this operation but could not be run; is it on PATH?"
                      {:args args} e)))))


(defn git
  "Run git and return its trimmed stdout.  Throws with git's stderr on failure."
  [args & {:as opts}]
  (let [{:keys [exit out err]} (git* args opts)]
    (when-not (zero? exit)
      (throw (ex-info (format "git %s failed: %s" (string/join " " args) (string/trim err))
                      {:args args :exit exit})))
    (string/trim (String. ^bytes out StandardCharsets/UTF_8))))


(defn git-ok?
  "Run git and return true when it exits 0."
  [args & {:as opts}]
  (zero? (:exit (git* args opts))))


(defn- git-or-nil
  [args & {:as opts}]
  (let [{:keys [exit out]} (git* args opts)]
    (when (zero? exit)
      (string/trim (String. ^bytes out StandardCharsets/UTF_8)))))


(defn git-available?
  []
  (try
    (git-ok? ["--version"])
    (catch clojure.lang.ExceptionInfo _ false)))


;; Local checkouts

(defn local-source
  "Identify the git source of a local template directory.
  Returns `{:repo <toplevel> :path <dir in repo> :revision <sha>}` when the
  template is committed at HEAD and has no uncommitted or untracked changes,
  else `{:reason <why update will not be possible>}`."
  [template-dir]
  (let [dir (str (fs/real-path template-dir))
        git? (git-available?)
        top (when git? (git-or-nil ["-C" dir "rev-parse" "--show-toplevel"]))]
    (cond
      (not git?)
      {:reason "git was not found on PATH"}

      (nil? top)
      {:reason (str dir " is not in a git repository")}

      :else
      (let [path (str (fs/relativize top dir))
            sha (git-or-nil ["-C" top "rev-parse" "--verify" "-q" "HEAD^{commit}"])]
        (cond
          (nil? sha)
          {:reason (str top " has no commits")}

          (not (git-ok? ["-C" top "cat-file" "-e" (str sha ":" (when (seq path) (str path "/")) ".cljgen.yml")]))
          {:reason (str "the template " dir " is not committed")}

          (seq (git ["-C" top "status" "--porcelain" "--untracked-files=all" "--" (if (seq path) path ".")]))
          {:reason (str "the template " dir " has uncommitted changes")}

          :else
          {:repo top :path path :revision sha})))))


;; Repositories

(defn local-repo?
  "True when `repo` names a local directory rather than a URL."
  [repo]
  (and (not (re-find #"^[A-Za-z][A-Za-z0-9+.-]*://" repo))
       (fs/directory? repo)))


(defn default-cache-dir
  "$CLJGEN_CACHE_DIR, else $XDG_CACHE_HOME/cljgen, else ~/.cache/cljgen."
  ([] (default-cache-dir (System/getenv)))
  ([env]
   (or (paths/env-value env "CLJGEN_CACHE_DIR")
       (str (fs/path (or (paths/xdg-value env "XDG_CACHE_HOME")
                         (str (fs/path (or (paths/env-value env "HOME") (str (fs/home))) ".cache")))
                     "cljgen")))))


(defn- sha256-hex
  [^String s]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") (.getBytes s StandardCharsets/UTF_8))]
    (apply str (map #(format "%02x" (bit-and % 0xff)) digest))))


(defn- cache-path
  [cache-dir url]
  (let [base (-> url
                 (string/replace #"/+$" "")
                 (string/replace #"\.git$" "")
                 (string/split #"[/:]")
                 last
                 (string/replace #"[^A-Za-z0-9._-]" "_"))]
    (str (fs/path cache-dir "repos" (str base "-" (subs (sha256-hex url) 0 16))))))


(def ^:private remote-head-ref "refs/cljgen/remote-head")


(defn- fetch!
  [git-dir url & refspecs]
  (git (concat ["--git-dir" git-dir "fetch" "-q" "--prune" "--no-auto-gc" url] refspecs)))


(defn open-repo
  "Prepare `repo` (a local repository path or a git URL) for reading.
  A local repository is read in place.  A URL is fetched into a bare
  repository under `cache-dir`, which keeps every branch and tag so that old
  revisions stay available.  Returns `{:repo :git-dir :url?}`."
  [repo cache-dir]
  (if (local-repo? repo)
    (let [dir (str (fs/normalize (fs/absolutize repo)))
          git-dir (git-or-nil ["-C" dir "rev-parse" "--absolute-git-dir"])]
      (when-not git-dir
        (throw (ex-info (str repo " is not a git repository") {:repo repo})))
      {:repo dir :git-dir git-dir :url? false})
    (let [git-dir (cache-path cache-dir repo)]
      (when-not (fs/exists? git-dir)
        (fs/create-dirs (fs/parent git-dir))
        (git ["init" "-q" "--bare" git-dir]))
      (fetch! git-dir repo
              (str "+HEAD:" remote-head-ref)
              "+refs/heads/*:refs/heads/*"
              "+refs/tags/*:refs/tags/*")
      {:repo repo :git-dir git-dir :url? true})))


(defn resolve-rev
  "Return the commit SHA of `rev` in `repo` (from `open-repo`).
  `rev` nil means the latest commit: HEAD of a local repository, or the
  default branch of a URL.  An unknown SHA is fetched from the URL once."
  [{:keys [repo git-dir url?]} rev]
  (let [rev' (or rev (if url? remote-head-ref "HEAD"))
        lookup #(git-or-nil ["--git-dir" git-dir "rev-parse" "--verify" "-q" (str rev' "^{commit}")])]
    (or (lookup)
        (when (and url? rev (re-matches #"[0-9a-fA-F]{7,40}" rev))
          (try
            (fetch! git-dir repo rev)
            (git-or-nil ["--git-dir" git-dir "rev-parse" "--verify" "-q" "FETCH_HEAD^{commit}"])
            (catch clojure.lang.ExceptionInfo _ nil)))
        (throw (ex-info (format "Revision %s not found in %s" (or rev "HEAD") repo)
                        {:repo repo :rev rev})))))


(defn- tree-ish
  [sha path]
  (str sha ":" path))


(defn template-exists?
  "True when `path` holds a template (`.cljgen.yml`) at commit `sha`."
  [{:keys [git-dir]} sha path]
  (git-ok? ["--git-dir" git-dir "cat-file" "-e"
            (tree-ish sha (str (when (seq path) (str path "/")) ".cljgen.yml"))]))


(defn export!
  "Write the tree at `sha`:`path` into the empty directory `out-dir`,
  keeping executable bits, without touching the repository's index."
  [{:keys [repo git-dir] :as r} sha path out-dir]
  (when-not (template-exists? r sha path)
    (throw (ex-info (format "No template at %s in %s at revision %s"
                            (if (seq path) path ".") repo (subs sha 0 (min 12 (count sha))))
                    {:repo repo :path path :sha sha})))
  (let [tmp (fs/create-temp-dir {:prefix "cljgen-index"})
        env {"GIT_INDEX_FILE" (str (fs/path tmp "index"))}]
    (try
      (fs/create-dirs out-dir)
      (git ["--git-dir" git-dir "read-tree" (tree-ish sha path)] :env env)
      (git ["--git-dir" git-dir "--work-tree" (str out-dir) "checkout-index" "-a" "-f"] :env env)
      (finally
        (fs/delete-tree tmp)))))


(defn list-templates
  "Return the template names under `dir`/templates at commit `sha`."
  [{:keys [git-dir]} sha dir]
  (let [prefix (str (when (seq dir) (str dir "/")) "templates/")]
    (->> (string/split
           (git ["--git-dir" git-dir "ls-tree" "-r" "-z" "--name-only" sha "--" prefix])
           #"\u0000")
         (remove #{(str prefix ".cljgen.yml")})
         (filter #(string/ends-with? % "/.cljgen.yml"))
         (map #(subs % (count prefix) (- (count %) (count "/.cljgen.yml"))))
         set)))


;; Projects

(defn worktree-status
  "Return `git status --porcelain` for `dir`, or nil when `dir` is not in a
  git worktree."
  [dir]
  (when (and (git-available?)
             (= "true" (git-or-nil ["-C" (str dir) "rev-parse" "--is-inside-work-tree"])))
    (git ["-C" (str dir) "status" "--porcelain" "--untracked-files=all" "--" "."])))


;; Merging

(defn merge-file
  "Three-way merge with `git merge-file`.
  Returns `{:bytes <merged> :conflicts <count>}`; conflicts are left as
  standard markers labelled with `labels` (ours, base, theirs)."
  [^bytes ours ^bytes base ^bytes theirs [ours-label base-label theirs-label]]
  (let [dir (fs/create-temp-dir {:prefix "cljgen-merge"})
        write (fn [name ^bytes content]
                (let [f (str (fs/path dir name))]
                  (fs/write-bytes f content)
                  f))]
    (try
      (let [{:keys [exit out err]}
            (git* ["merge-file" "-p"
                   "-L" ours-label "-L" base-label "-L" theirs-label
                   (write "ours" ours) (write "base" base) (write "theirs" theirs)])]
        ;; The exit code is the number of conflicts (capped at 127); git
        ;; errors exit with 128 or more, or a negative value.
        (when-not (<= 0 exit 127)
          (throw (ex-info (str "git merge-file failed: " (string/trim err)) {:exit exit})))
        {:bytes out :conflicts exit})
      (finally
        (fs/delete-tree dir)))))
