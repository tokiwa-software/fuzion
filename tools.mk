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


# shellcheck (https://www.shellcheck.net) checks shell scripts for issues/bugs
.PHONY: shellcheck
shellcheck:
	shellcheck $(SHELL_SCRIPTS) $(shell find . -iname '*.sh' -not -path "./build/*" -not -path "./debian/*")

# show readme in browser, requires 'sudo apt install grip'
.PHONY: show_readme
show_readme:
	grip -b README.md

# show release notes in browser, requires 'sudo apt install grip'
.PHONY: show_release_notes
show_release_notes:
	grip -b release_notes.md

.PHONY: lint-java
lint-java: $(CLASS_FILES_TOOLS) $(CLASS_FILES_TOOLS_FZJAVA) $(CLASS_FILES_TOOLS_DOCS)
	$(JAVAC) -Xlint --class-path $(CLASSES_DIR) -d $(CLASSES_DIR) \
		$(JAVA_FILES_UTIL) \
		$(JAVA_FILES_UTIL_UNICODE) \
		$(JAVA_FILES_AST) \
		$(JAVA_FILES_PARSER) \
		$(JAVA_FILES_IR) \
		$(JAVA_FILES_MIR) \
		$(JAVA_FILES_FE) \
		$(JAVA_FILES_FUIR) \
		$(JAVA_FILES_FUIR_ANALYSIS) \
		$(JAVA_FILES_FUIR_ANALYSIS_DFA) \
		$(JAVA_FILES_FUIR_CFG) \
		$(JAVA_FILES_OPT) \
		$(JAVA_FILES_BE_INTERPRETER) \
		$(JAVA_FILES_BE_C) \
		$(JAVA_FILES_BE_EFFECTS) \
		$(JAVA_FILES_BE_JVM) \
		$(JAVA_FILES_BE_JVM_CLASSFILE) \
		$(JAVA_FILES_BE_JVM_RUNTIME) \
		$(JAVA_FILES_TOOLS) \
		$(JAVA_FILES_TOOLS_FZJAVA) \
		$(JAVA_FILES_TOOLS_DOCS)

.PHONY: lint-javadoc
lint-javadoc: $(CLASS_FILES_TOOLS) $(CLASS_FILES_TOOLS_FZJAVA) $(CLASS_FILES_TOOLS_DOCS)
	$(JAVAC) -Xdoclint:all,-missing --class-path $(CLASSES_DIR) -d $(CLASSES_DIR) \
		$(JAVA_FILES_UTIL) \
		$(JAVA_FILES_UTIL_UNICODE) \
		$(JAVA_FILES_AST) \
		$(JAVA_FILES_PARSER) \
		$(JAVA_FILES_IR) \
		$(JAVA_FILES_MIR) \
		$(JAVA_FILES_FE) \
		$(JAVA_FILES_FUIR) \
		$(JAVA_FILES_FUIR_ANALYSIS) \
		$(JAVA_FILES_FUIR_ANALYSIS_DFA) \
		$(JAVA_FILES_FUIR_CFG) \
		$(JAVA_FILES_OPT) \
		$(JAVA_FILES_BE_INTERPRETER) \
		$(JAVA_FILES_BE_C) \
		$(JAVA_FILES_BE_EFFECTS) \
		$(JAVA_FILES_BE_JVM) \
		$(JAVA_FILES_BE_JVM_CLASSFILE) \
		$(JAVA_FILES_BE_JVM_RUNTIME) \
		$(JAVA_FILES_TOOLS) \
		$(JAVA_FILES_TOOLS_FZJAVA) \
		$(JAVA_FILES_TOOLS_DOCS)

.PHONY: remove_unused_imports
remove_unused_imports:
	wget --output-document /tmp/google-java-format-1.21.0-all-deps.jar https://github.com/google/google-java-format/releases/download/v1.21.0/google-java-format-1.21.0-all-deps.jar
	$(JAVA) -jar /tmp/google-java-format-1.21.0-all-deps.jar -r --fix-imports-only  --skip-sorting-imports `find src/`


$(BUILD_DIR)/pmd.zip:
	mkdir -p $(@D)
	wget --output-document $@ https://github.com/pmd/pmd/releases/download/pmd_releases%2F7.3.0/pmd-dist-7.3.0-bin.zip

$(BUILD_DIR)/pmd: $(BUILD_DIR)/pmd.zip
	echo "7e56043b5db83b288804c97d48a46db37bba22861b63eadd8e69f72c74bfb0a8 $(BUILD_DIR)/pmd.zip" > $(BUILD_DIR)/pmd.zip.sha256
	sha256sum --check $(BUILD_DIR)/pmd.zip.sha256
	unzip $(BUILD_DIR)/pmd.zip -d $@

# this linter detects different things than standard java linter
# but gives a lot of suggestions.
# use grep, e.g.: make lint-pmd | grep 'UnusedLocalVariable'
#
.PHONY: lint-pmd
lint-pmd: $(BUILD_DIR)/pmd
	$(BUILD_DIR)/pmd/pmd-bin-7.3.0/bin/pmd check -d src -R rulesets/java/quickstart.xml -f text

# check the C runtime with clang-tidy. win.c needs the Windows headers, it is
# checked by lint-c-win.
#
# security.insecureAPI.DeprecatedOrUnsafeBufferHandling is disabled: it only
# suggests the C11 Annex K functions like memcpy_s, which glibc and macOS do
# not provide.
#
LINT_C_CLANG_TIDY = clang-tidy --checks=-clang-analyzer-security.insecureAPI.DeprecatedOrUnsafeBufferHandling --warnings-as-errors='*'

.PHONY: lint-c
lint-c:
	$(LINT_C_CLANG_TIDY) $(filter-out %/win.c,$(C_FILES)) -- -std=c11

# show env vars that can be used during development
#
.PHONY: show_development_env_vars
show_development_env_vars:
	grep -rhoE 'dev_flang_[A-Za-z0-9_]+=' . | sed 's/=//' | sort -u

.PHONY: regenerated_header_files
regenerated_header_files:
	$(FZ) -jvm -modules=clang -JLibraries=clang ./bin/fzextract.fz /usr/include/sodium.h > modules/sodium/src/native.fz
	$(FZ) -jvm -modules=clang -JLibraries=clang ./bin/fzextract.fz /usr/include/wolfssl/ssl.h > modules/wolfssl/src/native.fz
	$(FZ) -jvm -modules=clang -JLibraries=clang ./bin/fzextract.fz /usr/include/sqlite3.h > modules/sqlite/src/native.fz
# NYI: ENHANCEMENT: do not assume clang 19 and debian location
	C_INCLUDE_PATH="/usr/lib/llvm-19/include:$(C_INCLUDE_PATH)" $(FZ) -jvm -modules=clang -JLibraries=clang ./bin/fzextract.fz /usr/lib/llvm-19/include/clang-c/Index.h > modules/clang/src/native.fz

# check that the C runtime used on Windows compiles and passes clang-tidy,
# without a Windows machine. Requires 'sudo apt install gcc-mingw-w64-x86-64
# clang-tidy', clang-tidy finds the MinGW headers via --target.
#
# The Boehm GC is not available for MinGW on Linux, so a stub gc.h is
# generated that declares only what include/*.c use.
#
.PHONY: lint-c-win
lint-c-win:
	mkdir -p $(BUILD_DIR)/lint-c-win
	printf '%s\n' \
		'#include <stdlib.h>' \
		'#include <stdint.h>' \
		'#define GC_MALLOC(n) malloc(n)' \
		'#define GC_FREE(p) free(p)' \
		'#define GC_INIT()' \
		'uintptr_t GC_beginthreadex(void *, unsigned, unsigned (__stdcall *)(void *), void *, unsigned, unsigned *);' \
		> $(BUILD_DIR)/lint-c-win/gc.h
	x86_64-w64-mingw32-gcc -fsyntax-only -std=c11 -Wall -Wextra -Wno-unused-parameter \
		-I$(BUILD_DIR)/lint-c-win -I$(FZ_SRC)/include \
		$(FZ_SRC)/include/shared.c $(FZ_SRC)/include/win.c
	$(LINT_C_CLANG_TIDY) $(FZ_SRC)/include/shared.c $(FZ_SRC)/include/win.c -- \
		-std=c11 --target=x86_64-w64-mingw32 -I$(BUILD_DIR)/lint-c-win -I$(FZ_SRC)/include
