(ns cljgen.main
  (:gen-class)
  (:require
    [babashka.cli :as cli]
    [babashka.fs :as fs]
    [cljgen.gen :as gen]
    [cljgen.git :as git]
    [cljgen.paths :as paths]
    [cljgen.source :as source]
    [cljgen.store :as store]
    [cljgen.template :as template]
    [cljgen.update :as update]
    [clojure.edn :as edn]
    [clojure.string :as string])
  (:import
    (java.io
      PushbackReader
      StringReader)
    (java.nio.file
      InvalidPathException)))


(set! *warn-on-reflection* true)


(def ^:dynamic *cache-dir*
  "Cache directory for fetched template repositories; nil means
  `git/default-cache-dir`."
  nil)


(def ^:dynamic *state-dir*
  "State directory for answers records; nil means `store/default-state-dir`."
  nil)


(def ^:dynamic *home*
  "Home directory; nil means $HOME."
  nil)


(defn- template-names
  "Return all template names under `config-dir`/templates."
  [config-dir]
  (let [root (fs/path config-dir "templates")]
    (if (fs/directory? root {:nofollow-links true})
      (->> (paths/walk-files root false)
           (filter #(and (= template/config-file (str (fs/file-name %)))
                         (not= root (fs/parent %))))
           (map #(string/join "/" (map str (fs/relativize root (fs/parent %)))))
           set)
      #{})))


(defn- list-templates
  [{:keys [config-dir repo rev cache-dir]}]
  (when (and rev (not repo))
    (throw (ex-info "--rev needs --repo" {})))
  (if repo
    (let [r (git/open-repo repo cache-dir)]
      (git/list-templates r (git/resolve-rev r rev) (source/repo-path (or config-dir "."))))
    (template-names config-dir)))


(defn- inspect-template
  [{:keys [template] :as opts}]
  (let [{:keys [dir cleanup]} (source/open-template opts)]
    (try
      (let [{:keys [args copy tasks]} (template/load-config dir)]
        (prn (array-map :template template :args args :copy copy :tasks tasks)))
      0
      (finally
        (cleanup)))))


(defn- show-answers
  "The `answers` command: print the records of a directory, or with `all`
  the paths of every record."
  [{:keys [change-dir template all state-dir home]}]
  (if all
    (doseq [path (store/all-records state-dir)]
      (println path))
    (let [dir (str (store/canonical-dir change-dir))
          {searched :dir paths :paths} (store/project-records state-dir (store/project-key home dir))
          paths (cond->> paths
                  template (filter #(= template (store/record-template %))))]
      (when (empty? paths)
        (throw (ex-info (format "No answers recorded for %s%s (looked in %s)"
                                dir (if template (str " and template " template) "") searched)
                        {})))
      (doseq [path paths]
        (println (str ";; " path))
        (print (slurp (fs/file path))))))
  0)


;; Entrypoint

(def cli-spec
  {:spec
   {:help {:desc "Show help" :alias :h :coerce :boolean}
    :template {:desc "Template name (gen, inspect); update, answers: the record to use when a directory has several"
               :coerce :string}
    :config-dir {:desc "Directory that contains templates/; with --repo, a path inside the repository"
                 :default-desc "~/.config/cljgen, or the repository root with --repo"
                 :coerce :string}
    :repo {:desc "Git repository (URL or local path) to read templates from (gen, list, inspect; update: override the recorded one)"
           :coerce :string}
    :rev {:desc "Template revision: branch, tag or commit (default: latest on the default branch)"
          :coerce :string}
    :change-dir {:desc "Output directory (gen) or project directory (update, answers)"
                 :alias :C
                 :coerce :string
                 :default-desc "."
                 :default "."}
    :answers-file {:desc "gen, update: keep the answers record in this file instead of the state directory"
                   :coerce :string}
    :answers-from {:desc "update: read the answers record from this file (for example the record of the old directory) and save it for this directory"
                   :coerce :string}
    :all {:desc "answers: print the path of every record" :coerce :boolean}
    :force {:desc "gen: overwrite existing files" :coerce :boolean}
    :dry-run {:desc "Print what would be written or run, change nothing" :coerce :boolean}
    :skip-tasks {:desc "gen: do not run the template's tasks" :coerce :boolean}
    :resume {:desc "update: finish an interrupted update" :coerce :boolean}
    :rollback {:desc "update: undo an interrupted update" :coerce :boolean}
    :run-tasks {:desc "update: run the template's tasks after merging" :coerce :boolean}
    :allow-dirty {:desc "update: run even with uncommitted changes or outside git" :coerce :boolean}}})


(defn- help
  []
  (string/join
    "\n"
    ["Usage:"
     "  cljgen list [--config-dir DIR | --repo REPO [--config-dir DIR] [--rev REV]]"
     "  cljgen inspect --template NAME [--config-dir DIR | --repo REPO [--config-dir DIR] [--rev REV]]"
     "  cljgen gen --template NAME [--config-dir DIR | --repo REPO [--config-dir DIR] [--rev REV]]"
     "             [-C DIR] [--answers-file FILE] [--force] [--dry-run] [--skip-tasks] ['{:param value}']"
     "  cljgen update [-C DIR] [--template NAME] [--answers-file FILE | --answers-from FILE]"
     "                [--rev REV] [--allow-dirty] [--dry-run] [--run-tasks] ['{:param value}']"
     "  cljgen update [-C DIR] (--resume | --rollback)"
     "  cljgen answers [-C DIR] [--template NAME] | --all"
     ""
     "Answers records live in $CLJGEN_STATE_DIR, else $XDG_STATE_HOME/cljgen, else ~/.local/state/cljgen."
     ""
     "Options:"
     (cli/format-opts (assoc cli-spec :order [:template :config-dir :repo :rev :change-dir :answers-file
                                              :answers-from :all :force :dry-run :skip-tasks :run-tasks :allow-dirty :resume :rollback :help]))]))


(defn- parse-params
  [args]
  (when (< 1 (count args))
    (throw (ex-info (str "Pass the parameters as one EDN map; got " (count args) " arguments") {})))
  (if-let [form (first args)]
    (let [eof (Object.)
          params (try
                   (with-open [reader (PushbackReader. (StringReader. form))]
                     (let [value (edn/read {:eof eof} reader)]
                       (when (or (identical? eof value)
                                 (not (identical? eof (edn/read {:eof eof} reader))))
                         (throw (ex-info "expected exactly one form" {})))
                       value))
                   (catch Exception e
                     (throw (ex-info (str "Invalid EDN parameters: " (ex-message e)) {}))))]
      (template/canonical-params params))
    {}))


(defn run
  "Run the command line `raw-args` and return the exit code."
  [raw-args]
  (try
    (let [{:keys [opts args]} (cli/parse-args raw-args (assoc cli-spec :restrict true))
          [cmd & args] args
          _ (when (and (= "update" cmd) (or (:resume opts) (:rollback opts))
                       (not (:help opts))
                       (or (seq args) (seq (dissoc opts :change-dir :resume :rollback))))
              (throw (ex-info "Use update -C DIR with just --resume or --rollback" {})))
          home (or *home* (paths/env-value (System/getenv) "HOME") (str (fs/home)))
          opts (assoc opts
                      :config-dir (or (:config-dir opts)
                                      (when-not (:repo opts) (str (fs/path home ".config" "cljgen"))))
                      :cache-dir (or *cache-dir* (git/default-cache-dir))
                      :home home
                      :state-dir (str (fs/absolutize (or *state-dir* (store/default-state-dir home)))))]
      (when (and (or (:resume opts) (:rollback opts)) (not= "update" cmd))
        (throw (ex-info "--resume and --rollback require update" {})))
      (cond
        (or (:help opts) (= "help" cmd))
        (do (println (help)) 0)

        (= "list" cmd)
        (do (doseq [name (sort (list-templates opts))]
              (println name))
            0)

        (= "inspect" cmd)
        (do (when-not (:template opts)
              (throw (ex-info "inspect needs --template NAME (see cljgen list)" {})))
            (when (seq args)
              (throw (ex-info "inspect takes no parameters" {})))
            (inspect-template opts))

        (= "gen" cmd)
        (do (when-not (:template opts)
              (throw (ex-info "gen needs --template NAME (see cljgen list)" {})))
            (gen/gen! (assoc opts
                             :out-dir (:change-dir opts)
                             :params (parse-params args))))

        (= "update" cmd)
        (update/update! (assoc opts
                               :project-dir (:change-dir opts)
                               :params (parse-params args)))

        (= "answers" cmd)
        (do (when (seq args)
              (throw (ex-info "answers takes no parameters" {})))
            (show-answers opts))

        :else
        (throw (ex-info (format "Unknown command %s; use gen, update, answers, list or inspect (see cljgen --help)"
                                (pr-str cmd))
                        {}))))
    (catch clojure.lang.ExceptionInfo e
      (source/warn (str "error: " (ex-message e)))
      1)
    (catch InvalidPathException e
      (source/warn (str "error: " (ex-message e)))
      1)
    (catch java.io.IOException e
      (source/warn (str "error: " (ex-message e)))
      1)))


(defn -main
  "The entrypoint."
  [& raw-args]
  (let [code (run raw-args)]
    (flush)
    (System/exit code)))
