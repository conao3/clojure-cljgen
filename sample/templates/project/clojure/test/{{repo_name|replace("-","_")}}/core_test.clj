(ns {{ repo_name }}.core-test
  (:require
    [clojure.test :as t]
    [{{ repo_name }}.core :as core]))


(t/deftest main-prints-a-greeting
  (t/is (= "Hello, world!\n" (with-out-str (core/-main)))))
