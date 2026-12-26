(ns cljgen.transaction
  "A project update is an immutable set of before and after images.
  The installed files themselves are the replay checkpoints."
  (:require
    [babashka.fs :as fs]
    [cljgen.paths :as paths]
    [cljgen.store :as store]
    [clojure.edn :as edn])
  (:import
    (java.nio.channels FileChannel OverlappingFileLockException)
    (java.nio.file StandardOpenOption)
    (java.util Base64 UUID)))


(set! *warn-on-reflection* true)


(defn- pending!
  [journal]
  (when (fs/exists? journal {:nofollow-links true})
    (throw (ex-info "Interrupted update. Use update --resume or update --rollback." {}))))


(defn with-project
  "Serialize planning and replay. The OS releases the lock on process exit."
  [{:keys [project-dir state-dir dry-run resume rollback]} f]
  (let [root (store/canonical-dir project-dir)
        id (str (UUID/nameUUIDFromBytes (.getBytes (str root) "UTF-8")))
        dir (fs/path state-dir "updates" id)
        journal (fs/path dir "journal.edn")]
    (if dry-run
      (do (pending! journal) (f journal))
      (do
        (fs/create-dirs dir {:posix-file-permissions "rwx------"})
        (with-open [channel (FileChannel/open (fs/path dir "lock")
                                              (into-array java.nio.file.OpenOption
                                                          [StandardOpenOption/CREATE StandardOpenOption/WRITE]))]
          (if-let [lock (try (.tryLock channel) (catch OverlappingFileLockException _ nil))]
            (with-open [^java.nio.channels.FileLock _held lock]
              (fs/delete-if-exists (fs/path dir "preparing"))
              (when-not (or resume rollback) (pending! journal))
              (f journal))
            (throw (ex-info "Another update is running for this project" {}))))))))


(defn- encode
  [^bytes bytes]
  (.encodeToString (Base64/getEncoder) bytes))


(defn- snapshot
  [file]
  (paths/check-entry! file :file)
  (when (fs/exists? file)
    {:data (encode (fs/read-all-bytes file))
     :mode (fs/posix->str (fs/posix-file-permissions file))}))


(defn- entry
  [file default-mode {:keys [path bytes exec?]}]
  (let [before (snapshot file)
        mode (or (:mode before) default-mode)
        parents (take-while #(and % (not (fs/exists? %))) (iterate fs/parent (fs/parent file)))]
    {:path path
     :new-dirs (count parents)
     :before before
     :after (when bytes
              {:data (encode bytes)
               :mode (if (nil? exec?)
                       mode
                       (apply str (reduce #(assoc %1 %2 (if exec? \x \-)) (vec mode) [2 5 8])))})}))


(defn- replace!
  [file tmp {:keys [data mode]}]
  (fs/create-dirs (fs/parent file))
  (fs/create-file tmp {:posix-file-permissions "rw-------"})
  (try
    (fs/write-bytes tmp (.decode (Base64/getDecoder) ^String data))
    (fs/set-posix-file-permissions tmp mode)
    (fs/move tmp file {:atomic-move true :replace-existing true})
    (finally
      (fs/delete-if-exists tmp))))


(defn- prune!
  [file root limit]
  (loop [dir (fs/parent file) remaining limit]
    (when (and (pos? remaining) dir (not= dir root))
      (when (and (fs/directory? dir) (empty? (fs/list-dir dir)))
        (fs/delete dir))
      (when-not (fs/exists? dir)
        (recur (fs/parent dir) (dec remaining))))))


(defn- replay!
  [journal root {:keys [project record entries id conflicts]} direction]
  (when-not (and (= project (str root)) (uuid? id) (string? record)
                 (= record (str (store/canonical-dir record)))
                 (vector? entries) (seq entries) (nil? (:path (peek entries))))
    (throw (ex-info "Invalid update journal or changed project or answers path" {})))
  ;; Check every destination before modifying any of them. Only the last
  ;; entry (the answers record) can be outside the project.
  (let [files (conj (mapv #(paths/checked-path root (:path %) :file) (pop entries))
                    (fs/path record))
        current (mapv snapshot files)]
    (doseq [[file actual {:keys [before after]}] (map vector files current entries)]
      (when-not (or (= actual before) (= actual after))
        (throw (ex-info (str "File changed since update started: " file) {}))))
    (doseq [[file actual entry] (map vector files current entries)
            :let [target (direction entry)
                  tmp (fs/path (fs/parent file) (str ".cljgen-" id ".tmp"))]]
      (fs/delete-if-exists tmp)
      (when-not (= actual target)
        (if target
          (replace! file tmp target)
          (fs/delete-if-exists file)))
      (when-not target
        (prune! file root (if (= direction :before) (:new-dirs entry) Long/MAX_VALUE))))
    (fs/delete journal)
    (if (= direction :after) conflicts [])))


(defn commit!
  [journal project-dir changes record-path ^String answers conflicts]
  (let [root (store/canonical-dir project-dir)
        record (store/canonical-dir record-path)
        dir (store/canonical-dir (fs/parent journal))
        tmp (fs/path dir "preparing")
        ;; Capture the process umask for newly generated files, then
        ;; restrict the journal before writing any project data.
        mode (fs/posix->str (fs/posix-file-permissions (fs/create-file tmp)))
        _ (fs/set-posix-file-permissions tmp "rw-------")
        files (mapv #(paths/checked-path root (:path %) :file) changes)
        staged (mapv #(entry %1 mode %2) files changes)
        data {:project (str root) :record (str record) :id (random-uuid)
              :entries (conj staged (entry record "rw-------" {:bytes (.getBytes answers "UTF-8")}))
              :conflicts conflicts}]
    (doseq [file (conj files record)]
      (when (fs/starts-with? file dir)
        (throw (ex-info "Update destination overlaps the update journal" {}))))
    (binding [*print-length* nil *print-level* nil]
      (spit (fs/file tmp) (pr-str data) :encoding "UTF-8"))
    (fs/move tmp journal {:atomic-move true})
    (replay! journal root data :after)))


(defn recover!
  [journal project-dir rollback]
  (paths/check-entry! journal :file)
  (when-not (fs/exists? journal)
    (throw (ex-info "No interrupted update for this project" {})))
  (let [data (try
               (edn/read-string (slurp (fs/file journal) :encoding "UTF-8"))
               (catch Exception e
                 (throw (ex-info "Cannot read update journal" {} e))))]
    (replay! journal (store/canonical-dir project-dir) data (if rollback :before :after))))
