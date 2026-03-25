#!/usr/bin/env sh
# Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
set -eu

VERSION="0.13.2"
ROOT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
DIST_ROOT_NAME="jaylang"
STAGE_DIR="$ROOT_DIR/build/$DIST_ROOT_NAME"
ZIP_FILE="$ROOT_DIR/jaylang-${VERSION}-dist.zip"

"$ROOT_DIR/build.sh"
rm -rf "$STAGE_DIR"
mkdir -p "$STAGE_DIR"
cp -R "$ROOT_DIR/bin" "$STAGE_DIR/bin"
cp -R "$ROOT_DIR/examples" "$STAGE_DIR/examples"
cp -R "$ROOT_DIR/src" "$STAGE_DIR/src"
cp -R "$ROOT_DIR/lib" "$STAGE_DIR/lib"
if [ -d "$ROOT_DIR/mods" ]; then
  cp -R "$ROOT_DIR/mods" "$STAGE_DIR/mods"
fi
if [ -d "$ROOT_DIR/tools" ]; then
  cp -R "$ROOT_DIR/tools" "$STAGE_DIR/tools"
fi
if [ -d "$ROOT_DIR/LICENSES" ]; then
  cp -R "$ROOT_DIR/LICENSES" "$STAGE_DIR/LICENSES"
fi
cp "$ROOT_DIR/README.md" "$STAGE_DIR/README.md"
cp "$ROOT_DIR/LICENSE" "$STAGE_DIR/LICENSE"
cp "$ROOT_DIR/NOTICE" "$STAGE_DIR/NOTICE"
cp "$ROOT_DIR/THIRD_PARTY_NOTICES.md" "$STAGE_DIR/THIRD_PARTY_NOTICES.md"
cp "$ROOT_DIR/CHANGELOG.md" "$STAGE_DIR/CHANGELOG.md"
cp "$ROOT_DIR/CONTRIBUTING.md" "$STAGE_DIR/CONTRIBUTING.md"
cp "$ROOT_DIR/SECURITY.md" "$STAGE_DIR/SECURITY.md"
cp "$ROOT_DIR/CODE_OF_CONDUCT.md" "$STAGE_DIR/CODE_OF_CONDUCT.md"
cp "$ROOT_DIR/SUPPORT.md" "$STAGE_DIR/SUPPORT.md"
cp "$ROOT_DIR/RELEASING.md" "$STAGE_DIR/RELEASING.md"
cp "$ROOT_DIR/build.sh" "$STAGE_DIR/build.sh"
cp "$ROOT_DIR/dist.sh" "$STAGE_DIR/dist.sh"
cp "$ROOT_DIR/smoke_test.sh" "$STAGE_DIR/smoke_test.sh"
cp "$ROOT_DIR/release_bundle.sh" "$STAGE_DIR/release_bundle.sh"
cd "$ROOT_DIR/build"
rm -f "$ZIP_FILE"
zip -qr "$ZIP_FILE" "$DIST_ROOT_NAME"
echo "Built $ZIP_FILE"
