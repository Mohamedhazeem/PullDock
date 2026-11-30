# PullDock — own F-Droid repo

This directory configures a **F-Droid "simple binary repo"** for PullDock. It lets
F-Droid clients — **F-Droid, Droid-ify, Neo Store** — install and update PullDock by
adding a single repo URL, without going through the official F-Droid catalog.

It is **not a separate codebase**. The repo is generated from the signed APKs already
attached to [GitHub Releases](https://github.com/Mohamedhazeem/PullDock/releases) and
published to the `gh-pages` branch of this same repository (GitHub Pages).

## How it fits together

```
main branch (this repo)                     gh-pages branch (GitHub Pages)
  ├── app/ ...        source of truth   →    ├── index-v1.jar      ← signed catalog
  ├── fdroid/         this config            ├── index.json
  └── releases/*.apk  signed APKs     →    └── <apk files>
        │                                   ▲
        └──── published by .github/workflows/fdroid-repo.yml ──┘
                                                   ↑
                       Droid-ify / Neo Store / F-Droid read this URL:
                       https://mohamedhazeem.github.io/PullDock/repo
```

## One-time setup

1. **Create the repo signing key** (separate from the app key `release.keystore`):

   ```bash
   scripts/ci/generate-fdroid-keystore.sh
   ```

   It prints three values. Add them as GitHub **repository secrets**
   (Settings → Secrets and variables → Actions):

   - `FDROID_KEYSTORE_B64` — base64 of the generated `.jks`
   - `FDROID_KEYSTORE_PASSWORD`
   - `FDROID_KEY_PASSWORD`

   Back up the keystore + password. Losing the repo key changes the signing identity,
   and clients must remove and re-add the repo.

2. **Enable GitHub Pages**: Settings → Pages → *Deploy from a branch* → `gh-pages`.

3. **Publish**: the `F-Droid Repo` workflow runs automatically whenever a release is
   published. To publish an existing tag manually, run the workflow via
   *Actions → F-Droid Repo → Run workflow* and enter the tag (e.g. `v0.3.0`).

## For users

Add this URL in F-Droid / Droid-ify / Neo Store (Repositories → add):

```
https://mohamedhazeem.github.io/PullDock/repo
```

The fingerprint of the repo signing key is shown in the client when the repo is added;
verify it matches the value printed by the keystore helper.

## Local testing

With `fdroid` (fdroidserver) and Android build-tools installed:

```bash
mkdir -p /tmp/fdroidtest/repo
cp app/build/outputs/apk/release/*.apk /tmp/fdroidtest/repo/
# generate a throwaway keystore for testing, then:
FDROID_REPO_URL=https://mohamedhazeem.github.io/PullDock/repo \
FDROID_REPO_TITLE=PullDock \
FDROID_KEYSTORE_PASSWORD=... FDROID_KEY_PASSWORD=... \
  scripts/ci/build-fdroid-repo.sh /tmp/fdroidtest/repo /path/to/test.jks
```

Or run the exact CI container step locally against a built repo directory.

## Notes / limits

- The F-Droid repo ships the **arm64-v8a** APK only (~83 MB). The universal APK is
  148 MB and exceeds GitHub's 100 MB push limit, so x86_64/universal stay on
  [GitHub Releases](https://github.com/Mohamedhazeem/PullDock/releases). arm64 covers
  virtually all phones.
- Repo signing key (SHA-256 fingerprint), shown by clients when the repo is added:
  `B6 EC AB 9E C4 7D CF 1E 64 99 FD 15 BF A1 D4 BC A8 86 83 04 CF C2 55 DF 10 15 00 74 A4 DA 81 59`
- This repo is **unsigned by F-Droid** (it is your own repo, signed with your repo key),
  which is exactly what Droid-ify/Neo Store custom repos expect.
- Getting into the **official** F-Droid catalog is a separate, harder process
  (F-Droid builds from source; native/Python deps must be vendored). See the repo
  `AGENTS.md` / project docs for that path.