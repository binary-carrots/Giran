# Giran

GIR files in, plain Clojure data out.

GObject Introspection describes GTK, GLib, libadwaita and their neighbours
in `.gir` files: every class, property, signal and enum. Giran reads them
into maps and answers questions across namespaces. For example: is a
`Gtk.Button` a `Gtk.Widget`? Which properties does it inherit, and from
whom?

The name plays on جيران, "neighbours", in Egyptian Arabic, with GIR in it.
Each `.gir` file is a namespace that lives next to the ones it includes.

Giran has no dependencies and runs on the JVM and on
[Jolt](https://jolt-lang.net/) alike, so it uses no Java beyond
what both have. It started as the parser of [Tapi](https://github.com/binary-carrots/Tapi)'s
binding generator.

## Use

```clojure
{:deps {giran/giran {:git/url "https://github.com/binary-carrots/Giran.git" :git/sha "..."}}}
```

```clojure
(require '[giran.repo :as repo])

(def r (repo/load ["Gtk-4.0" "Adw-1"]))   ; and every namespace they include

(repo/is-a? r "Gtk.Button" "Gtk.Widget")               ;=> true
(repo/parent-chain r "Gtk.Button")
;=> ["Gtk.Widget" "GObject.InitiallyUnowned" "GObject.Object"]
(repo/interfaces r "Gtk.Button")
;=> ["Gtk.Accessible" "Gtk.Actionable" "Gtk.Buildable" "Gtk.ConstraintTarget"]

(repo/property r "Gtk.Box" "orientation")
;=> {:name "orientation" :writable? true ... :owner "Gtk.Orientable"
;    :type-qname "Gtk.Orientation"}
(map :nick (:members (repo/lookup r "Gtk.Orientation")))   ;=> ("horizontal" "vertical")

(repo/signal r "Gtk.Button" "clicked")                 ; :owner "Gtk.Button"
```

Names are GIR's, compared exactly: `"accessible-role"`, not
`:accessible-role` or `"accessible_role"`.

`giran.gir` reads one file into a map (see its docstring for the shape),
and `giran.xml` is the small XML reader under it. Jolt has no
`clojure.xml`.

### Where the files come from

`repo/load` searches `GI_GIRDIR`, then `gir-1.0` under each directory in
`XDG_DATA_DIRS`, then the usual system directories. GObject Introspection
searches in the same order. `(repo/search-path)` shows the list. Pass
`{:path [...]}` to search other directories, a copy vendored with your
program for instance.

A namespace you ask for must be found. A namespace one of them includes
may be missing: some distributions ship a typelib without its `.gir`
(openSUSE's `cairo-1.0`, which Gdk includes). It is then listed under
`:missing` in the repo. Pass `{:strict? true}` to throw instead.

### Errors

`ex-info`, with `:kind` in its data:

| `:kind` | When |
| --- | --- |
| `:giran/not-found` | a namespace is in none of the directories |
| `:giran/version-conflict` | two versions of one namespace are needed |
| `:giran/bad-xml` | a file is not the XML Giran reads |

### Speed

Loading GTK 4 and libadwaita, 13 namespaces and 1,977 types, takes about
1.7 s on Jolt and 1.2 s on the JVM. Each file is parsed once per process,
so a second `load` takes a few milliseconds. A long-running reader, such as
a language server, calls `repo/clear-cache!` when the files change.

## Tests

```sh
jolt -A:test run -m giran.test-runner
clojure -M:test
```

The GTK test runs only where `Gtk-4.0.gir` is installed.

## License

LGPL-2.1-or-later, as Tapi. See LICENSE.
