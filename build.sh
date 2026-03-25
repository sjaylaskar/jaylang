#!/usr/bin/env sh
# Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
set -eu

VERSION="0.13.2"
ROOT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
SRC_DIR="$ROOT_DIR/src/main/java"
BUILD_DIR="$ROOT_DIR/build"
CLASS_DIR="$BUILD_DIR/classes"
ALL_CLASS_DIR="$BUILD_DIR/all-classes"
SLIM_MANIFEST="$BUILD_DIR/manifest.mf"
ALL_MANIFEST="$BUILD_DIR/all-manifest.mf"
SLIM_JAR="$ROOT_DIR/lib/jaylang.jar"
ALL_JAR="$ROOT_DIR/lib/jaylang-all.jar"
ASM_STANDALONE="$ROOT_DIR/lib/asm-standalone.jar"
ASM_JAR="$ROOT_DIR/lib/asm.jar"
SOURCE_LIST="$BUILD_DIR/sources.txt"
MODULE_SOURCE_LIST="$BUILD_DIR/module-sources.txt"
MODULE_SRC_DIR="$ROOT_DIR/examples/modules/module-src"
MODULE_OUT_DIR="$ROOT_DIR/mods"
CLASSPATH_DEMO_SRC_DIR="$ROOT_DIR/examples/classpath/classlib-src"
CLASSPATH_DEMO_CLASS_DIR="$BUILD_DIR/classpath-demo-classes"
CLASSPATH_DEMO_SOURCE_LIST="$BUILD_DIR/classpath-demo-sources.txt"
CLASSPATH_DEMO_JAR="$ROOT_DIR/lib/demo-classlib.jar"
TOOLS_REPACK="$ROOT_DIR/tools/repackage_jdk_asm.py"

resolve_java_home() {
  if [ -n "${JAVA_HOME:-}" ]; then
    printf '%s\n' "$JAVA_HOME"
    return 0
  fi
  if ! command -v java >/dev/null 2>&1; then
    echo "java is required on PATH or JAVA_HOME must be set" >&2
    exit 1
  fi
  java -XshowSettings:properties -version 2>&1 | awk -F'= ' '/^[[:space:]]*java.home = / {print $2; exit}'
}

JAVA_HOME_DIR=$(resolve_java_home)
JAVA_BASE_JMOD="$JAVA_HOME_DIR/jmods/java.base.jmod"

resolve_asm() {
  if [ -f "$ASM_STANDALONE" ]; then
    ASM_DEP="$ASM_STANDALONE"
    ASM_MANIFEST="asm-standalone.jar"
    return 0
  fi
  if [ -f "$ASM_JAR" ]; then
    ASM_DEP="$ASM_JAR"
    ASM_MANIFEST="asm.jar"
    return 0
  fi
  if [ -f "$TOOLS_REPACK" ] && command -v python3 >/dev/null 2>&1 && [ -f "$JAVA_BASE_JMOD" ]; then
    python3 "$TOOLS_REPACK" "$JAVA_BASE_JMOD" "$ASM_JAR"
    ASM_DEP="$ASM_JAR"
    ASM_MANIFEST="asm.jar"
    return 0
  fi
  echo "Missing ASM dependency. Provide lib/asm-standalone.jar, lib/asm.jar, or tools/repackage_jdk_asm.py." >&2
  exit 1
}

build_demo_modules() {
  if [ ! -d "$MODULE_SRC_DIR" ]; then
    return 0
  fi
  find "$MODULE_SRC_DIR" -name '*.java' | sort > "$MODULE_SOURCE_LIST"
  if [ ! -s "$MODULE_SOURCE_LIST" ]; then
    return 0
  fi
  rm -rf "$MODULE_OUT_DIR"
  mkdir -p "$MODULE_OUT_DIR"
  javac --module-source-path "$MODULE_SRC_DIR" -d "$MODULE_OUT_DIR" @"$MODULE_SOURCE_LIST"
  echo "Built demo modules in $MODULE_OUT_DIR"
}

build_classpath_demo_jar() {
  if [ ! -d "$CLASSPATH_DEMO_SRC_DIR" ]; then
    return 0
  fi
  find "$CLASSPATH_DEMO_SRC_DIR" -name '*.java' | sort > "$CLASSPATH_DEMO_SOURCE_LIST"
  if [ ! -s "$CLASSPATH_DEMO_SOURCE_LIST" ]; then
    return 0
  fi
  rm -rf "$CLASSPATH_DEMO_CLASS_DIR"
  mkdir -p "$CLASSPATH_DEMO_CLASS_DIR"
  javac -d "$CLASSPATH_DEMO_CLASS_DIR" @"$CLASSPATH_DEMO_SOURCE_LIST"
  jar --create --file "$CLASSPATH_DEMO_JAR" -C "$CLASSPATH_DEMO_CLASS_DIR" .
  echo "Built $CLASSPATH_DEMO_JAR"
}

rm -rf "$CLASS_DIR" "$ALL_CLASS_DIR"
mkdir -p "$CLASS_DIR" "$ALL_CLASS_DIR" "$ROOT_DIR/lib" "$BUILD_DIR"
resolve_asm
find "$SRC_DIR" -name '*.java' | sort > "$SOURCE_LIST"
javac -cp "$ASM_DEP" -source 21 -target 21 -d "$CLASS_DIR" @"$SOURCE_LIST"
printf 'Main-Class: jaylang.cli.Main\nClass-Path: %s\nImplementation-Title: JayLang\nImplementation-Version: %s\nImplementation-Vendor: Subhajoy Laskar\n' "$ASM_MANIFEST" "$VERSION" > "$SLIM_MANIFEST"
jar --create --file "$SLIM_JAR" --manifest "$SLIM_MANIFEST" -C "$CLASS_DIR" .
cp -R "$CLASS_DIR"/. "$ALL_CLASS_DIR"/
(
  cd "$ALL_CLASS_DIR"
  jar xf "$ASM_DEP"
  rm -rf META-INF
)
printf 'Main-Class: jaylang.cli.Main\nImplementation-Title: JayLang\nImplementation-Version: %s\nImplementation-Vendor: Subhajoy Laskar\n' "$VERSION" > "$ALL_MANIFEST"
jar --create --file "$ALL_JAR" --manifest "$ALL_MANIFEST" -C "$ALL_CLASS_DIR" .
build_demo_modules
build_classpath_demo_jar
echo "Built $SLIM_JAR"
echo "Built $ALL_JAR"
