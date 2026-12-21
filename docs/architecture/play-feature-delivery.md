# Play Feature Delivery integration

The opt-in Play build uses an Android App Bundle and Google Play's on-demand
installation API. Build with:

    bash gradlew :app:bundleRelease -PplayFeatureDelivery=true

Provision the verified memory model and the source-bound release profile before
building, as for the regular release. Publish to an internal testing track to
verify installation on a Play-enabled device. Play manages module signatures,
versions and updates with the app bundle.

## Current scope

Image Studio's native diffusion library is delivered by the on-demand
`images` module. Its UI and service remain in the base app. The Marketplace
requests the module, observes progress and offers Play's confirmation when
required. Imported model files remain in the app's private storage.

Local AI, Voice, Offline Memory, Document Studio and Maps still ship in the
base app in this opt-in build. Extracting their code and native dependencies
into on-demand modules remains necessary to achieve the six-plugin target.
The GitHub APK distribution is unchanged when the property is omitted.

Do not publish the opt-in build as a complete six-plugin release until bundle
contents, Play installation, migration, inference and storage are verified.
Google Play may ask for download consent, especially for large modules.
