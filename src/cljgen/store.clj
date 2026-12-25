(ns cljgen.store
  "Where answers records live: one EDN file per generated directory and
  template, under the user's state directory, never in the generated
  directory."
  (:require
    [babashka.fs :as fs]
    [cljgen.paths :as paths]
    [clojure.string :as string]))


(set! *warn-on-reflection* true)


(defn default-state-dir
  "$CLJGEN_STATE_DIR, else $XDG_STATE_HOME/cljgen, else ~/.local/state/cljgen."
  ([home] (default-state-dir home (System/getenv)))
  ([home env]
   (or (paths/env-value env "CLJGEN_STATE_DIR")
       (str (fs/path (or (paths/xdg-value env "XDG_STATE_HOME")
                         (str (fs/path home ".local" "state")))
                     "cljgen")))))


(defn canonical-dir
  "Return the absolute, normalized `dir` with symbolic links resolved.  The
  directory need not exist yet: links are resolved in its longest existing
  ancestor."
  [dir]
  (let [p (.normalize ^java.nio.file.Path (fs/absolutize dir))]
    (loop [existing p
           rest-parts ()]
      (cond
        (nil? existing) p

        (fs/exists? existing)
        (reduce fs/path (fs/real-path existing) rest-parts)

        :else
        (recur (fs/parent existing) (cons (str (fs/file-name existing)) rest-parts))))))


(defn project-key
  "Return the record key of the generated directory `dir`: its canonical
  path relative to the canonical `home` (`\"\"` for `home` itself) when it is
  inside `home`, otherwise its absolute canonical path.  Relative keys make
  records portable between hosts with the same layout under $HOME."
  [home dir]
  (let [dir (canonical-dir dir)
        home (canonical-dir home)]
    (if (fs/starts-with? dir home)
      (string/join "/" (remove #{""} (map str (fs/relativize home dir))))
      (str dir))))


(defn- key-dir
  "Directory holding the records of `key`: `answers/home/<relative path>`
  or `answers/abs/<absolute path>`."
  [state-dir key]
  (let [abs? (string/starts-with? key "/")
        parts (remove #{""} (string/split key #"/"))]
    (apply fs/path state-dir "answers" (if abs? "abs" "home") parts)))


(defn- record-file-name
  "File name of a template's record.  `/` in the template name is written
  `%2F` (and `%` is written `%25`), so a template name never adds
  directories that could be confused with a generated directory."
  [template]
  (str (-> template
           (string/replace "%" "%25")
           (string/replace "/" "%2F"))
       ".edn"))


(defn record-template
  "Return the template name of the record file `path`."
  [path]
  (let [n (str (fs/file-name path))]
    (-> (subs n 0 (- (count n) (count ".edn")))
        (string/replace "%2F" "/")
        (string/replace "%25" "%"))))


(defn record-path
  "Path of the record for `template` generated into the directory with `key`."
  [state-dir key template]
  (fs/path (key-dir state-dir key) (record-file-name template)))


(defn project-records
  "Return `{:dir <directory searched> :paths [record paths]}` for `key`."
  [state-dir key]
  (let [dir (key-dir state-dir key)]
    {:dir (str dir)
     :paths (if (fs/directory? dir)
              (->> (fs/list-dir dir)
                   (filter #(and (fs/regular-file? %) (string/ends-with? (str (fs/file-name %)) ".edn")))
                   (map str)
                   sort
                   vec)
              [])}))


(defn all-records
  "Return the paths of every record under `state-dir`, sorted."
  [state-dir]
  (let [dir (fs/path state-dir "answers")]
    (if (fs/directory? dir)
      (->> (fs/glob dir "**.edn" {:hidden true})
           (filter fs/regular-file?)
           (map str)
           sort
           vec)
      [])))
