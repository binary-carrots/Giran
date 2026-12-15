(ns giran.gir-test
  (:require [clojure.test :refer [deftest is testing]]
            [giran.xml :as xml]
            [giran.gir :as gir]))

(deftest xml-basics
  (let [r (xml/parse "<?xml version=\"1.0\"?><!-- c --><a x=\"1&amp;2\" c:y='z'>
                       <b/><c>hi &lt;t&gt; &#65;&#x42;</c><d><![CDATA[<raw>]]></d></a>")]
    (is (= :a (:tag r)))
    (is (= {:x "1&2" :c:y "z"} (:attrs r)))
    (is (= [:b :c :d] (map :tag (:content r))))
    (is (= ["hi <t> AB"] (:content (second (:content r)))))
    (is (= ["<raw>"] (:content (nth (:content r) 2))))))

(deftest xml-skip-tags
  (let [r (xml/parse "<a><doc>lots <b>of</b> text</doc><k/></a>" {:skip-tags #{"doc"}})]
    (is (= [] (:content (first (:content r)))))
    (is (= :k (:tag (second (:content r)))))))

(def sample
  "<?xml version=\"1.0\"?>
<repository version=\"1.2\" xmlns=\"x\" xmlns:c=\"y\" xmlns:glib=\"z\">
  <include name=\"Gdk\" version=\"4.0\"/>
  <package name=\"demo-1\"/>
  <namespace name=\"Demo\" version=\"1.0\" shared-library=\"libdemo.so.1\"
             c:identifier-prefixes=\"Demo\" c:symbol-prefixes=\"demo\">
    <class name=\"Button\" c:symbol-prefix=\"button\" c:type=\"DemoButton\"
           parent=\"Widget\" glib:type-name=\"DemoButton\" glib:get-type=\"demo_button_get_type\">
      <doc xml:space=\"preserve\">ignored</doc>
      <implements name=\"Buildable\"/>
      <constructor name=\"new_with_label\" c:identifier=\"demo_button_new_with_label\">
        <return-value transfer-ownership=\"none\"><type name=\"Widget\" c:type=\"DemoWidget*\"/></return-value>
        <parameters>
          <parameter name=\"label\" transfer-ownership=\"none\"><type name=\"utf8\" c:type=\"const char*\"/></parameter>
        </parameters>
      </constructor>
      <method name=\"get_size\" c:identifier=\"demo_button_get_size\" throws=\"1\">
        <return-value transfer-ownership=\"full\" nullable=\"1\"><type name=\"none\"/></return-value>
        <parameters>
          <instance-parameter name=\"self\" transfer-ownership=\"none\"><type name=\"Button\"/></instance-parameter>
          <parameter name=\"w\" direction=\"out\" caller-allocates=\"0\" optional=\"1\"><type name=\"gint\"/></parameter>
          <parameter name=\"names\"><array zero-terminated=\"0\" length=\"0\"><type name=\"utf8\"/></array></parameter>
          <parameter name=\"items\"><type name=\"GLib.List\" c:type=\"GList*\"><type name=\"utf8\"/></type></parameter>
        </parameters>
      </method>
      <method name=\"log\" c:identifier=\"demo_button_log\" introspectable=\"0\">
        <return-value><type name=\"none\"/></return-value>
        <parameters><parameter name=\"...\"><varargs/></parameter></parameters>
      </method>
      <property name=\"label\" writable=\"1\" transfer-ownership=\"none\"><type name=\"utf8\"/></property>
      <glib:signal name=\"clicked\" when=\"first\" action=\"1\">
        <return-value><type name=\"none\"/></return-value>
      </glib:signal>
    </class>
    <enumeration name=\"Mode\" c:type=\"DemoMode\">
      <member name=\"fast\" value=\"0\" c:identifier=\"DEMO_MODE_FAST\" glib:nick=\"fast\"/>
      <member name=\"slow\" value=\"1\" c:identifier=\"DEMO_MODE_SLOW\" glib:nick=\"slow\"/>
    </enumeration>
  </namespace>
</repository>")

(deftest parse-sample
  (let [g   (gir/parse-string sample)
        btn (gir/find-type g "Button")
        ctor (first (:constructors btn))
        size (first (:methods btn))]
    (is (= "Demo" (:name g)))
    (is (= ["libdemo.so.1"] (:shared-libraries g)))
    (is (= [{:name "Gdk" :version "4.0"}] (:includes g)))
    (is (= ["demo-1"] (:packages g)))
    (is (= "Widget" (:parent btn)))
    (is (= ["Buildable"] (:implements btn)))
    (is (= "demo_button_get_type" (:get-type btn)))

    (testing "constructor"
      (is (= :constructor (:kind ctor)))
      (is (= "demo_button_new_with_label" (:c-name ctor)))
      (is (= "utf8" (get-in ctor [:params 0 :type :name])))
      (is (= "Widget" (get-in ctor [:return :type :name]))))

    (testing "method details"
      (is (:throws? size))
      (is (= "self" (get-in size [:instance :name])))
      (is (= :full (get-in size [:return :transfer])))
      (is (get-in size [:return :nullable?]))
      (let [[w names items] (:params size)]
        (is (= :out (:direction w)))
        (is (:optional? w))
        (is (= :in (:direction names)))
        (is (:array? (:type names)))
        (is (false? (get-in names [:type :zero-terminated?])))
        (is (= 0 (get-in names [:type :length])))
        (is (= "utf8" (get-in names [:type :elem :name])))
        (is (= "GLib.List" (get-in items [:type :name])))
        (is (= "utf8" (get-in items [:type :params 0 :name])))))

    (testing "introspectable?/usable?"
      (let [log (second (:methods btn))]
        (is (false? (:introspectable? log)))
        (is (not (gir/usable? log)))
        (is (gir/usable? size))
        (is (not (gir/usable? (assoc size :shadowed-by "size_full"))))))

    (testing "properties and signals"
      (is (= "label" (:name (first (:properties btn)))))
      (is (:writable? (first (:properties btn))))
      (is (:readable? (first (:properties btn))))
      (let [s (first (:signals btn))]
        (is (= "clicked" (:name s)))
        (is (= :first (:when s)))
        (is (:action? s))))

    (testing "enums"
      (let [m (gir/find-type g "Mode")]
        (is (= :enum (:kind m)))
        (is (= ["DEMO_MODE_FAST" "DEMO_MODE_SLOW"] (map :c-identifier (:members m))))
        (is (= ["0" "1"] (map :value (:members m))))))))
