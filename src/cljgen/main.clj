(ns cljgen.main
  (:require
   [babashka.cli :as cli]
   [babashka.fs :as fs]
   [cljgen.render :refer [render template-context]]
   [clojure.string :as string]
   [clojure.tools.logging :as log]
   [clojure.edn :as edn])
  (:gen-class))

(set! *warn-on-reflection* true)

;;;; Utils

(defn- template-names
  "Return all template names."
  [config-dir]
  (log/info (format "config-dir: %s" config-dir))
  (let [template-dir (fs/file config-dir "templates")]
    (->> template-dir
         file-seq
         (filter #(= ".cljgen.yml" (fs/file-name %)))
         (map #(str (fs/relativize template-dir (fs/parent %))))
         set)))

(defn- emit-template
  "Emit template.
  Every path and file is rendered before anything is written, so a template
  error leaves `base-dir` untouched."
  [template base-dir config-dir template-args]
  (let [template-dir (fs/file config-dir "templates" template)]
    (when-not (fs/regular-file? (fs/file template-dir ".cljgen.yml"))
      (throw (ex-info (str "Template not found: " template-dir) {:template template})))
    (let [context (template-context template-args)
          outputs (doall
                   (for [template-file (file-seq template-dir)
                         :when (and (fs/regular-file? template-file)
                                    (not= ".cljgen.yml" (fs/file-name template-file)))
                         :let [relative-path (str (fs/relativize template-dir template-file))]]
                     [(fs/file base-dir (render relative-path context relative-path))
                      (render (slurp template-file) context relative-path)]))]
      (doseq [[target-file content] outputs]
        (fs/create-dirs (fs/parent target-file))
        (log/info (format "Write: %s" (str target-file)))
        (spit target-file content)))))

;;;; Entrypoint

(def cli-spec
  {:restrict [:help :config-dir :template :change-dir]
   :spec
   {:help {:desc "Show help"
           :alias :h}
    :config-dir {:desc "Template dir"
                 :default-desc "~/.config/cljgen"}
    :template {:desc "Template name"}
    :change-dir {:desc "Expand directory (Default: current-directory)"
                 :alias :C
                 :default-desc "<dir>"
                 :default "."}}})

(defn- get-help
  "Return help as string."
  [spec]
  (string/join
   "\n"
   ["cljgen [OPTIONS...]"
    ""
    "OPTIONS:"
    (cli/format-opts (assoc spec :order (keys (:spec spec))))]))

(defn- error-and-exit
  "Emit error and exit."
  [msg]
  (log/error msg)
  (System/exit 1))

(defn -main
  "The entrypoint."
  [& raw-args]
  (let [{:keys [opts args] :as a} (cli/parse-args raw-args cli-spec)
        [cmd & args] args
        config-dir (or (:config-dir opts)
                       (str (fs/file (or (System/getenv "HOME") (fs/home)) ".config" "cljgen")))]
    (log/info ["-main args" a])
    (when (:help opts)
      (println (get-help cli-spec))
      (System/exit 1))

    (case cmd
      "gen" (let [args (edn/read-string (first args))]
              (when-not (:template opts)
                (error-and-exit (str "Must specify --template argument.  opts: " opts)))
              (try
                (emit-template (:template opts) (:change-dir opts) config-dir args)
                (catch clojure.lang.ExceptionInfo e
                  (error-and-exit (ex-message e)))))
      "list" (doseq [elm (template-names config-dir)]
               (println elm))
      (log/error (format "`%s' is undefined command.  Please specify one of %s"
                         cmd ["gen" "list"])))))
