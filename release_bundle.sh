#!/usr/bin/env sh
# Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
set -eu

ROOT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
VERSION="0.13.2"
RELEASE_DIR="$ROOT_DIR/release"
SOURCE_ZIP="$RELEASE_DIR/jaylang-${VERSION}-source.zip"
DIST_ZIP="$ROOT_DIR/jaylang-${VERSION}-dist.zip"
CHECKSUMS="$RELEASE_DIR/SHA256SUMS"

mkdir -p "$RELEASE_DIR"
"$ROOT_DIR/build.sh"
"$ROOT_DIR/smoke_test.sh"
"$ROOT_DIR/dist.sh"

rm -f "$SOURCE_ZIP"
if command -v git >/dev/null 2>&1 && [ -d "$ROOT_DIR/.git" ]; then
  (cd "$ROOT_DIR" && git archive --prefix=jaylang/ --format=zip --output "$SOURCE_ZIP" HEAD)
else
  SOURCE_STAGE="$ROOT_DIR/build/source-stage"
  rm -rf "$SOURCE_STAGE"
  mkdir -p "$SOURCE_STAGE/jaylang"
  (
    cd "$ROOT_DIR"
    find . -mindepth 1 -maxdepth 1 \
      ! -name build \
      ! -name out \
      ! -name release \
      ! -name .git \
      -exec cp -R {} "$SOURCE_STAGE/jaylang/" \;
  )
  (
    cd "$SOURCE_STAGE"
    zip -qr "$SOURCE_ZIP" jaylang \
      -x 'jaylang/build/*' 'jaylang/out/*' 'jaylang/release/*' 'jaylang/.git/*' 'jaylang/*.class'
  )
fi

cd "$ROOT_DIR"
sha256sum "$DIST_ZIP" "$SOURCE_ZIP" lib/jaylang.jar lib/jaylang-all.jar > "$CHECKSUMS"
echo "Release bundle ready in $RELEASE_DIR"
