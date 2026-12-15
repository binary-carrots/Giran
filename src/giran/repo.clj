(ns giran.repo
  "Namespaces loaded together, and lookups across them.

  giran.gir reads one .gir file. A GTK type's family spans several: a
  Gtk.Button is a Gtk.Widget, which is a GObject.InitiallyUnowned, and it
  implements Gtk.Accessible. `load` reads the namespaces asked for and every
  namespace they include, and indexes their types by qualified name:

      (def r (repo/load [\"Gtk-4.0\" \"Adw-1\"]))
      (repo/is-a? r \"Gtk.Button\" \"Gtk.Widget\")          ;=> true
      (repo/property r \"Gtk.Button\" \"accessible-role\")  ; from Gtk.Accessible
      ;=> {:name \"accessible-role\" ... :owner \"Gtk.Accessible\"
      ;    :type-qname \"Gtk.AccessibleRole\"}

  A repo is plain data:

      {:namespaces {\"Gtk\" <giran.gir namespace> ...}
       :index      {\"Gtk.Button\" <type, with :namespace and :qname> ...}
       :missing    [{:namespace \"cairo-1.0\" :included-by \"Gdk-4.0\"}]}

  In the index, :parent, :implements and :prerequisites are qualified
  (\"Gtk.Widget\", not \"Widget\"). Names are compared as GIR spells them;
  nothing is normalized.

  Errors are ex-info with :kind :giran/not-found or
  :giran/version-conflict."
  (:refer-clojure :exclude [load])
  (:require [clojure.string :as str]
            [giran.gir :as gir]))

;; ---------------------------------------------------------------------------
;; Finding files

(defn- trim-slash [d] (str/replace d #"/+$" ""))

(defn- env-dirs [v]
  (remove str/blank? (str/split (or v "") #":")))

(defn search-path
  "Directories searched for .gir files, in order, as GObject Introspection
  searches them: GI_GIRDIR (colon-separated), gir-1.0 under each of
  XDG_DATA_DIRS (default /usr/local/share:/usr/share), then the usual
  system directories. Pass :path to `load` to search others, a vendored
  copy for instance."
  []
  (->> (concat (env-dirs (System/getenv "GI_GIRDIR"))
               (map #(str (trim-slash %) "/gir-1.0")
                    (env-dirs (or (System/getenv "XDG_DATA_DIRS") "/usr/local/share:/usr/share")))
               ["/usr/share/gir-1.0" "/usr/lib64/gir-1.0" "/usr/lib/x86_64-linux-gnu/gir-1.0"
                "/usr/lib/gir-1.0"])
       (map trim-slash)
       distinct
       vec))

(defonce ^:private parsed (atom {}))

(defn clear-cache!
  "Forgets the files parsed so far. `load` parses each file once per
  process (Gtk-4.0.gir takes most of a second); a long-running reader, an
  editor's language server, calls this when the files change."
  []
  (reset! parsed {}))

(defn- read-gir
  "The parsed namespace `file-name` (\"Gtk-4.0\") from the first directory
  of `path` that has it, or nil."
  [path file-name]
  (some (fn [d]
          (let [f (str d "/" file-name ".gir")]
            (or (get @parsed f)
                (when-let [text (try (slurp f) (catch Exception _ nil))]
                  (let [g (gir/parse-string text)]
                    (swap! parsed assoc f g)
                    g)))))
        path))

(defn- spec->file [spec]
  (if (map? spec) (str (:name spec) "-" (:version spec)) spec))

;; ---------------------------------------------------------------------------
;; Building

(defn qualify
  "`n` qualified by namespace `ns-name` unless it already is: \"Widget\" in
  Gtk is \"Gtk.Widget\"."
  [ns-name n]
  (when n
    (if (str/includes? n ".") n (str ns-name "." n))))

(defn- index-entry [ns-name t]
  (cond-> (assoc t :namespace ns-name :qname (qualify ns-name (:name t)))
    (:parent t)        (update :parent #(qualify ns-name %))
    (:implements t)    (update :implements #(mapv (partial qualify ns-name) %))
    (:prerequisites t) (update :prerequisites #(mapv (partial qualify ns-name) %))))

(defn from-girs
  "A repo of parsed namespaces (giran.gir/parse-file or parse-string), for
  callers that read the files themselves. Includes are not followed."
  [girs]
  {:namespaces (into {} (map (juxt :name identity)) girs)
   :index      (into {} (for [g girs, t (gir/all-types g)
                              :let [e (index-entry (:name g) t)]]
                          [(:qname e) e]))})

(defn load
  "Loads the namespaces in `specs` and every namespace they include,
  transitively, into a repo. A spec is a file name, \"Gtk-4.0\", or
  {:name \"Gtk\" :version \"4.0\"}; one spec alone may be given without a
  vector.

  Throws :giran/not-found when a namespace asked for is in none of the
  directories, and :giran/version-conflict when two versions of one
  namespace are needed (Gtk 3.0 and 4.0). An included namespace that is
  missing is listed under :missing instead: some systems ship a library's
  typelib without its .gir (openSUSE's cairo-1.0, which Gdk includes), and
  its types are rarely the ones asked about.

  Options:
    :path     the directories to search (default `search-path`)
    :strict?  throw :giran/not-found for a missing include too"
  ([specs] (load specs {}))
  ([specs {:keys [path strict?] :or {path (search-path)}}]
   (loop [todo    (mapv (fn [s] [(spec->file s) nil])
                        (if (or (string? specs) (map? specs)) [specs] specs))
          loaded  {}                      ; name -> parsed namespace
          missing []]
     (if-let [[file wanted-by] (first todo)]
       (let [g    (read-gir path file)
             have (some->> g :name (get loaded))]
         (cond
           (and (nil? g) wanted-by (not strict?))
           (recur (subvec todo 1) loaded
                  (cond-> missing
                    (not-any? #(= file (:namespace %)) missing)
                    (conj {:namespace file :included-by wanted-by})))

           (nil? g)
           (throw (ex-info (str "No " file ".gir in " (str/join ", " path)
                                (when wanted-by (str " (included by " wanted-by ")")))
                           {:kind :giran/not-found :namespace file
                            :included-by wanted-by :path path}))

           (nil? have)
           (recur (into (subvec todo 1)
                        (map (fn [i] [(spec->file i) file]))
                        (:includes g))
                  (assoc loaded (:name g) g)
                  missing)

           (= (:version have) (:version g))
           (recur (subvec todo 1) loaded missing)

           :else
           (throw (ex-info (str "Both " (:name g) " " (:version have) " and "
                                (:version g) " are needed"
                                (when wanted-by (str " (" (:version g) " by " wanted-by ")")))
                           {:kind :giran/version-conflict :namespace (:name g)
                            :versions [(:version have) (:version g)]
                            :included-by wanted-by}))))
       (assoc (from-girs (vals loaded)) :missing missing)))))

;; ---------------------------------------------------------------------------
;; Lookups

(defn lookup
  "The type `qname` (\"Gtk.Button\"), or nil."
  [repo qname]
  (get-in repo [:index qname]))

(defn qualify-type
  "The qualified name of type name `n` as namespace `ns-name` writes it:
  \"Orientation\" in Gtk is \"Gtk.Orientation\". A name of no type in the
  repo, a fundamental one such as \"utf8\" or \"gboolean\", is answered
  as it is."
  [repo ns-name n]
  (when n
    (let [q (qualify ns-name n)]
      (if (lookup repo q) q n))))

(defn parent-chain
  "Qualified names of the parents of class `qname`, nearest first:
  [\"Gtk.Widget\" \"GObject.InitiallyUnowned\" \"GObject.Object\"]."
  [repo qname]
  (loop [n qname, out []]
    (if-let [p (:parent (lookup repo n))]
      (recur p (conj out p))
      out)))

(defn interfaces
  "Qualified names of the interfaces type `qname` has: those it and its
  parents implement, and the interfaces those require, transitively. For an
  interface, the interfaces it requires."
  [repo qname]
  (let [direct (mapcat #(:implements (lookup repo %)) (cons qname (parent-chain repo qname)))
        start  (concat direct (:prerequisites (lookup repo qname)))]
    (loop [todo (vec start), seen #{}, out []]
      (if-let [i (first todo)]
        (let [t (lookup repo i)]
          (if (or (seen i) (not= :interface (:kind t)))
            (recur (subvec todo 1) (conj seen i) out)
            (recur (into (subvec todo 1) (:prerequisites t)) (conj seen i) (conj out i))))
        out))))

(defn is-a?
  "True when type `qname` is `other`, a subclass of it, or implements it."
  [repo qname other]
  (or (= qname other)
      (boolean (some #{other} (parent-chain repo qname)))
      (boolean (some #{other} (interfaces repo qname)))))

(defn- members-of
  "The `k` (:properties, :signals) of type `qname` and of everything it
  inherits: its own first, then its parents' nearest first, then its
  interfaces'. Each carries :owner, the qualified name of the type that
  declares it; a name declared twice is answered once, the nearest."
  [repo qname k]
  (let [owners (concat [qname] (parent-chain repo qname) (interfaces repo qname))]
    (->> owners
         (mapcat (fn [o]
                   (let [t (lookup repo o)]
                     (map #(assoc % :owner o :type-qname
                                  (qualify-type repo (:namespace t) (get-in % [:type :name])))
                          (get t k)))))
         (reduce (fn [[seen out] m]
                   (if (seen (:name m)) [seen out] [(conj seen (:name m)) (conj out m)]))
                 [#{} []])
         second)))

(defn properties
  "Every property of type `qname`, inherited ones included: its own first,
  then its parents' nearest first, then its interfaces'. A name declared
  twice is answered once, the nearest. Each has :owner, the qualified name
  of the type that declares it, and :type-qname, its type qualified where
  it is a type of the repo (\"Gtk.Orientation\", but \"gboolean\")."
  [repo qname]
  (members-of repo qname :properties))

(defn property
  "Property `prop-name` of type `qname`, inherited or its own, or nil."
  [repo qname prop-name]
  (first (filter #(= prop-name (:name %)) (properties repo qname))))

(defn signals
  "Every signal of type `qname`, inherited ones included, in the order
  and with the keys of `properties`."
  [repo qname]
  (members-of repo qname :signals))

(defn signal
  "Signal `signal-name` of type `qname`, inherited or its own, or nil."
  [repo qname signal-name]
  (first (filter #(= signal-name (:name %)) (signals repo qname))))
