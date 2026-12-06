(ns fress.build
  (:require [clojure.java.io :as io]
            [clojure.string :as string]
            [clojure.tools.build.api :as b]
            [deps-deploy.deps-deploy :as dd]))

(def lib 'com.github.pkpkpk/fress)

(defn- resolve-root
  [{:keys [root]}]
  (cond
    root root
    (.exists (io/file "src/main/fress/api.cljc")) "."
    (.exists (io/file "pkpkpk/fress/src/main/fress/api.cljc")) "pkpkpk/fress"
    :else (throw (ex-info "Cannot locate fress project root" {:cwd (System/getProperty "user.dir")}))))

(defn current-version
  ([] (current-version {}))
  ([opts]
   (or (:version opts)
       (binding [b/*project-root* (resolve-root opts)]
         (format "0.4.%s" (b/git-count-revs nil))))))

(defn- git-sha []
  (let [sha (b/git-process {:git-args ["rev-parse" "HEAD"]})]
    (when-not (string/blank? sha)
      (string/trim sha))))

(defn- dirty? []
  (let [status (b/git-process {:git-args ["status" "--porcelain"]})]
    (not (string/blank? status))))

(defn- current-branch []
  (some-> (b/git-process {:git-args ["rev-parse" "--abbrev-ref" "HEAD"]})
          string/trim))

(defn- git! [& args]
  (let [{:keys [exit out err]} (b/process {:command-args (into ["git"] args)
                                           :out          :capture
                                           :err          :capture})]
    (when-not (zero? exit)
      (throw (ex-info (str "git " (string/join " " args) " failed")
                      {:args args :out out :err err :exit exit})))
    out))

(defn pom-template
  [{:keys [tag]}]
  [[:description "Fressian binary serialization for Clojure and ClojureScript"]
   [:url "https://github.com/pkpkpk/fress"]
   [:licenses
    [:license
     [:name "Eclipse Public License 1.0"]
     [:url "http://www.eclipse.org/legal/epl-v10.html"]]]
   [:scm
    [:url "https://github.com/pkpkpk/fress"]
    [:connection "scm:git:https://github.com/pkpkpk/fress.git"]
    [:developerConnection "scm:git:ssh:git@github.com:pkpkpk/fress.git"]
    [:tag tag]]])

(defn pom-spec
  ([] (pom-spec {}))
  ([opts]
   (binding [b/*project-root* (resolve-root opts)]
     (let [version     (or (:version opts) (format "0.4.%s" (b/git-count-revs nil)))
           target-root "target"
           class-dir   "target/classes"
           jar-file    (format "target/%s-%s.jar" (name lib) version)
           basis       (b/create-basis {:project "deps.edn"})
           tag         (or (git-sha) (str "r" version))]
       {:lib         lib
        :version     version
        :root        b/*project-root*
        :target-root target-root
        :class-dir   class-dir
        :src-dirs    ["src/main"]
        :jar-file    jar-file
        :basis       basis
        :pom-data    (pom-template {:tag tag})}))))

(defn clean
  "Clean target directory."
  ([] (clean {}))
  ([opts]
   (binding [b/*project-root* (resolve-root opts)]
     (b/delete {:path "target"}))))

(defn jar
  "Build the library JAR."
  ([] (jar {}))
  ([opts]
   (binding [b/*project-root* (resolve-root opts)]
     (let [{:keys [target-root class-dir src-dirs jar-file basis] :as spec} (pom-spec opts)
           deps-cljs (b/resolve-path "src/deps.cljs")]
       (b/delete {:path target-root})
       (b/write-pom spec)
       (b/copy-dir {:src-dirs   src-dirs
                    :target-dir class-dir})
       (when (.exists deps-cljs)
         (b/copy-file {:src    "src/deps.cljs"
                       :target "target/classes/deps.cljs"}))
       (b/compile-clj {:basis      basis
                       :src-dirs   src-dirs
                       :ns-compile '[fress.impl.bytestream]
                       :class-dir  class-dir})
       (b/jar {:class-dir class-dir
               :jar-file  jar-file})
       {:lib      lib
        :version  (:version spec)
        :jar-file (.getPath (b/resolve-path jar-file))
        :pom-file (b/pom-path spec)}))))

(defn install
  "Install JAR locally."
  ([] (install {}))
  ([opts]
   (binding [b/*project-root* (resolve-root opts)]
     (let [{:keys [jar-file] :as spec} (pom-spec opts)
           pom-file (b/pom-path spec)]
       (assert (.exists (b/resolve-path jar-file)) (str "JAR not found, run jar first: " jar-file))
       (assert (.exists (io/file pom-file)) (str "POM not found, run jar first: " pom-file))
       (b/install (assoc spec :pom-file pom-file))))))

(defn deploy
  "Deploy the JAR to Clojars."
  ([] (deploy {}))
  ([opts]
   (assert (some? (System/getenv "CLOJARS_USERNAME")) "CLOJARS_USERNAME must be set")
   (assert (some? (System/getenv "CLOJARS_PASSWORD")) "CLOJARS_PASSWORD must be set")
   (binding [b/*project-root* (resolve-root opts)]
     (assert (not (dirty?)) "Refusing to deploy from a dirty working tree. Commit changes and rebuild jar first.")
     (let [{:keys [jar-file] :as spec} (pom-spec opts)
           pom-file (b/pom-path spec)]
       (assert (.exists (b/resolve-path jar-file)) (str "JAR not found, run jar first: " jar-file))
       (assert (.exists (io/file pom-file)) (str "POM not found, run jar first: " pom-file))
       (dd/deploy {:artifact  (.getPath (b/resolve-path jar-file))
                   :installer :remote
                   :pom-file  pom-file})))))

(defn release
  "Commit readme version bump, build JAR, tag, push to gh, and deploy to Clojars.
   Requires a clean working tree on master."
  ([] (release {}))
  ([opts]
   (assert (some? (System/getenv "CLOJARS_USERNAME")) "CLOJARS_USERNAME must be set")
   (assert (some? (System/getenv "CLOJARS_PASSWORD")) "CLOJARS_PASSWORD must be set")
   (binding [b/*project-root* (resolve-root opts)]
     (assert (= "master" (current-branch)) "Must be on master branch to release.")
     (assert (not (dirty?)) "Working tree is dirty. Commit your changes before releasing.")
     (let [next-version (format "0.4.%s" (inc (parse-long (b/git-count-revs nil))))
           readme-file  (b/resolve-path "readme.md")
           readme-text  (slurp readme-file)
           updated-text (-> readme-text
                            (string/replace #"com\.github\.pkpkpk/fress \{:mvn/version \"0\.4\.\d+\"\}"
                                            (str "com.github.pkpkpk/fress {:mvn/version \"" next-version "\"}"))
                            (string/replace #"\[com\.github\.pkpkpk/fress \"0\.4\.\d+\"\]"
                                            (str "[com.github.pkpkpk/fress \"" next-version "\"]")))]
       (when (= readme-text updated-text)
         (throw (ex-info "Failed to update version in readme.md" {:next-version next-version})))
       (spit readme-file updated-text)
       (git! "add" "readme.md")
       (git! "commit" "-m" (str "release: " next-version))
       (let [artifact (jar opts)
             tag      (str "r" (:version artifact))]
         (assert (= next-version (:version artifact)))
         (git! "tag" tag)
         (git! "push" "gh" "master" "--tags")
         (deploy opts)
         (assoc artifact :tag tag))))))
