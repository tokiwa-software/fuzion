# This file is part of the Fuzion language implementation.
#
# The Fuzion language implementation is free software: you can redistribute it
# and/or modify it under the terms of the GNU General Public License as published
# by the Free Software Foundation, version 3 of the License.
#
# The Fuzion language implementation is distributed in the hope that it will be
# useful, but WITHOUT ANY WARRANTY; without even the implied warranty of
# MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public
# License for more details.
#
# You should have received a copy of the GNU General Public License along with The
# Fuzion language implementation.  If not, see <https://www.gnu.org/licenses/>.


# -----------------------------------------------------------------------
#
#  Tokiwa Software GmbH, Germany
#
#  Source code of Makefile
#
# -----------------------------------------------------------------------


DOC_FILES_FUMFILE = $(BUILD_DIR)/doc/files/fumfile.html     # fum file format documentation created with asciidoc
DOC_DESIGN_JVM    = $(BUILD_DIR)/doc/design/jvm.html
DOC_JAVA          = $(BUILD_DIR)/doc/java/index.html

REF_MANUAL_SOURCE  = $(FZ_SRC)/doc/ref_manual/fuzion_reference_manual.adoc
REF_MANUAL_SOURCES = $(wildcard $(FZ_SRC)/doc/ref_manual/*.adoc) \
                     $(wildcard $(FZ_SRC)/doc/ref_manual/*.txt) \
                     $(BUILD_DIR)/generated/doc/unicode_version.adoc \
                     $(BUILD_DIR)/generated/doc/codepoints_white_space.adoc \
                     $(BUILD_DIR)/generated/doc/codepoints_illegal.adoc \
                     $(BUILD_DIR)/generated/doc/codepoints_letter.adoc \
                     $(BUILD_DIR)/generated/doc/codepoints_digit.adoc \
                     $(BUILD_DIR)/generated/doc/codepoints_numeric.adoc \
                     $(BUILD_DIR)/generated/doc/codepoints_op.adoc \
                     $(BUILD_DIR)/generated/doc/keywords.adoc \
                     $(BUILD_DIR)/generated/doc/stringEscapes.adoc \
                     $(JAVA_FILES_UTIL) \
                     $(JAVA_FILES_PARSER) \
                     $(JAVA_FILES_FE)

REF_MANUAL_PDF     = $(BUILD_DIR)/doc/reference_manual/fuzion_reference_manual.pdf
REF_MANUAL_HTML    = $(BUILD_DIR)/doc/reference_manual/html/index.html

REALTIME_MANUAL_SOURCE  = $(FZ_SRC)/doc/ref_manual/realtime_manual.adoc
REALTIME_MANUAL_SOURCES = $(REF_MANUAL_SOURCES)
REALTIME_MANUAL_PDF     = $(BUILD_DIR)/doc/realtime_manual/realtime_manual.pdf
REALTIME_MANUAL_HTML    = $(BUILD_DIR)/doc/realtime_manual/html/index.html

DOCUMENTATION = \
	$(DOC_FILES_FUMFILE) \
	$(DOC_DESIGN_JVM)    \
	$(REF_MANUAL_PDF)    \
	$(REF_MANUAL_HTML)   \
	$(REALTIME_MANUAL_PDF) \
	$(REALTIME_MANUAL_HTML) \
	$(DOC_JAVA)          \
	$(BUILD_DIR)/apidocs_web/index.html

$(REF_MANUAL_PDF): $(REF_MANUAL_SOURCES) $(BUILD_DIR)/generated/doc/fum_file.adoc $(FUZION_EBNF)
	mkdir -p $(@D)
	asciidoctor-pdf --failure-level=WARN $(REF_MANUAL_ATTRIBUTES) --out-file $@ $(REF_MANUAL_SOURCE)

$(REF_MANUAL_HTML): $(REF_MANUAL_SOURCES) $(BUILD_DIR)/generated/doc/fum_file.adoc $(FUZION_EBNF)
	mkdir -p $(@D)
	asciidoctor --failure-level=WARN $(REF_MANUAL_ATTRIBUTES) --out-file=$@ $(REF_MANUAL_SOURCE)

$(REALTIME_MANUAL_PDF): $(REALTIME_MANUAL_SOURCES) $(BUILD_DIR)/generated/doc/fum_file.adoc $(FUZION_EBNF)
	mkdir -p $(@D)
	asciidoctor-pdf --failure-level=WARN $(REF_MANUAL_ATTRIBUTES) --out-file $@ $(REALTIME_MANUAL_SOURCE)

$(REALTIME_MANUAL_HTML): $(REALTIME_MANUAL_SOURCES) $(BUILD_DIR)/generated/doc/fum_file.adoc $(FUZION_EBNF)
	mkdir -p $(@D)
	asciidoctor --failure-level=WARN $(REF_MANUAL_ATTRIBUTES) --out-file=$@ $(REALTIME_MANUAL_SOURCE)

.phony: doc
doc: $(DOCUMENTATION)

$(BUILD_DIR)/generated/doc/fum_file.adoc: $(SRC)/dev/flang/fe/LibraryModule.java
	mkdir -p $(@D)
	sed -n '/--asciidoc--/,/--asciidoc--/p' $^ | grep --invert-match "\--asciidoc--" >$@

$(DOC_FILES_FUMFILE): $(BUILD_DIR)/generated/doc/fum_file.adoc
	mkdir -p $(@D)
	asciidoc - <$^ >$@

$(DOC_DESIGN_JVM): $(SRC)/dev/flang/be/jvm/JVM.java
	mkdir -p $(@D)
	sed -n '/--asciidoc--/,/--asciidoc--/p' $^ | grep --invert-match "\--asciidoc--" | asciidoc - >$@

REF_MANUAL_ATTRIBUTES = \
  --attribute FZ_SRC=$(realpath $(FZ_SRC)) \
  --attribute GENERATED=$(realpath $(BUILD_DIR)/generated) \
  --attribute FUZION_EBNF=$(realpath $(FUZION_EBNF)) \
  --attribute UNICODE_SOURCE=$(UNICODE_SOURCE)

$(DOC_JAVA): $(JAVA_FILE_UTIL_VERSION) $(JAVA_FILE_FUIR_ANALYSIS_ABSTRACT_INTERPRETER2)
	javadoc --release $(JAVA_VERSION) -d $(dir $(DOC_JAVA)) $(JAVA_FILES_FOR_JAVA_DOC)

$(BUILD_DIR)/generated/doc:
	mkdir -p $@

$(BUILD_DIR)/generated/doc/unicode_version.adoc: $(BUILD_DIR)/generated/doc
	cd $(FZ_SRC) && git log modules/base/src/encodings/unicode/data.fz  | grep --extended-regexp "^Date:" | head | sed "s-Date:   -:UNICODE_VERSION: -g" | head -n1 > $(realpath $(@D))/unicode_version.adoc

$(BUILD_DIR)/generated/doc/codepoints_white_space.adoc: $(CLASS_FILES_PARSER)
	mkdir -p $(@D)
	$(JAVA) --class-path $(CLASSES_DIR) dev.flang.parser.Lexer -whiteSpace >$@

$(BUILD_DIR)/generated/doc/codepoints_illegal.adoc: $(CLASS_FILES_PARSER)
	mkdir -p $(@D)
	$(JAVA) --class-path $(CLASSES_DIR) dev.flang.parser.Lexer -illegal >$@

$(BUILD_DIR)/generated/doc/codepoints_letter.adoc: $(CLASS_FILES_PARSER)
	mkdir -p $(@D)
	$(JAVA) --class-path $(CLASSES_DIR) dev.flang.parser.Lexer -letter >$@

$(BUILD_DIR)/generated/doc/codepoints_digit.adoc: $(CLASS_FILES_PARSER)
	mkdir -p $(@D)
	$(JAVA) --class-path $(CLASSES_DIR) dev.flang.parser.Lexer -digit >$@

$(BUILD_DIR)/generated/doc/codepoints_numeric.adoc: $(CLASS_FILES_PARSER)
	mkdir -p $(@D)
	$(JAVA) --class-path $(CLASSES_DIR) dev.flang.parser.Lexer -numeric >$@

$(BUILD_DIR)/generated/doc/codepoints_op.adoc: $(CLASS_FILES_PARSER)
	mkdir -p $(@D)
	$(JAVA) --class-path $(CLASSES_DIR) dev.flang.parser.Lexer -op >$@

$(BUILD_DIR)/generated/doc/keywords.adoc: $(CLASS_FILES_PARSER)
	mkdir -p $(@D)
	$(JAVA) --class-path $(CLASSES_DIR) dev.flang.parser.Lexer -keywords >$@

$(BUILD_DIR)/generated/doc/stringEscapes.adoc: $(CLASS_FILES_PARSER)
	mkdir -p $(@D)
	$(JAVA) --class-path $(CLASSES_DIR) dev.flang.parser.Lexer -stringLiteralEscapes >$@

# NYI: UNDER DEVELOPMENT: integrate into fz: fz -docs
DOC_SEARCH_FILES = search.js search-core.js fuzzysort.js fuzzysort.LICENSE
DOC_SEARCH_ASSETS = $(addprefix $(BUILD_DIR)/apidocs_web/search/,$(DOC_SEARCH_FILES))
FUZZYSORT_VERSION = 4.0.2
FUZZYSORT_DIR = $(BUILD_DIR)/downloads/fuzzysort-$(FUZZYSORT_VERSION)
FUZZYSORT_URL = https://cdn.jsdelivr.net/npm/fuzzysort@$(FUZZYSORT_VERSION)
# macOS provides shasum; Linux usually provides sha256sum. Resolve only when used.
DOC_SEARCH_SHA256 = $(shell command -v sha256sum 2>/dev/null || echo 'shasum -a 256')

# Verify downloads before publishing them. Failed downloads leave no target file.
$(FUZZYSORT_DIR)/fuzzysort.js: $(FZ_SRC)/docs.mk
	mkdir -p $(@D)
	set -eu; tmp=$$(mktemp "$@.XXXXXX"); trap 'rm -f "$$tmp"' EXIT; \
	  wget --tries=3 -O "$$tmp" '$(FUZZYSORT_URL)/fuzzysort.min.js'; \
	  echo "42ff4ca9327e099983adba294d9fefb76079068d9afc438177dd99030ad61781  $$tmp" | $(DOC_SEARCH_SHA256) -c -; \
	  chmod 0644 "$$tmp"; \
	  mv "$$tmp" "$@"

$(FUZZYSORT_DIR)/fuzzysort.LICENSE: $(FZ_SRC)/docs.mk
	mkdir -p $(@D)
	set -eu; tmp=$$(mktemp "$@.XXXXXX"); trap 'rm -f "$$tmp"' EXIT; \
	  wget --tries=3 -O "$$tmp" '$(FUZZYSORT_URL)/LICENSE'; \
	  echo "626c3f57d6c312eb777f144bf8e255ece53a9bd081daf75fb12584584f75791c  $$tmp" | $(DOC_SEARCH_SHA256) -c -; \
	  chmod 0644 "$$tmp"; \
	  mv "$$tmp" "$@"

$(BUILD_DIR)/apidocs_web/search/fuzzysort.js: $(FUZZYSORT_DIR)/fuzzysort.js
	mkdir -p $(@D)
	install -m 0644 $< $@

$(BUILD_DIR)/apidocs_web/search/fuzzysort.LICENSE: $(FUZZYSORT_DIR)/fuzzysort.LICENSE
	mkdir -p $(@D)
	install -m 0644 $< $@

.PHONY: docs_search_assets test_docs_search validate_docs_search
docs_search_assets: $(DOC_SEARCH_ASSETS)

test_docs_search: docs_search_assets
	DOC_SEARCH_CORE=$(abspath $(BUILD_DIR)/apidocs_web/search/search-core.js) node --test $(FZ_SRC)/assets/docs/search.test.mjs

# Deliberately no build prerequisites: validate existing output without fetching
# dependencies or unexpectedly starting a complete documentation build.
validate_docs_search:
	DOC_SEARCH_DOCS=$(abspath $(BUILD_DIR)/apidocs_web) node --test $(FZ_SRC)/assets/docs/search-index.test.mjs

$(BUILD_DIR)/apidocs_web/search/%: $(FZ_SRC)/assets/docs/%
	mkdir -p $(@D)
	install -m 0644 $< $@

# The generator writes both files; serialize through index.html without requiring
# grouped targets, which are unavailable in older GNU Make versions.
$(BUILD_DIR)/apidocs_web/index.html: $(FUZION_BASE) $(CLASS_FILES_TOOLS_DOCS) $(FUZION_FILES) $(MOD_FZ_CMD) $(DOC_SEARCH_ASSETS)
	$(JAVA) --class-path $(CLASSES_DIR) -Xss64m -Dfuzion.home=$(BUILD_DIR) dev.flang.tools.docs.Docs -bare -api-src=/api $(@D)

$(BUILD_DIR)/apidocs_web/search-index.json: $(BUILD_DIR)/apidocs_web/index.html
	@test -f $@ || { echo "Missing $@; remove $< and rebuild." >&2; exit 1; }

# NYI: UNDER DEVELOPMENT: integrate into fz: fz -docs
.PHONY: standalone_api_docs
standalone_api_docs: $(FUZION_BASE) $(CLASS_FILES_TOOLS_DOCS) $(CLASS_FILES_TOOLS) $(BUILD_DIR)/generated/doc/ace.js $(DOC_SEARCH_ASSETS)
	mkdir -p $(BUILD_DIR)/apidocs_standalone
	cp assets/docs/style.css assets/docs/standalone.css assets/docs/32.png assets/docs/standalone.js $(BUILD_DIR)/apidocs_standalone/
	cp $(BUILD_DIR)/generated/doc/ace.js $(BUILD_DIR)/apidocs_standalone/
	mkdir -p $(BUILD_DIR)/apidocs_standalone/search
	cp $(DOC_SEARCH_ASSETS) $(BUILD_DIR)/apidocs_standalone/search/
	$(FZ) -acemode > $(BUILD_DIR)/apidocs_standalone/ace-mode-fuzion.js
	$(JAVA) --class-path $(CLASSES_DIR) -Xss64m -Dfuzion.home=$(BUILD_DIR) dev.flang.tools.docs.Docs $(BUILD_DIR)/apidocs_standalone
	@echo "Open file://$(abspath $(BUILD_DIR))/apidocs_standalone/index.html to start browsing standalone docs."

# Bundle Ace so standalone docs also work offline and via file:// URLs.
$(BUILD_DIR)/generated/doc/ace.js:
	mkdir -p $(@D)
	wget -O $@ https://raw.githubusercontent.com/ajaxorg/ace-builds/v1.43.3/src/ace.js

.phony: debug_api_docs
debug_api_docs: standalone_api_docs
	jwebserver --port 15306 --directory $$(realpath $(BUILD_DIR)/apidocs_standalone)

.phony: serve_docs
serve_docs: $(DOCUMENTATION)
	jwebserver --port 15307 --directory $$(realpath $(BUILD_DIR)/doc)

.phony: serve_java_docs
serve_java_docs: $(DOC_JAVA)
	jwebserver --port 15308 --directory $$(realpath $(BUILD_DIR)/doc/java)
