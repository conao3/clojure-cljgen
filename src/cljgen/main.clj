(ns cljgen.main
  (:gen-class)
  (:require
    [babashka.cli :as cli]
    [babashka.fs :as fs]
    [cljgen.gen :as gen]
    [cljgen.git :as git]
    [cljgen.source :as source]
    [cljgen.template :as template]
    [cljgen.update :as update]
    [clojure.edn :as edn]
    [clojure.string :as string]))


(set! *warn-on-reflection* true)


(def ^:dynamic *cache-dir*
  "Cache directory for fetched template repositories; nil means
  `git/default-cache-dir`."
  nil)


(defn- template-names
  "Return all template names under `config-dir`/templates."
  [config-dir]
  (let [template-dir (fs/file config-dir "templates")]
    (->> (file-seq template-dir)
         (filter #(= template/config-file (fs/file-name %)))
         (map #(string/join "/" (map str (fs/relativize template-dir (fs/parent %)))))
         set)))


(defn- list-templates
  [{:keys [config-dir repo rev cache-dir]}]
  (if repo
    (let [r (git/open-repo repo cache-dir)]
      (git/list-templates r (git/resolve-rev r rev) (source/repo-path (or config-dir "."))))
    (template-names config-dir)))


;; Entrypoint

(def cli-spec
  {:spec
   {:help {:desc "Show help" :alias :h :coerce :boolean}
    :template {:desc "Template name (gen)"}
    :config-dir {:desc "Directory that contains templates/; with --repo, a path inside the repository"
                 :default-desc "~/.config/cljgen, or the repository root with --repo"}
    :repo {:desc "Git repository (URL or local path) to read templates from (gen, list; update: override the recorded one)"}
    :rev {:desc "Template revision: branch, tag or commit (default: latest on the default branch)"}
    :change-dir {:desc "Output directory (gen) or project directory (update)"
                 :alias :C
                 :default-desc "."
                 :default "."}
    :answers-file {:desc "Answers file, relative to the project directory"
                   :default template/default-answers-file}
    :force {:desc "gen: overwrite existing files" :coerce :boolean}
    :dry-run {:desc "Print what would be written or run, change nothing" :coerce :boolean}
    :skip-tasks {:desc "gen: do not run the template's tasks" :coerce :boolean}
    :run-tasks {:desc "update: run the template's tasks after merging" :coerce :boolean}
    :allow-dirty {:desc "update: run even with uncommitted changes or outside git" :coerce :boolean}}})


(defn- help
  []
  (string/join
    "\n"
    ["Usage:"
     "  cljgen list [--config-dir DIR | --repo REPO [--config-dir DIR] [--rev REV]]"
     "  cljgen gen --template NAME [--config-dir DIR | --repo REPO [--config-dir DIR] [--rev REV]]"
     "             [-C DIR] [--force] [--dry-run] [--skip-tasks] ['{:param value}']"
     "  cljgen update [-C DIR] [--rev REV] [--allow-dirty] [--dry-run] [--run-tasks] ['{:param value}']"
     ""
     "Options:"
     (cli/format-opts (assoc cli-spec :order [:template :config-dir :repo :rev :change-dir :answers-file
                                              :force :dry-run :skip-tasks :run-tasks :allow-dirty :help]))]))


(defn- parse-params
  [args]
  (when (< 1 (count args))
    (throw (ex-info (str "Pass the parameters as one EDN map; got " (count args) " arguments") {})))
  (let [params (try
                 (edn/read-string (or (first args) "{}"))
                 (catch Exception e
                   (throw (ex-info (str "Invalid EDN parameters: " (ex-message e)) {}))))]
    (template/canonical-params (or params {}))))


(defn run
  "Run the command line `raw-args` and return the exit code."
  [raw-args]
  (try
    (let [{:keys [opts args]} (cli/parse-args raw-args (assoc cli-spec :restrict true))
          [cmd & args] args
          home (or (System/getenv "HOME") (str (fs/home)))
          opts (assoc opts
                      :config-dir (or (:config-dir opts)
                                      (when-not (:repo opts) (str (fs/path home ".config" "cljgen"))))
                      :cache-dir (or *cache-dir* (git/default-cache-dir)))]
      (cond
        (or (:help opts) (= "help" cmd))
        (do (println (help)) 0)

        (= "list" cmd)
        (do (doseq [name (sort (list-templates opts))]
              (println name))
            0)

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

        :else
        (throw (ex-info (format "Unknown command %s; use gen, update or list (see cljgen --help)"
                                (pr-str cmd))
                        {}))))
    (catch clojure.lang.ExceptionInfo e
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
