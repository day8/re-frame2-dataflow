(ns re-frame2.dataflow.comparison
  "One comparison vocabulary for row expressions and typed scans.")

(def text
  {'starts-with? (fn [s part] (.startsWith s part))
   'ends-with? (fn [s part] (.endsWith s part))
   'includes? (fn [s part] (.includes s part))})

(def predicates (merge {'= = 'not= not= '< < '<= <= '> > '>= >=} text))

(defn scannable? [kind op k]
  (and (contains? predicates op)
       (cond
         (#{'= 'not=} op) true
         (text op) (and (= kind :string) (string? k))
         :else (and (#{:int :long :double :ref} kind) (number? k)))))
