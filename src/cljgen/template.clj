(ns cljgen.template
  "Read `.cljgen.yml`, resolve parameters and render a template directory
  into files in memory."
  (:require
    [babashka.fs :as fs]
    [cljgen.paths :as paths]
    [cljgen.render :as render]
    [clojure.edn :as edn]
    [clojure.string :as string])
  (:import
    (java.lang
      ProcessBuilder$Redirect)
    (java.nio
      ByteBuffer)
    (java.nio.charset
      CharacterCodingException
      CodingErrorAction
      StandardCharsets)
    (java.nio.file
      FileSystems
      PathMatcher)
    (java.time
      LocalDate)
    (org.yaml.snakeyaml
      LoaderOptions
      Yaml)
    (org.yaml.snakeyaml.constructor
      SafeConstructor)
    (org.yaml.snakeyaml.error
      YAMLException)))


(set! *warn-on-reflection* true)

(def config-file ".cljgen.yml")

(def legacy-answers-file
  "Written into generated directories by older cljgen versions; ignored at
  the root of a template so such a directory can still be a template."
  ".cljgen-answers.edn")


(defn- readable-keyword?
  "True when `k` has no namespace and EDN reads its printed form back."
  [k]
  (and (nil? (namespace k))
       (= k (try
              (edn/read-string (pr-str k))
              (catch RuntimeException _ nil)))))


(defn canonical-key
  "Return the answer key for an EDN parameter key: a keyword in kebab-case,
  so `:repo_name`, `\"repo-name\"` and `:repo-name` are the same parameter.
  Rejects names that an answers record could not hold."
  [k]
  (when-not (or (keyword? k) (symbol? k) (string? k))
    (throw (ex-info (str "Parameter names must be keywords: " (pr-str k)) {:key k})))
  (when (string/blank? (name k))
    (throw (ex-info "Parameter names must not be blank" {:key k})))
  (let [k' (keyword (string/replace (name k) "_" "-"))]
    (when-not (readable-keyword? k')
      (throw (ex-info (str "Invalid parameter name: " (pr-str (name k))) {:key k})))
    k'))


;; .cljgen.yml

(defn- iso-date
  "ISO 8601 form of a YAML timestamp: the date alone at midnight UTC."
  [^java.util.Date date]
  (string/replace (str (.toInstant date)) "T00:00:00Z" ""))


(defn- yaml->clj
  "Convert SnakeYAML data into Clojure data.  Map keys that are simple names
  become keywords, like EDN parameters; other keys are strings."
  [x]
  (cond
    (instance? java.util.Map x) (into {}
                                      (map (fn [[k v]]
                                             (let [k (str (yaml->clj k))]
                                               [(if (re-matches #"[A-Za-z_][A-Za-z0-9_-]*" k) (keyword k) k)
                                                (yaml->clj v)])))
                                      x)
    (instance? java.util.List x) (mapv yaml->clj x)
    (instance? Integer x) (long x)
    (instance? java.util.Date x) (iso-date x)
    (or (string? x) (number? x) (boolean? x) (nil? x)) x
    :else (str x)))


(defn- config-error
  [fmt & args]
  (throw (ex-info (str config-file ": " (apply format fmt args)) {})))


(defn- arg-name
  [arg]
  (when (string/blank? arg)
    (config-error "an arg name must not be blank"))
  (let [k (try
            (canonical-key arg)
            (catch clojure.lang.ExceptionInfo e
              (config-error "%s" (ex-message e))))]
    (when (= :cljgen k)
      (config-error "the argument name cljgen is reserved for built-in variables"))
    k))


(defn- parse-arg
  [arg]
  (cond
    (string? arg) {:name (arg-name arg)}

    (map? arg)
    (let [unknown (remove #{:name :default :description} (keys arg))]
      (when (seq unknown)
        (config-error "unknown arg key %s (expected name, default, description)" (name (first unknown))))
      (when-not (string? (:name arg))
        (config-error "every arg needs a name: %s" (pr-str arg)))
      (cond-> {:name (arg-name (:name arg))}
        (some? (:default arg)) (assoc :default (:default arg))
        (:description arg) (assoc :description (str (:description arg)))))

    :else (config-error "an arg must be a name or a map with name: %s" (pr-str arg))))


(defn- parse-task
  [task]
  (cond
    (string? task) task
    (and (vector? task) (seq task) (every? string? task)) task
    :else (config-error "a task must be a command string or a list of strings: %s" (pr-str task))))


(defn parse-config
  "Parse the contents of `.cljgen.yml`.
  Returns `{:args [{:name kw :default? :description?}] :copy [glob] :tasks [task]}`."
  [^String s]
  (let [opts (doto (LoaderOptions.) (.setAllowDuplicateKeys false))
        data (try
               (yaml->clj (.load (Yaml. (SafeConstructor. opts)) s))
               (catch YAMLException e
                 (config-error "invalid YAML: %s" (ex-message e))))]
    (when-not (or (nil? data) (map? data))
      (config-error "expected a map with args, copy and tasks"))
    (let [unknown (remove #{:args :copy :tasks} (keys data))]
      (when (seq unknown)
        (config-error "unknown key %s (expected args, copy, tasks)" (name (first unknown)))))
    (doseq [k [:args :copy :tasks]]
      (when-not (or (nil? (k data)) (vector? (k data)))
        (config-error "%s must be a list" (name k))))
    (when-not (every? string? (:copy data))
      (config-error "copy must be a list of glob strings"))
    (let [args (mapv parse-arg (:args data))]
      (reduce (fn [seen {:keys [name]}]
                (when (contains? seen name)
                  (config-error "duplicate arg %s" name))
                (conj seen name))
              #{}
              args)
      {:args args
       :copy (vec (:copy data))
       :tasks (mapv parse-task (:tasks data))})))


(defn load-config
  "Read `.cljgen.yml` from `template-dir`."
  [template-dir]
  (let [f (paths/checked-path template-dir config-file :file)]
    (when-not (fs/regular-file? f)
      (throw (ex-info (str "Template not found: " template-dir) {:dir (str template-dir)})))
    (try
      (parse-config (slurp (fs/file f) :encoding "UTF-8"))
      (catch clojure.lang.ExceptionInfo e
        (throw (ex-info (str template-dir "/" (ex-message e)) {:dir (str template-dir)} e))))))


;; Parameters

(defn canonical-params
  "Rename the top-level keys of `params` with `canonical-key`."
  [params]
  (when-not (map? params)
    (throw (ex-info (str "Parameters must be an EDN map: " (pr-str params)) {:params params})))
  (reduce-kv (fn [acc k v]
               (let [k' (canonical-key k)]
                 (when (contains? acc k')
                   (throw (ex-info (format "Duplicate parameter: %s" k') {:key k})))
                 (assoc acc k' v)))
             {}
             params))


(defn builtins
  "Built-in variables, available in templates as `cljgen.<name>`."
  ([] (builtins (LocalDate/now)))
  ([^LocalDate date]
   {:year (.getYear date)
    :date (str date)}))


(defn context
  "Jinja context for `answers` and `builtins`."
  [answers builtins]
  (when (contains? answers :cljgen)
    (throw (ex-info "The parameter name cljgen is reserved for built-in variables" {})))
  (assoc (render/template-context answers) "cljgen" (render/template-context builtins)))


(defn resolve-answers
  "Return every answer for `config`: the given `params`, then the default of
  each declared arg that has no value.  String defaults are templates that
  can use the args before them.  Throws naming every missing arg."
  [config params builtins]
  (let [params (canonical-params params)
        declared (set (map :name (:args config)))
        missing (filter #(and (nil? (get params (:name %))) (nil? (:default %))) (:args config))]
    (when (seq missing)
      (throw (ex-info (str "Missing parameters: "
                           (string/join ", " (map (fn [{:keys [name description]}]
                                                    (cond-> (str name)
                                                      description (str " (" description ")")))
                                                  missing)))
                      {:missing (mapv :name missing)})))
    {:answers (reduce (fn [answers {:keys [name default]}]
                        (cond
                          (some? (get answers name)) answers
                          (string? default) (assoc answers name
                                                   (render/render default (context answers builtins)
                                                                  (str "the default of " (clojure.core/name name))))
                          :else (assoc answers name default)))
                      params
                      (:args config))
     :undeclared (if (seq declared) (vec (remove declared (keys params))) [])}))


;; Files

(defn text?
  "True when `bytes` is valid UTF-8 without NUL bytes.  Only such files are
  rendered; everything else is copied byte for byte."
  [^bytes bytes]
  (and (loop [i 0]
         (cond
           (= i (alength bytes)) true
           (zero? (aget bytes i)) false
           :else (recur (inc i))))
       (try
         (-> StandardCharsets/UTF_8
             .newDecoder
             (.onMalformedInput CodingErrorAction/REPORT)
             (.onUnmappableCharacter CodingErrorAction/REPORT)
             (.decode (ByteBuffer/wrap bytes)))
         true
         (catch CharacterCodingException _ false))))


(defn- glob-matcher
  [globs]
  (let [matchers (mapv (fn [glob]
                         (try
                           (.getPathMatcher (FileSystems/getDefault) (str "glob:" glob))
                           (catch IllegalArgumentException e
                             (config-error "invalid copy glob %s: %s" (pr-str glob) (ex-message e)))))
                       globs)]
    (fn [relative-path]
      (let [p (fs/path relative-path)]
        (boolean (some #(.matches ^PathMatcher % p) matchers))))))


(defn- output-path
  "Render a template-relative path.  Returns nil when the result is empty or
  has an empty segment, which skips the file."
  [relative-path ctx]
  (let [rendered (render/render relative-path ctx relative-path)
        segments (string/split rendered #"/" -1)]
    (cond
      (some #{"." ".."} segments)
      (throw (ex-info (format "%s renders to %s, which leaves the output directory" relative-path rendered)
                      {:path relative-path}))

      (some paths/git-metadata? segments)
      (throw (ex-info (format "%s renders into Git metadata: %s" relative-path rendered)
                      {:path relative-path}))

      (some string/blank? segments) nil

      :else (do (paths/relative-path! rendered) rendered))))


(defn- template-files
  "Template-relative paths (with `/`) of the files in `template-dir`."
  [template-dir]
  (->> (paths/walk-files template-dir true)
       (map #(string/join "/" (map str (fs/relativize template-dir %))))
       (remove #{config-file legacy-answers-file})
       sort))


(defn render-files
  "Render every file of `template-dir` in memory.
  Returns `{source-path {:path output-path :bytes bytes :exec? bool}}`,
  keyed by the unrendered template-relative path.  Files whose path renders
  empty are left out."
  [template-dir config ctx]
  (let [copy? (glob-matcher (:copy config))
        files (into (sorted-map)
                    (keep (fn [relative-path]
                            (when-let [out (output-path relative-path ctx)]
                              (let [f (fs/file template-dir relative-path)
                                    bytes (fs/read-all-bytes f)]
                                [relative-path
                                 {:path out
                                  :bytes (if (or (copy? relative-path) (not (text? bytes)))
                                           bytes
                                           (.getBytes ^String (render/render (String. ^bytes bytes StandardCharsets/UTF_8)
                                                                             ctx relative-path)
                                                      StandardCharsets/UTF_8))
                                  :exec? (fs/executable? f)}]))))
                    (template-files template-dir))]
    (doseq [[out sources] (group-by (comp :path val) files)
            :when (< 1 (count sources))]
      (throw (ex-info (format "%s all render to %s" (string/join ", " (map key sources)) out)
                      {:path out})))
    (let [outputs (into #{} (map :path) (vals files))]
      (doseq [out (sort outputs)
              :let [segments (string/split out #"/")]
              n (range 1 (count segments))
              :let [parent (string/join "/" (take n segments))]
              :when (contains? outputs parent)]
        (throw (ex-info (format "Output paths conflict: %s is a file and a parent of %s" parent out)
                        {:path out}))))
    files))


;; Tasks

(defn- shell-quote
  [s]
  (if (re-matches #"[A-Za-z0-9_@%+=:,./-]+" s)
    s
    (str "'" (string/replace s "'" "'\\''") "'")))


(defn render-tasks
  "Render the tasks of `config`.  A string runs with `sh -c`; a list is the
  argument vector, each element rendered on its own, without a shell.
  Returns `[{:display string :argv [string]}]`."
  [config ctx]
  (vec (map-indexed
         (fn [i task]
           (let [source (str "task " (inc i))]
             (if (string? task)
               (let [cmd (render/render task ctx source)]
                 {:display cmd :argv ["sh" "-c" cmd]})
               (let [argv (mapv #(render/render % ctx source) task)]
                 {:display (string/join " " (map shell-quote argv)) :argv argv}))))
         (:tasks config))))


(defn run-task!
  "Run a rendered task in `dir` with cljgen's stdout and stderr and no
  stdin, so a task cannot wait for input.  Throws when it cannot start or
  exits non-zero."
  [{:keys [display argv]} dir]
  (let [^Process p (try
                     (-> (ProcessBuilder. ^java.util.List argv)
                         (.directory (fs/file dir))
                         (.inheritIO)
                         (.redirectInput (ProcessBuilder$Redirect/from (fs/file "/dev/null")))
                         (.start))
                     (catch java.io.IOException e
                       (throw (ex-info (format "Task failed to start: %s: %s" display (ex-message e)) {}))))
        exit (.waitFor p)]
    (when-not (zero? exit)
      (throw (ex-info (format "Task failed with exit code %d: %s" exit display) {:exit exit})))))
