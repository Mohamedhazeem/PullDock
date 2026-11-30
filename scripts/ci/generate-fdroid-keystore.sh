#!/usr/bin/env bash
# One-time helper: create the F-Droid repo signing keystore and print the GitHub
# repository secrets to add. The repo key is SEPARATE from the app signing key
# (release.keystore) on purpose — keep them distinct.
#
# Usage: scripts/ci/generate-fdroid-keystore.sh [output.jks]
set -euo pipefail

OUT="${1:-fdroid-repo-keystore.jks}"
PASS="$(openssl rand -base64 24)"

if [ -f "$OUT" ]; then
  echo "refusing to overwrite existing keystore: $OUT" >&2
  exit 1
fi

keytool -genkeypair -v \
  -keystore "$OUT" \
  -alias fdroidrepo \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -storepass "$PASS" -keypass "$PASS" \
  -dname "CN=PullDock F-Droid Repo, O=PullDock, C=US"

echo
echo "Created: $OUT"
echo
echo "Add these GitHub repository secrets (Settings -> Secrets and variables -> Actions):"
echo "  FDROID_KEYSTORE_B64      = $(base64 -w0 "$OUT")"
echo "  FDROID_KEYSTORE_PASSWORD = $PASS"
echo "  FDROID_KEY_PASSWORD      = $PASS"
echo
echo "Back up $OUT and the password somewhere safe. Losing the repo key means"
echo "clients must re-add the repo (signing identity changes)."