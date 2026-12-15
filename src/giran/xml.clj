(ns giran.xml
  "A small, dependency-free XML reader, just enough for GIR files.

  Jolt does not ship clojure.xml or clojure.data.xml, and GIR is a
  well-behaved subset of XML: no DTDs, no custom entities, UTF-8, and
  namespace prefixes (c:type, glib:signal) that we want to keep verbatim.

  Elements come back in the same shape as clojure.xml:

      {:tag :method, :attrs {:name \"foo\", :c:identifier \"bar\"}, :content [...]}

  Tags and attribute names are keywords with the prefix preserved, so
  `c:type` becomes the keyword :c:type.

  Options (second argument to `parse`):
    :skip-tags  set of tag names (strings) whose text and children are
                dropped. GIR is dominated by <doc> blocks, and discarding
                them keeps memory and time down.")

(defn- ws? [c]
  (or (= c \space) (= c \newline) (= c \tab) (= c \return)))

(defn- name-end?
  "True when c terminates a tag or attribute name."
  [c]
  (or (nil? c) (ws? c) (= c \/) (= c \>) (= c \=)))

(defn- skip-ws
  "Index of the first non-whitespace char at or after i."
  [^String s i]
  (loop [i i]
    (if (ws? (nth s i nil)) (recur (inc i)) i)))

(defn- read-name
  "Returns [name next-index]."
  [^String s i]
  (loop [j i]
    (if (name-end? (nth s j nil))
      [(subs s i j) j]
      (recur (inc j)))))

(def ^:private entities
  {"lt" "<" "gt" ">" "amp" "&" "quot" "\"" "apos" "'"})

(defn- decode
  "Expands the five predefined entities and numeric character references."
  [^String s]
  (if-not (.contains s "&")
    s
    (clojure.string/replace
     s
     #"&(#x[0-9a-fA-F]+|#[0-9]+|lt|gt|amp|quot|apos);"
     (fn [[whole e]]
       (cond
         (contains? entities e) (entities e)
         (= (nth e 1) \x) (str (char (Integer/parseInt (subs e 2) 16)))
         (= (nth e 0) \#) (str (char (Integer/parseInt (subs e 1) 10)))
         :else whole)))))

(defn- read-attrs
  "Reads attributes starting at i. Returns [attrs-map next-index self-closing?]
  where next-index points just past the closing > or />."
  [^String s i]
  (loop [i (skip-ws s i)
         attrs {}]
    (let [c (nth s i nil)]
      (cond
        (nil? c)
        (throw (ex-info "Unterminated tag" {:kind :giran/bad-xml :index i}))

        (= c \>)
        [attrs (inc i) false]

        (= c \/)
        [attrs (+ i 2) true]                   ; skip "/>"

        :else
        (let [[k i] (read-name s i)
              i     (skip-ws s i)
              _     (when-not (= (nth s i nil) \=)
                      (throw (ex-info "Attribute without value"
                                      {:kind :giran/bad-xml :attribute k :index i})))
              i     (skip-ws s (inc i))
              q     (nth s i nil)
              _     (when-not (or (= q \") (= q \'))
                      (throw (ex-info "Unquoted attribute value"
                                      {:kind :giran/bad-xml :attribute k :index i})))
              end   (clojure.string/index-of s (str q) (inc i))
              v     (decode (subs s (inc i) end))]
          (recur (skip-ws s (inc end))
                 (assoc attrs (keyword k) v)))))))

(defn- skip-to
  "Index just past the next occurrence of `token`, starting at i."
  [^String s token i]
  (if-let [j (clojure.string/index-of s token i)]
    (+ j (count token))
    (throw (ex-info "Unterminated construct" {:kind :giran/bad-xml :expected token :index i}))))

(defn parse
  "Parses an XML string and returns the root element."
  ([s] (parse s nil))
  ([^String s {:keys [skip-tags]}]
   (let [skip? (or skip-tags #{})
         len   (count s)]
     ;; stack: vector of open elements, each {:tag :attrs :content}
     (loop [i 0
            stack []
            root nil]
       (let [lt (clojure.string/index-of s "<" i)]
         (if (nil? lt)
           (or root (throw (ex-info "No root element" {:kind :giran/bad-xml})))
           (let [;; text before the next tag
                 stack
                 (if (and (> lt i) (seq stack))
                   (let [text (subs s i lt)
                         top  (peek stack)]
                     (if (or (skip? (name (:tag top)))
                             (every? ws? text))
                       stack
                       (conj (pop stack)
                             (update top :content conj (decode text)))))
                   stack)]
             (cond
               ;; comment
               (.startsWith s "<!--" lt)
               (recur (skip-to s "-->" (+ lt 4)) stack root)

               ;; CDATA
               (.startsWith s "<![CDATA[" lt)
               (let [end  (clojure.string/index-of s "]]>" lt)
                     text (subs s (+ lt 9) end)
                     top  (peek stack)]
                 (recur (+ end 3)
                        (if (and top (not (skip? (name (:tag top)))))
                          (conj (pop stack) (update top :content conj text))
                          stack)
                        root))

               ;; processing instruction
               (.startsWith s "<?" lt)
               (recur (skip-to s "?>" (+ lt 2)) stack root)

               ;; DOCTYPE and friends
               (.startsWith s "<!" lt)
               (recur (skip-to s ">" (+ lt 2)) stack root)

               ;; closing tag
               (.startsWith s "</" lt)
               (let [end  (skip-to s ">" (+ lt 2))
                     el   (peek stack)
                     el   (if (skip? (name (:tag el))) (assoc el :content []) el)
                     stack (pop stack)]
                 (if (empty? stack)
                   (recur end stack el)
                   (recur end
                          (conj (pop stack) (update (peek stack) :content conj el))
                          root)))

               ;; opening (or self-closing) tag
               :else
               (let [[tag j]            (read-name s (inc lt))
                     [attrs j selfc?]   (read-attrs s j)
                     el                 {:tag (keyword tag) :attrs attrs :content []}]
                 (if selfc?
                   (if (empty? stack)
                     (recur j stack el)
                     (recur j
                            (conj (pop stack) (update (peek stack) :content conj el))
                            root))
                   (recur j (conj stack el) root)))))))))))
