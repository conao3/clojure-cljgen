(ns cljgen.update
  "The `update` command: merge template changes into a generated project."
  (:require
    [babashka.fs :as fs]
    [cljgen.gen :as gen]
    [cljgen.git :as git]
    [cljgen.paths :as paths]
    [cljgen.render :as render]
    [cljgen.source :as source]
    [cljgen.store :as store]
    [cljgen.template :as template]
    [cljgen.transaction :as tx]
    [clojure.string :as string])
  (:import
    (java.util
      Arrays)))


(set! *warn-on-reflection* true)


(defn- same?
  [a b]
  (Arrays/equals ^bytes a ^bytes b))


(defn pair-files
  "Pair the rendered files of two revisions.
  Files are matched by template path first, so a parameter change that
  renames an output path is a move.  The rest are matched by output path, so
  renaming a template file that still renders to the same path is an edit.
  Returns `[{:base entry-or-nil :theirs entry-or-nil}]`."
  [base theirs]
  (let [base-only (remove #(contains? theirs %) (keys base))
        theirs-only (remove #(contains? base %) (keys theirs))
        theirs-by-path (into {} (map (fn [k] [(:path (theirs k)) k])) theirs-only)
        by-path (keep (fn [k]
                        (when-let [tk (theirs-by-path (:path (base k)))]
                          [k tk]))
                      base-only)
        paired-base (set (map first by-path))
        paired-theirs (set (map second by-path))]
    (concat
      (for [k (keys base) :when (contains? theirs k)]
        {:base (base k) :theirs (theirs k)})
      (for [[k tk] by-path]
        {:base (base k) :theirs (theirs tk)})
      (for [k base-only :when (not (paired-base k))]
        {:base (base k)})
      (for [k theirs-only :when (not (paired-theirs k))]
        {:theirs (theirs k)}))))


(defn- merge-contents
  "Three-way merge of file contents.  Returns `{:bytes :conflict}`, where
  `:conflict` describes an unresolved conflict."
  [ours base theirs labels]
  (cond
    (same? ours theirs) {:bytes ours}
    (same? ours base) {:bytes theirs}
    (same? base theirs) {:bytes ours}

    (every? template/text? [ours base theirs])
    (let [{:keys [bytes conflicts]} (git/merge-file ours base theirs labels)]
      {:bytes bytes
       :conflict (when (pos? conflicts) "conflict markers")})

    :else
    {:bytes ours
     :conflict "binary file changed locally and in the template; kept the local version"}))


(defn- plan-pair
  "Actions for one pair.  `vacated` holds the output paths whose current file
  another action moves away or deletes, so they are free to write."
  [{:keys [base theirs]} {:keys [read-ours ours-exec? labels]} vacated]
  (let [bp (:path base)
        tp (:path theirs)
        read-target #(when-not (vacated tp) (read-ours tp))]
    (cond
      (nil? theirs)
      (let [ours (read-ours bp)]
        (cond
          (nil? ours) []
          (and (same? ours (:bytes base)) (= (ours-exec? bp) (:exec? base)))
          [{:op :delete :path bp}]
          :else [{:op :keep :path bp :note "removed from the template but changed locally; kept"}]))

      (nil? base)
      (let [ours (read-target)
            {:keys [bytes conflict]} (when ours
                                       (merge-contents ours (byte-array 0) (:bytes theirs) labels))]
        (cond
          (nil? ours) [{:op :add :path tp :bytes (:bytes theirs) :exec? (:exec? theirs)}]
          (same? ours (:bytes theirs)) []
          conflict [{:op :conflict :path tp :bytes bytes
                     :note (str "added by the template but already exists; " conflict)}]
          :else [{:op :update :path tp :bytes bytes}]))

      :else
      (let [ours (read-ours bp)
            moved? (not= bp tp)
            occupied? (and moved? (some? (read-target)))]
        (cond
          (and (nil? ours)
               (same? (:bytes base) (:bytes theirs))
               (= (:exec? base) (:exec? theirs))) []

          occupied?
          [{:op :conflict :path tp
            :note (format "the template moved %s here, but %s already exists; left both unchanged" bp tp)}]

          (nil? ours)
          [{:op :conflict :path tp :bytes (:bytes theirs) :exec? (:exec? theirs)
            :note "deleted locally but changed in the template; wrote the template version"}]

          :else
          (let [{:keys [bytes conflict]} (merge-contents ours (:bytes base) (:bytes theirs) labels)
                exec (if (= (:exec? base) (:exec? theirs)) (ours-exec? bp) (:exec? theirs))
                changed? (or moved? (not (same? bytes ours)) (not= exec (ours-exec? bp)))]
            (cond
              (not changed?) (if conflict [{:op :conflict :path bp :note conflict}] [])
              conflict [(cond-> {:op :conflict :path tp :bytes bytes :exec? exec :note conflict}
                          moved? (assoc :from bp))]
              moved? [{:op :move :path tp :from bp :bytes bytes :exec? exec}]
              :else [{:op :update :path bp :bytes bytes :exec? exec}])))))))


(defn- plan-pairs
  "Plan every pair.  Starts by assuming that all moves and deletions vacate
  their path, and plans again without the paths that turn out to be kept."
  [pairs env]
  (loop [vacated (set (for [{:keys [base theirs]} pairs
                            :let [path (:path base)]
                            :when (and path (not= path (:path theirs)))]
                        path))]
    (let [actions (mapcat #(plan-pair % env vacated) pairs)
          gone (into #{} (keep #(if (= :delete (:op %)) (:path %) (:from %))) actions)
          kept (remove #(or (gone %) (nil? ((:read-ours env) %))) vacated)]
      (if (seq kept)
        (recur (reduce disj vacated kept))
        (let [written (into #{} (comp (filter :bytes) (map :path)) actions)]
          (vec (remove #(and (= :delete (:op %)) (written (:path %))) actions)))))))


(defn plan
  "Plan the update of `project-dir` from rendered files `base` to `theirs`.
  Returns actions `{:op :path :bytes? :exec? :from? :note?}` where `:op` is
  :add, :update, :move, :delete, :keep or :conflict."
  [project-dir base theirs labels]
  (paths/check-directory! project-dir)
  (doseq [relative (sort (into #{} (map :path) (concat (vals base) (vals theirs))))]
    (paths/checked-path project-dir relative :file))
  (let [read-ours (fn [path]
                    (let [f (fs/path project-dir path)]
                      (when (fs/regular-file? f)
                        (fs/read-all-bytes f))))
        ours-exec? (fn [path] (fs/executable? (fs/path project-dir path)))]
    (plan-pairs (pair-files base theirs)
                {:read-ours read-ours :ours-exec? ours-exec? :labels labels})))


(defn- removed-paths
  "Paths that `actions` delete or move away without writing them again."
  [actions]
  (let [written (into #{} (comp (filter :bytes) (map :path)) actions)]
    (->> actions
         (keep #(if (= :delete (:op %)) (:path %) (:from %)))
         (remove written))))


(defn- check-permissions!
  "Refuse the update before the first change when a file cannot be written."
  [project-dir actions record-path]
  (doseq [{:keys [path bytes]} actions :when bytes]
    (paths/check-writable! (fs/path project-dir path))
    (paths/check-deletable! (fs/path project-dir path)))
  (doseq [path (removed-paths actions)]
    (paths/check-deletable! (fs/path project-dir path)))
  (paths/check-writable! record-path)
  (paths/check-deletable! record-path))


(defn- describe
  [{:keys [op path from note]}]
  (str (name op) " " path
       (when from (str " (from " from ")"))
       (when note (str ": " note))))


(defn- check-clean!
  [project-dir]
  (let [status (git/worktree-status project-dir)]
    (cond
      (nil? status)
      (throw (ex-info (str project-dir " is not in a git worktree; commit the project to git first"
                           " so the update can be reviewed and undone, or pass --allow-dirty")
                      {}))

      (seq status)
      (throw (ex-info (str project-dir " has uncommitted changes; commit or stash them first,"
                           " or pass --allow-dirty:\n" status)
                      {})))))


(defn- missing-record
  [project-dir dir templates template]
  (let [legacy (fs/path project-dir template/legacy-answers-file)]
    (ex-info
      (str (if template
             (format "No answers recorded for %s and template %s (looked in %s%s)"
                     project-dir template dir
                     (if (seq templates) (str "; recorded templates: " (string/join ", " templates)) ""))
             (format "No answers recorded for %s (looked in %s)" project-dir dir))
           "."
           (when (fs/regular-file? legacy)
             (format "\n%s was written by an older cljgen and is not read; import it with `cljgen update --answers-from %s`, then delete it."
                     legacy legacy))
           "\nGenerate the project with `cljgen gen`. If it was moved or renamed, find the record of its old directory"
           " with `cljgen answers --all` and run `cljgen update --answers-from <record>`, which saves it for this directory.")
      {})))


(defn- find-record
  "Return `{:record :from <file read> :to <file to write>}` for `update`."
  [{:keys [project-dir template answers-file answers-from state-dir home] :as opts}]
  (when (and answers-file answers-from)
    (throw (ex-info "Pass either --answers-file or --answers-from, not both" {})))
  (let [{:keys [from to]}
        (cond
          answers-file
          (let [f (fs/absolutize answers-file)] {:from f :to f})

          answers-from
          {:from (fs/absolutize answers-from)}

          :else
          (let [key (store/project-key home project-dir)
                {:keys [dir paths]} (store/project-records state-dir key)
                templates (mapv store/record-template paths)
                selected (if template
                           (filter #(= template (store/record-template %)) paths)
                           paths)]
            (cond
              (empty? selected)
              (throw (missing-record project-dir dir templates template))

              (next selected)
              (throw (ex-info (format "%s has answers recorded for several templates (%s); choose one with --template"
                                      project-dir (string/join ", " templates))
                              {}))

              :else
              (let [f (fs/path (first selected))] {:from f :to f}))))
        record (source/read-answers from)]
    (when (and template (not= template (:template record)))
      (throw (ex-info (format "%s records template %s, not %s" from (pr-str (:template record)) template) {})))
    {:record record
     :from from
     :to (or to (gen/record-file (dissoc opts :answers-file) project-dir (:template record)))}))


(defn- answer-type
  [value]
  (cond
    (string? value) "string"
    (boolean? value) "boolean"
    (integer? value) "integer"
    (number? value) "number"
    (map? value) "map"
    (sequential? value) "list"
    :else "other"))


(defn migration-diagnostics
  "Compare saved answers with target args. Only defaults imply a type."
  [answers {:keys [args]}]
  (let [answers (template/canonical-params answers)
        declared (set (map :name args))]
    (concat
      (for [{:keys [name default]} args
            :when (and (nil? default) (nil? (answers name)))]
        (str "added required parameter " name))
      (for [k (sort (remove declared (keys answers)))]
        (str "obsolete parameter " k " (absent from target args)"))
      (for [{:keys [name default]} args
            :let [value (answers name)]
            :when (and (some? default) (some? value)
                       (not= (answer-type value) (answer-type default)))]
        (str "type change for " name ": " (answer-type value) " -> " (answer-type default))))))


(defn- merge-update!
  "Update the project in `project-dir`.  Returns the exit code: 0 when
  merged cleanly, 1 when conflicts are left in the files."
  [journal {:keys [project-dir repo rev params allow-dirty dry-run run-tasks cache-dir] :as opts}]
  (let [project-dir (str (fs/normalize (fs/absolutize project-dir)))
        {:keys [record from to]} (find-record (assoc opts :project-dir project-dir))]
    (when-not (:repo record)
      (throw (ex-info (format "%s cannot be updated: it was generated from %s, and %s. Generate it with --repo, or from a committed template in a git checkout, to record a revision."
                              project-dir (:path record) (or (:not-updatable record) "no git revision was recorded"))
                      {})))
    (when-not allow-dirty
      (check-clean! project-dir))
    (let [r (git/open-repo (or repo (:repo record)) cache-dir)
          base-sha (git/resolve-rev r (:revision record))
          target-sha (git/resolve-rev r rev)
          builtins (or (:builtins record) (template/builtins))
          base-src (source/export-template r base-sha (:path record))
          theirs-src (try
                       (source/export-template r target-sha (:path record))
                       (catch Exception e
                         ((:cleanup base-src))
                         (throw e)))]
      (try
        (doseq [message (migration-diagnostics (:answers record) (template/load-config (:dir theirs-src)))]
          (source/warn message))
        (let [;; A project generated from an unbalanced template can still
              ;; update to a revision that fixes it.
              base (binding [render/*allow-unbalanced?* true]
                     (gen/render-template (:dir base-src) (:answers record) builtins {:quiet? true}))
              theirs (gen/render-template (:dir theirs-src)
                                          (merge (:answers record) (template/canonical-params params))
                                          builtins {})
              labels ["local"
                      (str "base " (source/short-sha base-sha))
                      (str "template " (source/short-sha target-sha))]
              actions (plan project-dir (:files base) (:files theirs) labels)
              conflicts (filter #(= :conflict (:op %)) actions)
              record-path (fs/normalize to)]
          (gen/preflight-record! project-dir record-path
                                 (keep identity (mapcat (juxt :path :from) actions)))
          (when-not dry-run
            (check-permissions! project-dir actions record-path))
          (doseq [action actions]
            (println (describe action)))
          (when-not dry-run
            (tx/commit! journal project-dir
                        (concat (filter :bytes actions) (map #(hash-map :path %) (removed-paths actions)))
                        record-path
                        (source/answers-edn (assoc record
                                              :repo (:repo r)
                                              :revision target-sha
                                              :builtins builtins
                                              :answers (:answers theirs)))
                        (mapv :path conflicts))
            (when (not= from to)
              (source/warn (format "recorded the answers in %s; %s is no longer used and can be deleted"
                                   to from))))
          (when (and dry-run (not= from to))
            (source/warn (str "would record the answers in " to)))
          (when run-tasks
            (if dry-run
              (doseq [task (:tasks theirs)] (println "run" (:display task)))
              (gen/run-tasks! (:tasks theirs) project-dir)))
          (source/warn (cond
                         (empty? actions)
                         (format "no file changes from %s to %s" (source/short-sha base-sha) (source/short-sha target-sha))

                         dry-run
                         (format "dry run: would update %s to %s" (source/short-sha base-sha) (source/short-sha target-sha))

                         :else
                         (format "updated %s to %s" (source/short-sha base-sha) (source/short-sha target-sha))))
          (if (seq conflicts)
            (do (source/warn (format "%d file(s) with conflicts; resolve them, then commit:\n  %s"
                                     (count conflicts)
                                     (string/join "\n  " (map :path conflicts))))
                1)
            0))
        (finally
          ((:cleanup base-src))
          ((:cleanup theirs-src)))))))


(defn update!
  [{:keys [resume rollback project-dir params] :as opts}]
  (when (and (or resume rollback)
             (or (and resume rollback) (seq params)
                 (some opts [:dry-run :run-tasks :repo :rev :template :answers-file :answers-from])))
    (throw (ex-info "Use update -C DIR with just --resume or --rollback" {})))
  (tx/with-project opts
    (fn [journal]
      (if (or resume rollback)
        (let [conflicts (tx/recover! journal project-dir rollback)]
          (source/warn (if rollback "Rolled back update" "Resumed update"))
          (doseq [path conflicts] (source/warn (str "conflict " path)))
          (if (seq conflicts) 1 0))
        (merge-update! journal opts)))))
