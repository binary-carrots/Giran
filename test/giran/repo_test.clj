(ns giran.repo-test
  (:require [clojure.test :refer [deftest is testing]]
            [giran.repo :as repo]))

(def path ["test/fixtures"])

(defn- load-ui [] (repo/load "Ui-1.0" {:path path}))

(deftest loading
  (testing "includes are followed"
    (let [r (load-ui)]
      (is (= #{"Ui" "Base"} (set (keys (:namespaces r)))))
      (is (repo/lookup r "Base.Object"))
      (is (= "Ui.Widget" (:qname (repo/lookup r "Ui.Widget"))))
      (is (= "Ui" (:namespace (repo/lookup r "Ui.Widget"))))))
  (testing "a spec as a map, several at once, the same namespace twice"
    (is (= #{"Ui" "Base"}
           (set (keys (:namespaces (repo/load [{:name "Ui" :version "1.0"} "Base-1.0"]
                                              {:path path})))))))
  (testing "not found"
    (let [e (try (repo/load "Nope-1.0" {:path path}) nil (catch Exception e e))]
      (is (= :giran/not-found (:kind (ex-data e))))
      (is (= "Nope-1.0" (:namespace (ex-data e)))))
    (let [e (try (repo/load "Broken-1.0" {:path path :strict? true}) nil (catch Exception e e))]
      (is (= :giran/not-found (:kind (ex-data e))))
      (is (= "Broken-1.0" (:included-by (ex-data e))) "names who wanted it")))
  (testing "a missing include is listed, not thrown"
    (let [r (repo/load "Broken-1.0" {:path path})]
      (is (= [{:namespace "Missing-9.0" :included-by "Broken-1.0"}] (:missing r)))
      (is (= ["Broken"] (keys (:namespaces r)))))
    (is (= [] (:missing (load-ui)))))
  (testing "two versions of one namespace"
    (let [e (try (repo/load ["Ui-1.0" "Old-1.0"] {:path path}) nil (catch Exception e e))]
      (is (= :giran/version-conflict (:kind (ex-data e))))
      (is (= #{"1.0" "2.0"} (set (:versions (ex-data e))))))))

(deftest qualified-names
  (let [w (repo/lookup (load-ui) "Ui.Widget")]
    (is (= "Base.Object" (:parent w)) "already qualified, kept")
    (is (= ["Ui.Accessible"] (:implements w)) "qualified by its namespace"))
  (is (= ["Base.Object"] (:prerequisites (repo/lookup (load-ui) "Base.Named")))))

(deftest inheritance
  (let [r (load-ui)]
    (is (= ["Ui.Widget" "Base.Object"] (repo/parent-chain r "Ui.Box")))
    (is (= ["Ui.Accessible" "Base.Named"] (repo/interfaces r "Ui.Box"))
        "a parent's interfaces, and the interfaces those require")
    (is (= ["Base.Named"] (repo/interfaces r "Ui.Accessible")))
    (is (repo/is-a? r "Ui.Box" "Ui.Box"))
    (is (repo/is-a? r "Ui.Box" "Ui.Widget"))
    (is (repo/is-a? r "Ui.Box" "Base.Object"))
    (is (repo/is-a? r "Ui.Box" "Base.Named"))
    (is (not (repo/is-a? r "Ui.Box" "Ui.Button")))
    (is (not (repo/is-a? r "Ui.Box" "Nope.Thing")))))

(deftest members
  (let [r (load-ui)]
    (testing "own, then parents', then interfaces'"
      (is (= ["orientation" "visible" "name" "role" "label"]
             (map :name (repo/properties r "Ui.Box")))))
    (testing "the nearest declaration wins"
      (is (= "Ui.Widget" (:owner (repo/property r "Ui.Box" "name"))))
      (is (false? (:writable? (repo/property r "Ui.Box" "name")))))
    (testing "owners and qualified types"
      (let [o (repo/property r "Ui.Box" "orientation")]
        (is (= "Ui.Box" (:owner o)))
        (is (= "Ui.Orientation" (:type-qname o)))
        (is (= ["horizontal" "vertical"]
               (map :nick (:members (repo/lookup r (:type-qname o)))))))
      (is (= "Ui.Role" (:type-qname (repo/property r "Ui.Box" "role"))))
      (is (= "Base.Named" (:owner (repo/property r "Ui.Box" "label"))))
      (is (= "gboolean" (:type-qname (repo/property r "Ui.Box" "visible")))))
    (testing "names are exact"
      (is (nil? (repo/property r "Ui.Box" "Orientation")))
      (is (nil? (repo/property r "Ui.Box" "nope"))))
    (testing "signals"
      (is (= ["clicked" "notify"] (map :name (repo/signals r "Ui.Button"))))
      (is (= "Base.Object" (:owner (repo/signal r "Ui.Button" "notify")))))))

(deftest search-path
  (let [p (repo/search-path)]
    (is (vector? p))
    (is (some #{"/usr/share/gir-1.0"} p))
    (is (= p (distinct p)))))

(deftest system-gtk
  ;; only where GTK 4's GIR file is installed; then it must load
  (when (some #(try (slurp (str % "/Gtk-4.0.gir")) true (catch Exception _ false))
              (repo/search-path))
    (let [r (repo/load ["Gtk-4.0"])]
    (is (repo/is-a? r "Gtk.Button" "Gtk.Widget"))
    (is (repo/is-a? r "Gtk.Button" "GObject.Object"))
    (is (= "Gtk.Accessible" (:owner (repo/property r "Gtk.Button" "accessible-role"))))
    (is (= "Gtk.Orientation" (:type-qname (repo/property r "Gtk.Box" "orientation"))))
    (is (= "Gtk.Button" (:owner (repo/signal r "Gtk.Button" "clicked")))))))
