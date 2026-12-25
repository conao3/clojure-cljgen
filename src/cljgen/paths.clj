(ns cljgen.paths
  "Check template and project paths before reading or writing files."
  (:require
    [babashka.fs :as fs]
    [clojure.string :as string])
  (:import
    (java.nio.file
      InvalidPathException)
    (java.nio.file.attribute
      BasicFileAttributes)))


(set! *warn-on-reflection* true)


(defn env-value
  "Value of the variable `k` in `env`; nil when unset or empty."
  [env k]
  (not-empty (get env k)))


(defn xdg-value
  "Value of an XDG base directory variable.  The XDG specification says to
  ignore empty and relative values."
  [env k]
  (when-let [dir (env-value env k)]
    (when (fs/absolute? dir)
      dir)))


(defn git-metadata?
  [segment]
  (.equalsIgnoreCase ".git" (str segment)))


(defn relative-path!
  "Return the components of a nonempty relative path without dot segments."
  [path]
  (let [segments (string/split path #"/" -1)]
    (try
      (when (or (some #(or (string/blank? %) (#{"." ".."} %) (git-metadata? %)) segments)
                (fs/absolute? path)
                (not= (count segments) (.getNameCount ^java.nio.file.Path (fs/path path))))
        (throw (ex-info (str "Invalid relative path: " (pr-str path)) {:path path})))
      (catch InvalidPathException e
        (throw (ex-info (str "Invalid relative path: " (pr-str path)) {:path path} e))))
    segments))


(defn check-directory!
  "Refuse an existing non-directory at or above an explicitly chosen root."
  [root]
  (loop [path (fs/absolutize root)]
    (when path
      (if (fs/exists? path {:nofollow-links true})
        (when-not (fs/directory? path)
          (throw (ex-info (str "Not a directory: " path) {:path (str path)})))
        (recur (fs/parent path))))))


(defn check-entry!
  "Reject links and entries of the wrong type; missing entries are allowed."
  [f kind]
  (when (fs/exists? f {:nofollow-links true})
    (cond
      (fs/sym-link? f)
      (throw (ex-info (str "Refusing symbolic link: " f) {:path (str f)}))

      (not ((case kind :file fs/regular-file? :directory fs/directory?) f))
      (throw (ex-info (str "Not a " (if (= kind :file) "regular file" "directory") ": " f)
                      {:path (str f)})))))


(defn checked-path
  "Resolve a validated relative path, without following links below root."
  [root relative kind]
  (let [parts (relative-path! relative)]
    (reduce (fn [parent [i part]]
              (let [f (fs/path parent part)]
                (check-entry! f (if (= i (dec (count parts))) kind :directory))
                f))
            (fs/path root)
            (map-indexed vector parts))))


(defn- existing-ancestor
  "The nearest existing path at or above `f`."
  [f]
  (first (filter #(fs/exists? % {:nofollow-links true})
                 (take-while some? (iterate fs/parent (fs/absolutize f))))))


(defn- check-permission!
  [existing f]
  (when-not (and (fs/writable? existing)
                 (or (not (fs/directory? existing)) (fs/executable? existing)))
    (throw (ex-info (format "Cannot write %s: no write permission for %s" f existing)
                    {:path (str f)}))))


(defn check-writable!
  "Refuse a file that cannot be overwritten, or created below its nearest
  existing directory."
  [f]
  (check-permission! (existing-ancestor f) f))


(defn check-deletable!
  "Refuse an existing file whose directory does not allow removing it."
  [f]
  (when (fs/exists? f {:nofollow-links true})
    (let [dir (fs/parent (fs/absolutize f))]
      (check-permission! dir dir))))


(defn walk-files
  "Return regular files without descending into Git metadata or following links.
  When reject-links? is true, fail rather than silently skip links and special files."
  [root reject-links?]
  (let [files (volatile! [])
        fail (fn [_ error] (throw error))]
    (fs/walk-file-tree
      root
      {:pre-visit-dir (fn [dir _]
                        (if (git-metadata? (fs/file-name dir)) :skip-subtree :continue))
       :visit-file (fn [file ^BasicFileAttributes attrs]
                     (when-not (git-metadata? (fs/file-name file))
                       (cond
                         (.isRegularFile attrs) (vswap! files conj file)
                         reject-links? (check-entry! file :file)))
                     :continue)
       :visit-file-failed fail
       :post-visit-dir (fn [dir error]
                         (when error (fail dir error))
                         :continue)})
    @files))
