(ns giran.test-runner
  (:require [clojure.test :as test]
            [giran.gir-test]
            [giran.repo-test]))

(defn -main [& _]
  (let [r (test/run-tests 'giran.gir-test 'giran.repo-test)]
    (when (pos? (+ (:fail r) (:error r)))
      (System/exit 1))))
