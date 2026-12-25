(ns cljgen.render
  "Render Jinja templates with Jinjava, configured for generating code."
  (:require
    [clojure.string :as string])
  (:import
    (com.hubspot.jinjava
      Jinjava
      JinjavaConfig
      LegacyOverrides)
    (com.hubspot.jinjava.features
      BuiltInFeatures
      FeatureConfig
      FeatureStrategies)
    (com.hubspot.jinjava.interpret
      RenderResult
      TemplateError
      TemplateError$ErrorItem
      TemplateError$ErrorReason
      TemplateError$ErrorType)))


(set! *warn-on-reflection* true)


(defn context-key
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


(def ^:dynamic *allow-unbalanced?*
  "When true, `render` accepts unclosed tokens and comments and end tags
  without a start tag, with Jinjava's output for them."
  false)


(defn- error?
  "True for fatal template errors, undefined variables and unbalanced syntax.
  Jinjava reports unbalanced syntax as a warning, although an unclosed
  comment drops the rest of the template from the output."
  [^TemplateError e]
  (or (= TemplateError$ErrorType/FATAL (.getSeverity e))
      (= TemplateError$ErrorItem/TOKEN (.getItem e))
      (and (not *allow-unbalanced?*)
           (= TemplateError$ErrorItem/TAG (.getItem e))
           (= TemplateError$ErrorReason/SYNTAX_ERROR (.getReason e)))))


(defn render
  "Render Jinja `template` with `context`.
  Throws when the template has errors or uses an undefined variable
  (a missing key or a nil value), naming the variable."
  ([template context] (render template context nil))
  ([^String template context source]
   (let [^RenderResult result (.renderForResult ^Jinjava @jinjava template ^java.util.Map context)
         errors (filterv error? (.getErrors result))]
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
