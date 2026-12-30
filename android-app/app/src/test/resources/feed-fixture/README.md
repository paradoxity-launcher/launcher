Feed fixture for `UpdateTest`, made with the publisher tool (`paradox feed`) and the Android
SDK's build tools, so the launcher's Kotlin readers are tested against what the Rust writer and
aapt2 / apksigner actually produce.

- `site/`: a feed with
  - two published builds of `fixture_game` (1.0 then 1.1, a code-only change packed with
    `--base`). Only the 1.1 pack is still hosted; both piece indexes are;
  - two builds of the launcher, `com.paradox.launcher` (`feed publish-apk`): versionCode 1, then
    versionCode 2 with a new `classes.dex`. Only the versionCode 2 APK is hosted; both indexes are.
- `installed-v1.paradox`: the game's 1.0 pack, as a player has it.
- `launcher-v1.apk`: the launcher's versionCode 1 APK, as a player has it installed (signed with
  fixture key A, APK Signature Scheme v2, like a Gradle build). The versionCode 2 APK in `site/` is
  signed with the same key (scheme v3).
- `launcher-other-cert.apk`: a versionCode 3 launcher signed with another key (B), not in the feed.
- `fixture.pub`: the public key that signed `site/feed.json`.

The private keys (feed key, keystores A and B) were thrown away. To remake everything, run
`..\..\make_feed_fixture.ps1` (in `app/src/test`); it makes new throwaway keys, rebuilds the APKs,
publishes both games and launchers again, and deletes the keys.
