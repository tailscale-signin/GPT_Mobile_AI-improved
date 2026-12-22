# Play Feature Delivery integration

The opt-in Play build uses an Android App Bundle and Google Play's on-demand
installation API. Build with:

    bash gradlew :app:bundleRelease -PplayFeatureDelivery=true

Provision the verified memory model and the source-bound release profile before
building, as for the regular release. Publish to an internal testing track to
verify installation on a Play-enabled device. Play manages module signatures,
versions and updates with the app bundle.

## Delivery layout

Marketplace requests six user-facing plugins. Local AI and Voice share the
`compute` module. Voice and Offline Memory share the `speech` native runtime.
Each request includes missing dependencies in one Play installation session.
Marketplace requests removal through Play as well. Shared dependencies remain
installed while another installed plugin requires them. Play schedules removal
in the background, and Marketplace checks the installed module inventory when
the app resumes and while a removal is pending. Imported models and user data
remain in private storage.

Image Studio delivers the diffusion native library. Local AI delivers the GGUF
native runtime, with shared compute libraries in `compute`. Voice delivers its
native engine and bundled voice assets, and Offline Memory delivers the pinned
sentence encoder. Document Studio delivers the parser implementation. Maps
delivers MapLibre's native libraries. The host retains UI, integration code and
some shared SDK Java classes in the base APK.

The build extracts native libraries from the resolved, verified AARs using
`gradle/play-native-ownership.json`. The bundle check rejects missing payloads
and native libraries or model assets in the wrong module. The GitHub APK path
remains the default when the Play property is omitted.

## Qualification

Build and inspect the bundle with the Play delivery qualification workflow.
Publish to an internal testing track and test installation, cancellation,
shared dependencies, model imports, inference and migration on a Play-enabled
device. Verify native loading and storage after each installation. These device
checks remain required before production publication.

Google Play may ask for download consent, especially for large modules.
Imported models and user data remain in private app storage.

## Signed Play bundle

Run **Signed Play delivery bundle** on main to qualify the exact source and
produce a signed AAB artifact. The workflow uses the protected
`google-play-upload` environment. Configure its Play upload keystore secrets
`PLAY_UPLOAD_KEYSTORE_BASE64`, `PLAY_UPLOAD_KEYSTORE_PASSWORD`,
`PLAY_UPLOAD_KEY_ALIAS` and `PLAY_UPLOAD_KEY_PASSWORD`, and the lowercase
SHA-256 certificate fingerprint variable `PLAY_UPLOAD_CERT_SHA256`.
The upload key can differ from the GitHub APK signing key.

The workflow creates a signed artifact for Play Console. It does not upload
or publish to a Play track. Use an internal testing track to verify the
one-tap flow on a Play-enabled device before promoting to production.
Google Play may require its own download consent. There is no separate APK
installer or unknown-sources permission in the Play build.

Play install sessions are tracked for the lifetime of the application and
reconnected after process restart. Returning to Marketplace shows progress
or any confirmation required by Google Play.
