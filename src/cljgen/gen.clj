(ns cljgen.gen
  "The `gen` command: render a template into a directory."
  (:require
    [babashka.fs :as fs]
    [cljgen.source :as source]
    [cljgen.store :as store]
    [cljgen.template :as template]
    [clojure.string :as string]))


(set! *warn-on-reflection* true)


(defn render-template
  "Resolve answers and render the template in `dir`.
  Returns `{:answers :files :tasks}`."
  [dir params builtins {:keys [quiet?]}]
  (let [config (template/load-config dir)
        {:keys [answers undeclared]} (template/resolve-answers config params builtins)
        _ (when (and (seq undeclared) (not quiet?))
            (source/warn (str "parameters not declared in .cljgen.yml args: "
                              (string/join ", " undeclared))))
        ctx (template/context answers builtins)
        files (template/render-files dir config ctx)]
    {:answers answers
     :files files
     :tasks (template/render-tasks config ctx)}))


(defn write-file!
  "Write `bytes` to `path`, creating parent directories.  `exec?` true or
  false sets the executable bits; nil leaves them alone."
  [path ^bytes bytes exec?]
  (fs/create-dirs (fs/parent (fs/absolutize path)))
  (fs/write-bytes path bytes)
  (when (some? exec?)
    (.setExecutable (fs/file path) (boolean exec?) false)))


(defn run-tasks!
  [tasks dir]
  (doseq [task tasks]
    (println "run" (:display task))
    (flush)
    (template/run-task! task dir)))


(defn record-file
  "Where `gen` and `update` keep the answers record of `template` generated
  into `dir`: `answers-file` when given, else the state directory."
  [{:keys [answers-file state-dir home]} dir template]
  (if answers-file
    (fs/absolutize answers-file)
    (store/record-path state-dir (store/project-key home dir) template)))


(defn gen!
  "Generate `template` into `out-dir`.  Returns the exit code."
  [{:keys [out-dir params answers-file force dry-run skip-tasks today] :as opts}]
  (let [{:keys [dir record cleanup]} (source/open-template opts)]
    (try
      (let [builtins (if today (template/builtins today) (template/builtins))
            {:keys [answers files tasks]} (render-template dir params builtins {})
            outputs (map (fn [{:keys [path bytes exec?]}] [path bytes exec?]) (vals files))
            existing (filter #(fs/exists? (fs/path out-dir (first %)) {:nofollow-links true}) outputs)
            answers-path (record-file opts out-dir (:template record))]
        (when (and (seq existing) (not force))
          (throw (ex-info (str "Refusing to overwrite existing files in " out-dir
                               " (pass --force to overwrite):\n  "
                               (string/join "\n  " (map first existing)))
                          {:existing (mapv first existing)})))
        (when (and answers-file (fs/exists? answers-path) (not force))
          (throw (ex-info (str "Refusing to overwrite the answers file " answers-path
                               " (pass --force to overwrite)")
                          {})))
        (when-not (:repo record)
          (source/warn (str "note: update will not work for this project: " (:not-updatable record))))
        (doseq [[path bytes exec?] outputs]
          (println "write" path)
          (when-not dry-run
            (write-file! (fs/path out-dir path) bytes (when exec? true))))
        (if dry-run
          (source/warn (str "would record the answers in " answers-path))
          (do (source/write-answers! answers-path (assoc record :builtins builtins :answers answers))
              (source/warn (str "recorded the answers in " answers-path))))
        (cond
          (or skip-tasks (empty? tasks)) nil
          dry-run (doseq [task tasks] (println "run" (:display task)))
          :else (run-tasks! tasks out-dir))
        (when dry-run
          (source/warn "dry run: nothing was written"))
        0)
      (finally
        (cleanup)))))
