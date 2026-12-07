(ns fress.clojurific-runner
  (:require [cljs.test :refer-macros [run-tests]]
            [fress.roundtrip-test]
            [fress.impl.bigint-test]
            [fress.impl.hopmap-test]
            [fress.impl.raw-test]))

(enable-console-print!)

(defn -main []
  (run-tests
   'fress.roundtrip-test
   'fress.impl.bigint-test
   'fress.impl.hopmap-test
   'fress.impl.raw-test))

(-main)
