# Releasing haven-mobile

Releases are a signed tag plus a GitHub release; the `android` workflow builds
the APK and uploads it. Order matters — follow it exactly.

## Steps

1. Land the change on `main` and wait for the `android` run to go fully green
   (`build` and `startup-smoke`). `startup-smoke` boots the x86_64 APK on an
   emulator and asserts MainActivity comes up crash-free (and that watch deep
   links stage harmlessly pre-connect), so a tag should never point at an APK
   that dies on launch.
2. Tag the commit — **signed, before anything else**:
   ```bash
   SHA=$(git rev-parse --short HEAD)
   git tag -s "v0.1.N-$SHA" -m "v0.1.N-$SHA — <one-line description>" HEAD
   git push origin "v0.1.N-$SHA"
   ```
   Tag scheme is `v0.1.<next>-<short-sha>` (see existing releases). Bump the
   middle number by one from the latest release.
3. Create the release **immediately after pushing the tag** (the tag run's
   upload step needs the release to exist; use the full SHA — short SHAs are
   rejected as `target_commitish`):
   ```bash
   FULL=$(git rev-parse HEAD)
   gh release create "v0.1.N-$SHA" \
     --title "v0.1.N-$SHA — <one-line description>" \
     --notes "<what changed>" \
     --target "$FULL"
   ```
4. Watch the tag run and confirm the APK lands on the release:
   ```bash
   gh run watch <run-id> --exit-status
   gh release view "v0.1.N-$SHA" --json assets --jq '.assets[] | .name'
   ```

## Signing

Release builds are debug-signed until the owner adds a real keystore as CI
secrets — at which point no code change is needed: the workflow decodes the
keystore and `:app`'s release signing config picks it up from the environment.

To enable (one-time, owner-held):

```bash
keytool -genkeypair -v -keystore release.keystore -alias haven-mobile \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 release.keystore   # → secret HAVEN_KEYSTORE_BASE64
```

Add four repository secrets: `HAVEN_KEYSTORE_BASE64` (the base64 above),
`HAVEN_KEYSTORE_PASSWORD`, `HAVEN_KEY_PASSWORD`, `HAVEN_KEY_ALIAS`
(`haven-mobile` above). Back the keystore up offline outside CI/GitHub:
whoever holds it can update every installed copy, and losing it means
existing installs can never upgrade in place (they'd need to uninstall).
Until the secrets exist, "Decode release keystore" is a no-op log line and
artifacts stay debug-signed (installable, not Play-submittable).

## APK variants

The `android` workflow uploads two artifacts:

|Name|What|
|-|-|
|`app-release.apk`|Universal **release** APK (R8-minified, debug-signed pending a real keystore): every ABI in one file. This is the primary artifact attached to the release.|
|`app-arm64-v8a-release.apk`|arm64-only twin of the universal release APK (~55 MiB vs ~156 MiB) — the one most phones should download. Same signing/minification. Attached alongside the universal.|
|`app-debug.apk`|Universal debug APK, attached alongside the release APK as a fallback while minified builds accumulate device cycles.|
|`app-release-x86_64`|x86_64-only release APK (workflow artifact, not on the release page), for an Android emulator or a ChromeOS device. `startup-smoke` boots this artifact, so it is the shrink-regression gate for the universal release build above.|

The x86_64 artifact is built with `./gradlew :app:assembleDebug -Pabi=x86_64`
(`-Pabi=arm64-v8a,x86_64` builds one APK per ABI); without `-Pabi` the APK
stays universal. It is the same build with fewer packaged ABIs, so the
x86_64 emulator startup job that gates `app-debug` covers it too.

## Why this order

- `gh release create` mints its own **unsigned** tag if the name doesn't exist
  yet. Creating the release first therefore blocks the signed tag (`Updates
  were rejected because the tag already exists`). Signed tag first avoids it.
- The workflow uploads with `gh release upload`, which fails if the release
  doesn't exist — so the release must be created before the tag run's build
  job finishes. Creating it right after the push wins that race by minutes.
