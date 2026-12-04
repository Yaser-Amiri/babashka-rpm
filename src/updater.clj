
(ns updater
  (:require
   [babashka.fs :as fs]
   [babashka.http-client :as http]
   [babashka.process :refer [shell]]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import
   [java.security MessageDigest]
   [java.math BigInteger]
   [java.time LocalDate]
   [java.time.format DateTimeFormatter]
   [java.util Locale]))

(def upstream "babashka/babashka")
(def project "home:Yaser_Amiri:babashka")
(def package-name "babashka")
(def changelog-limit 20)

(def rpm-date-format
  (DateTimeFormatter/ofPattern "EEE MMM dd yyyy" Locale/US))

(defn latest-release []
  (let [release (-> (http/get
                      (str "https://api.github.com/repos/"
                           upstream "/releases/latest")
                      {:headers
                       {"Accept" "application/vnd.github+json"}})
                    :body
                    (json/parse-string true))
        tag (:tag_name release)
        version (str/replace-first tag #"^v" "")
        filename (str "babashka-" version
                      "-linux-amd64-static.tar.gz")
        asset (some #(when (= filename (:name %)) %)
                    (:assets release))
        checksum (second
                  (re-matches #"sha256:([a-f0-9]{64})"
                              (or (:digest asset) "")))]
    (when-not (and (re-matches #"v\d+\.\d+\.\d+" tag)
                   asset
                   checksum)
      (throw (ex-info "Invalid upstream release"
                      {:tag tag :asset asset})))
    {:version version
     :filename filename
     :url (:browser_download_url asset)
     :checksum checksum}))

(defn sha256 [data]
  (format "%064x"
          (BigInteger.
           1
           (.digest
            (MessageDigest/getInstance "SHA-256")
            data))))

(defn download-artifact [{:keys [url checksum]}]
  (let [data (:body (http/get url {:as :bytes}))
        actual (sha256 data)]
    (when-not (= checksum actual)
      (throw (ex-info "Checksum mismatch"
                      {:expected checksum
                       :actual actual})))
    data))

(defn download-upstream-file [version filename]
  (:body
   (http/get
    (str "https://raw.githubusercontent.com/"
         upstream "/v" version "/" filename))))

(defn download-license [version]
  (download-upstream-file version "LICENSE"))

;; Changelog

(defn parse-changelog [markdown]
  (->> (str/split markdown #"(?m)^##[ \t]+")
       (keep
        (fn [section]
          (let [[heading & lines] (str/split-lines section)]
            (when-let [[_ version date]
                       (re-matches
                        #"(\d+\.\d+\.\d+)\s+\((\d{4}-\d{2}-\d{2})\)\s*"
                        (or heading ""))]
              {:version version
               :date date
               :lines lines}))))))

(defn format-changelog-line [line]
  (let [text (-> line
                 str/trim
                 (str/replace #"\[([^\]]+)\]\([^)]+\)" "$1")
                 (str/replace #"^#{3,}\s*" "")
                 (str/replace "%" "%%"))]
    (cond
      (str/blank? text)
      nil

      (re-matches #"</?details>" text)
      nil

      (str/starts-with? text "- ")
      text

      :else
      (str "  " text))))

(defn format-changelog-entry [{:keys [version date lines]}]
  (let [rpm-date (.format (LocalDate/parse date)
                          rpm-date-format)
        header (str "* " rpm-date
                    " Babashka upstream - " version)
        body (keep format-changelog-line lines)]
    (str header "\n"
         "- Upstream release " version "\n"
         (str/join "\n" body))))

(defn generate-changelog [version]
  (let [markdown (download-upstream-file version "CHANGELOG.md")
        entries (->> (parse-changelog markdown)
                     (drop-while #(not= version (:version %)))
                     (take changelog-limit))]
    (when-not (seq entries)
      (throw (ex-info "Release not found in upstream changelog"
                      {:version version})))

    (->> entries
         (sort-by :date #(compare %2 %1))
         (map format-changelog-entry)
         (str/join "\n\n"))))

;; Package preparation

(defn render-spec [{:keys [version checksum]}]
  (let [template (slurp "babashka.spec.in")]
    (when-not (str/includes? template "@CHANGELOG@")
      (throw (ex-info "Missing changelog placeholder" {})))

    (-> template
        (str/replace "@VERSION@" version)
        (str/replace "@SHA256@" checksum)
        (str/replace "@CHANGELOG@" (generate-changelog version)))))

(defn prepare! [dir {:keys [version filename checksum]
                     :as release}]
  (let [artifact (download-artifact release)
        spec     (render-spec release)
        license  (download-license version)]
    (fs/create-dirs dir)
    (fs/write-bytes (fs/path dir filename) artifact)
    (spit (str (fs/path dir "babashka.spec")) spec)
    (spit (str (fs/path dir "LICENSE")) license)
    (println "Prepared Babashka:" version)
    (println "SHA-256 verified:" checksum)
    dir))

;; Tasks

(defn check! []
  (prn (latest-release)))

(defn dry-run! []
  (let [release (latest-release)
        dir     (fs/create-temp-dir
                 {:prefix "babashka-rpm-"})]
    (prepare! dir release)

    (println "\nGenerated spec:\n")
    (println (slurp (str (fs/path dir "babashka.spec"))))

    (println "Generated files:")
    (doseq [file (fs/list-dir dir)]
      (println " -" (fs/file-name file)))

    (println "\nOutput directory:" (str dir))
    (println "Dry run completed. OBS was not contacted.")))

(defn publish! []
  (let [{:keys [version filename] :as release}
        (latest-release)]

    (fs/with-temp-dir [tmp {}]
      (let [dir  (fs/path tmp package-name)
            opts {:dir (str dir)}]

        (shell "osc" "-A" "https://api.opensuse.org"
               "checkout" "-o" (str dir)
               project package-name)

        (prepare! dir release)

        (doseq [file (fs/glob
                      dir
                      "babashka-*-linux-amd64-static.tar.gz")
                :when (not= filename (fs/file-name file))]
          (fs/delete file))

        (shell opts "osc" "addremove")

        (let [status (:out
                      (shell (assoc opts :out :string)
                             "osc" "status"))]
          (if (str/blank? status)
            (println "Already up to date:" version)
            (shell opts "osc" "commit" "-m"
                   (str "Update babashka to " version))))))))
