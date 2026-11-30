#!/usr/bin/env bash
# Build a signed F-Droid simple binary repo from a directory of APKs.
#
# Writes config.yml (repo URL + keystore + passwords from env), then generates and
# signs the index with the `fdroid` CLI (fdroidserver). Requires apksigner/zipalign/
# aapt on PATH (Android build-tools) and ANDROID_HOME/ANDROID_SDK_ROOT set.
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

[ -d "$REPO_DIR" ] || { echo "repo dir not found: $REPO_DIR" >&2; exit 1; }
[ -f "$KEYSTORE" ] || { echo "keystore not found: $KEYSTORE" >&2; exit 1; }

shopt -s nullglob
apks=("$REPO_DIR"/*.apk)
[ ${#apks[@]} -gt 0 ] || { echo "no APKs found in $REPO_DIR" >&2; exit 1; }

cd "$REPO_DIR"

# The repo signing key alias is "fdroidrepo" (see generate-fdroid-keystore.sh).
cat > config.yml <<EOF
repo_url: "$FDROID_REPO_URL"
repo_title: "$FDROID_REPO_TITLE"
repo_description: |
  PullDock is a native Android app for managing authorized media downloads and
  BitTorrent transfers in one queue. For content you own or have permission to
  download.
keystore: "$KEYSTORE"
keystorepass: "$FDROID_KEYSTORE_PASSWORD"
keypass: "$FDROID_KEY_PASSWORD"
repo_keyalias: "fdroidrepo"
EOF
chmod 600 config.yml

# fdroid indexes APKs from the repo_dir ("repo") subdir, so stage them there.
mkdir -p repo
cp -f "${apks[@]}" repo/

# Create a fresh index config from the APKs present, then sign it into index-v1.jar.
fdroid update -c
fdroid update

echo "F-Droid repo built in $REPO_DIR"
ls -la "$REPO_DIR"