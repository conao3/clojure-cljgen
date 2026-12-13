(ns cljgen.gen
  "The `gen` command: render a template into a directory."
  (:require
    [babashka.fs :as fs]
    [cljgen.source :as source]
    [cljgen.template :as template]
    [clojure.string :as string]))


(set! *warn-on-reflection* true)


(defn render-template
  "Resolve answers and render the template in `dir`.
  Returns `{:answers :files :tasks}`."
  [dir params builtins answers-file {:keys [quiet?]}]
  (let [config (template/load-config dir)
        {:keys [answers undeclared]} (template/resolve-answers config params builtins)
        _ (when (and (seq undeclared) (not quiet?))
            (source/warn (str "parameters not declared in .cljgen.yml args: "
                              (string/join ", " undeclared))))
        ctx (template/context answers builtins)
        files (template/render-files dir config ctx)]
    (when-let [[src] (first (filter #(= answers-file (:path (val %))) files))]
      (throw (ex-info (format "%s renders to the answers file %s" src answers-file) {})))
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


(defn gen!
  "Generate `template` into `out-dir`.  Returns the exit code."
  [{:keys [out-dir params answers-file force dry-run skip-tasks today] :as opts}]
  (let [{:keys [dir record cleanup]} (source/open-template opts)]
    (try
      (let [builtins (if today (template/builtins today) (template/builtins))
            {:keys [answers files tasks]} (render-template dir params builtins answers-file {})
            outputs (concat (map (fn [{:keys [path bytes exec?]}] [path bytes exec?]) (vals files))
                            [[answers-file
                              (.getBytes ^String (source/answers-edn (assoc record :builtins builtins :answers answers))
                                         "UTF-8")
                              nil]])
            existing (filter #(fs/exists? (fs/path out-dir (first %)) {:nofollow-links true}) outputs)]
        (when (and (seq existing) (not force))
          (throw (ex-info (str "Refusing to overwrite existing files in " out-dir
                               " (pass --force to overwrite):\n  "
                               (string/join "\n  " (map first existing)))
                          {:existing (mapv first existing)})))
        (when-not (:repo record)
          (source/warn (str "note: update will not work for this project: " (:not-updatable record))))
        (doseq [[path bytes exec?] outputs]
          (println "write" path)
          (when-not dry-run
            (write-file! (fs/path out-dir path) bytes (when exec? true))))
        (cond
          (or skip-tasks (empty? tasks)) nil
          dry-run (doseq [task tasks] (println "run" (:display task)))
          :else (run-tasks! tasks out-dir))
        (when dry-run
          (source/warn "dry run: nothing was written"))
        0)
      (finally
        (cleanup)))))
