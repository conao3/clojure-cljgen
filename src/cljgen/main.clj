(ns cljgen.main
  (:require
   [babashka.cli :as cli]
   [babashka.fs :as fs]
   [clojure.string :as string]
   [clojure.tools.logging :as log]
   [clojure.edn :as edn])
  (:import
   (com.hubspot.jinjava Jinjava JinjavaConfig LegacyOverrides)
   (com.hubspot.jinjava.features BuiltInFeatures FeatureConfig FeatureStrategies)
   (com.hubspot.jinjava.interpret RenderResult TemplateError TemplateError$ErrorItem TemplateError$ErrorType))
  (:gen-class))

(set! *warn-on-reflection* true)

;;;; Jinjava

(defn- context-key
  "Return the Jinja variable name for an EDN map key.
  Keywords, symbols and strings become snake_case strings: `:repo-name` -> `repo_name`."
  [k]
  (if (or (keyword? k) (symbol? k) (string? k))
    (string/replace (name k) "-" "_")
    k))

(defn template-context
  "Convert EDN template parameters into a Jinja context.
  Map keys are renamed with `context-key` at every level."
  [params]
  (cond
    (map? params)
    (reduce-kv (fn [acc k v]
                 (let [k' (context-key k)]
                   (when (contains? acc k')
                     (throw (ex-info (format "Duplicate template variable: %s" k')
                                     {:key k :variable k'})))
                   (assoc acc k' (template-context v))))
               {}
               params)

    (sequential? params) (mapv template-context params)
    (set? params) (set (map template-context params))
    :else params))

(def ^:private jinjava
  ;; Created lazily so the native image builds it at run time.
  (delay
    (Jinjava. (-> (JinjavaConfig/newBuilder)
                  ;; Fail when an expression evaluates to an unknown value
                  ;; (`{{ x }}`, `{{ m.missing }}`, an unknown filter) ...
                  (.withFailOnUnknownTokens true)
                  ;; ... and report every undefined variable, including those
                  ;; inside larger expressions (`{{ x ~ '.core' }}`).  `render`
                  ;; turns these warnings into errors.
                  (.withFeatureConfig
                   (-> (FeatureConfig/newBuilder)
                       (.add BuiltInFeatures/OUTPUT_UNDEFINED_VARIABLES_ERROR FeatureStrategies/ACTIVE)
                       (.build)))
                  (.withTrimBlocks true)
                  (.withLstripBlocks true)
                  (.withKeepTrailingNewline true)
                  ;; Never re-render output that contains `{{`, such as a
                  ;; parameter value or a `${{ ... }}` string literal.
                  (.withNestedInterpretationEnabled false)
                  ;; Jinja2 semantics that Jinjava only enables on request:
                  ;; `{{-`/`-}}` and `{#-`/`-#}` trimming, `{{ -1 }}` as a
                  ;; negative number, `for k in dict` over keys, etc.
                  (.withLegacyOverrides
                   (-> (LegacyOverrides/newBuilder)
                       (.withUseTrimmingForNotesAndExpressions true)
                       (.withParseWhitespaceControlStrictly true)
                       (.withAllowAdjacentTextNodes true)
                       (.withIterateOverMapKeys true)
                       (.withUseNaturalOperatorPrecedence true)
                       (.withEvaluateMapKeys true)
                       (.withHandleBackslashInQuotesOnly true)
                       (.withKeepNullableLoopValues true)
                       (.build)))
                  (.build)))))

(defn- error?
  "True for fatal template errors and for undefined variables."
  [^TemplateError e]
  (or (= TemplateError$ErrorType/FATAL (.getSeverity e))
      (= TemplateError$ErrorItem/TOKEN (.getItem e))))

(defn render
  "Render Jinja `template` with `context`.
  Throws when the template has errors or uses an undefined variable
  (a missing key or a nil value), naming the variable."
  ([template context] (render template context nil))
  ([^String template context source]
   (let [^RenderResult result (.renderForResult ^Jinjava @jinjava template ^java.util.Map context)
         errors (filter error? (.getErrors result))]
     (when (seq errors)
       (throw (ex-info (->> errors
                            (map (fn [^TemplateError e]
                                   (format "Template error%s (line %d): %s"
                                           (if source (str " in " source) "")
                                           (.getLineno e)
                                           (.getMessage e))))
                            distinct
                            (string/join "\n"))
                       {:source source})))
     (.getOutput result))))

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
