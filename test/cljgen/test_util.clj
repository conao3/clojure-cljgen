(ns cljgen.test-util
  (:require
    [babashka.fs :as fs]
    [cljgen.git :as git]
    [cljgen.main :as main]
    [clojure.string :as string]))


(defn git!
  "Run git in `dir` without the user's configuration and return stdout."
  [dir & args]
  (let [{:keys [exit out err]}
        (git/run (concat ["git" "-c" "user.name=cljgen-test" "-c" "user.email=test@example.com"
                          "-c" "commit.gpgsign=false" "-c" "tag.gpgsign=false"
                          "-c" "init.defaultBranch=main" "-c" "core.hooksPath=/dev/null"]
                         args)
                 :dir (str dir)
                 :env {"GIT_CONFIG_GLOBAL" "/dev/null" "GIT_CONFIG_NOSYSTEM" "1"})]
    (when-not (zero? exit)
      (throw (ex-info (str "git " (string/join " " args) ": " err) {})))
    (string/trim (String. ^bytes out "UTF-8"))))


(defn write!
  "Write `files` (`{relative-path content}`, content a string or bytes) under
  `dir`.  A nil content deletes the file."
  [dir files]
  (doseq [[path content] files
          :let [f (fs/path dir path)]]
    (if (nil? content)
      (fs/delete-if-exists f)
      (do (fs/create-dirs (fs/parent f))
          (if (string? content)
            (spit (fs/file f) content)
            (fs/write-bytes f content))))))


(defn commit!
  "Stage everything in `dir`, commit and return the commit SHA."
  [dir message]
  (git! dir "add" "-A")
  (git! dir "commit" "-q" "--allow-empty" "-m" message)
  (git! dir "rev-parse" "HEAD"))


(defn init-repo!
  [dir]
  (fs/create-dirs dir)
  (git! dir "init" "-q"))


(defn cli
  "Run the CLI in-process with `cache-dir` for fetched repositories.
  Returns `{:exit :out :err}`."
  [cache-dir & args]
  (let [err (java.io.StringWriter.)
        out (java.io.StringWriter.)
        exit (binding [*out* out *err* err main/*cache-dir* (str cache-dir)]
               (main/run args))]
    {:exit exit :out (str out) :err (str err)}))


(defn slurp-in
  [dir path]
  (let [f (fs/path dir path)]
    (when (fs/exists? f)
      (slurp (fs/file f)))))


(defn with-temp-dir
  "Call `f` with a new temporary directory and delete it afterwards."
  [f]
  (let [dir (fs/create-temp-dir {:prefix "cljgen-test"})]
    (try
      (f dir)
      (finally
        (fs/delete-tree dir)))))
