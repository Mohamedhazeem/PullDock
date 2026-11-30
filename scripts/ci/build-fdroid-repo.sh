#!/usr/bin/env bash
# Build a signed F-Droid simple binary repo from a directory of APKs.
#
# Runs inside the official fdroidserver image (registry.gitlab.com/fdroid/fdroidserver),
# which bundles fdroid + apksigner + zipalign + aapt. It can also run locally if
# `fdroid` (pip install fdroidserver) and the Android build-tools are on PATH.
#
# Usage: build-fdroid-repo.sh <repo_dir> <keystore_path>
# Required env: FDROID_REPO_URL, FDROID_REPO_TITLE,
#               FDROID_KEYSTORE_PASSWORD, FDROID_KEY_PASSWORD
set -euo pipefail

REPO_DIR="${1:?usage: build-fdroid-repo.sh <repo_dir> <keystore_path>}"
KEYSTORE="${2:?keystore path required}"
: "${FDROID_REPO_URL:?FDROID_REPO_URL required}"
: "${FDROID_REPO_TITLE:?FDROID_REPO_TITLE required}"
: "${FDROID_KEYSTORE_PASSWORD:?FDROID_KEYSTORE_PASSWORD required}"
: "${FDROID_KEY_PASSWORD:?FDROID_KEY_PASSWORD required}"

if [ ! -d "$REPO_DIR" ]; then
  echo "repo dir not found: $REPO_DIR" >&2
  exit 1
fi
if [ ! -f "$KEYSTORE" ]; then
  echo "keystore not found: $KEYSTORE" >&2
  exit 1
fi

shopt -s nullglob
apks=("$REPO_DIR"/*.apk)
if [ ${#apks[@]} -eq 0 ]; then
  echo "no APKs found in $REPO_DIR" >&2
  exit 1
fi

cd "$REPO_DIR"

# 1) init config + keystore wiring (keystore itself is supplied, not generated).
fdroid init \
  --keystore "$KEYSTORE" \
  --keystorepass "$FDROID_KEYSTORE_PASSWORD" \
  --keypass "$FDROID_KEY_PASSWORD" \
  --repo-url "$FDROID_REPO_URL"

# 2) set title/description (init does not set these from flags on all versions).
cat >> config.yml <<EOF
repo_title: "$FDROID_REPO_TITLE"
EOF

# 3) create a fresh index config from the APKs present, then sign it.
fdroid update -c
fdroid update

echo "F-Droid repo built in $REPO_DIR"
ls -la "$REPO_DIR"