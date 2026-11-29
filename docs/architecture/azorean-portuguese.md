# Portugal and Azores voice-mode language identity

The reply language is independent of the installed speaking voice and microphone
language. **Portuguese (Portugal)** retains `pt-PT` wherever that locale is
selected for text or recognition; selecting **Azores** adds `PT-20` and an island
preference. Neither action claims
that a native-qualified Azorean acoustic voice is installed. The optional
[Portuguese Android voice pack](../android/portuguese-android-speech.md) supplies
two real European Portuguese voices with experimental São Miguel pronunciation.
The bundled Pocket `rafael` voice remains Brazilian Portuguese, `pt-BR`.

## Regional target and references

New explicit Azores selections start with **São Miguel**. All nine islands and
an unspecified-island choice remain available. Existing saved Azores preferences
without an island remain unspecified. The language engine receives `pt-PT`;
region and island are separate app metadata, never an invented provider locale.

The user's Jorge Ferreira and Starlight references guided this initial target:

- [LusoPRESS's interview with Jorge Ferreira](https://lusopress.tv/2024/05/09/jorge-ferreira-o-sonho-americano-do-musico-acoriano/)
  describes his journey from São Miguel to the United States.
- [Camões TV's interview with Tony de Melo](https://camoestv.com/sentir-pensar-e-agir/tony-de-melo/)
  identifies Starlight's leader with Ribeira Quente, São Miguel, and Canada.
- [Onda Livre's Jorge Ferreira interview](https://ondalivrefm.net/2024/11/08/entrevista-a-jorge-ferreira/)
  supplies another spoken-interview lead.

These are reference leads, not a phonetic analysis: no artist recording was
downloaded, listened to, used for model conditioning, or included in a corpus by
this change. Birthplace does not establish an individual's measured accent.
Native-listener review should distinguish São Miguel/Micaelense and diaspora
variation, using actual supplied speech rather than assigning traits from an
artist's name. No artist is offered as a preset or cloned voice.

### Listening criteria from primary research

[Krämer (2017)](https://researchportal.vub.be/en/publications/front-rounded-vowels-in-azorean-portuguese-a-reappraisal/)
uses São Miguel atlas material to describe front rounded vowels in both stressed
and unstressed syllables, including variation between `[ø]`, `[øj]` and `[øw]`.
Include different stress positions and steady versus changing vowel sounds in
the review of supplied recordings; do not apply one forced pronunciation to
every speaker.

[Silva (2008)](https://www.researchgate.net/publication/304212973_The_Persistence_of_Stereotyped_Dialect_Features_among_Portuguese-American_Immigrants_from_Sao_Miguel_Azores)
reports differing vowel patterns in a four-person Portuguese-American family
with Nordeste roots. This small case study supports keeping speaker and diaspora
observations separate; it is not an estimate for the whole community. Record
actual words, timestamps, stress position and confidence when comparing the
requested interview references with candidate speech. Cadence and intonation
need their own listening observations. Neither paper establishes either artist's
individual pronunciation.

## App behavior

`VoiceLanguageIdentity` canonicalizes language aliases while keeping explicit
Portugal and Brazil locales distinct. `VoicePortugueseProfile` stores the region,
island and normalized experimental pronunciation strength. Ordinary reply preferences have their own language and output mode;
they no longer derive the requested reply language from the microphone locale.
Legacy users without an explicit reply-language preference retain the active
physical voice's language when the backend finishes loading.

The language dialog offers Portugal and Azores, with an explicit download for
the two-voice Portuguese pack. Compatible installed speech can produce ordinary
replies and translated output. Explicit text-only preferences and missing packs
remain **text-only**. Model
instructions request European Portuguese spelling, preserve grounded regional
vocabulary and names, and avoid invented dialect words or phonetic spellings.
The regional choice itself is not evidence that a specific speaker uses a
particular pronunciation.

No Portugal voice is inferred from a Brazilian voice. An unavailable ordinary
or translated destination does not open a synthesis factory, prewarm an
unrelated voice, wait for a missing voice pack, or route to Android TTS. The
reply remains readable in voice mode even with speech captions switched off.
An active conversation can resume listening after an admitted text-only reply;
the user's spoken-replies opt-out and stop/lifecycle ownership still take
precedence. Replay checks the accepted reply's language before opening audio.

Translation pairs retain language, explicit output mode, voice and regional
metadata per side. Accepted Portuguese speech settings are stored with durable
request/timeline JSON; replay uses that accepted profile after settings changes.
Legacy Portuguese replies without captured speech metadata remain unknown. A bare detected `pt` can select the unique Portuguese side of a pair;
`pt-PT` never resolves to `pt-BR`. A Portugal/Brazil pair requires an explicit
source selection because detecting Portuguese does not establish its variety.
The English or other supported destination retains its own installed voice.

Legacy `pt-PT-azores` pronunciation dictionaries migrate into the app-scoped
`pt-PT@azores` key without discarding user entries. This dictionary key is not
sent as an ASR language tag. Native recognition uses `pt-PT` and preserves the
selected CPU or NPU route. Automatic compute selection remains NPU on verified
supported devices and CPU otherwise; execution does not switch processors after
admission.

## Actual speech and acoustic qualification

- [Android Portuguese speech](../android/portuguese-android-speech.md): optional
  pinned F3/M1 voices, full local frontend, actual JNI CPU synthesis, bounded
  phrase streaming, duration-derived captions, Sonic tempo, verified installation
  and accepted-profile replay. Mainland, Light and Expanded choices have explicit
  scope; unsupported rounded-front vowels and other island accents are not
  fabricated. Host tests include the production model and app adapter.

- [Mainland-to-São-Miguel bridge](../android/azorean-dialect-bridge.md):
  a pinned, publisher-labeled `pt-PT` Piper baseline, contextual phoneme plans,
  paired CPU synthesis on identical written sentences, and blinded human review.
  The initial experiment removes the final rhotic only in `comer` and `passear`;
  it preserves other phones and neutral timing. The broader research profile
  requires front-rounded vowel support. The pinned baseline lists `y` but has
  no reported training occurrences, so that substitution is rejected before
  synthesis. No output is described as a complete, listener-qualified accent
  or an Android-importable Piper voice. Speaker identity remains a listening question
  even though both arms use the same model and speaker.
- [Supplied video reference workflow](../android/azorean-video-reference-workflow.md):
  registers the user's six exact videos, keeps caption-derived research distinct
  from acoustic evidence, prepares explicitly reviewed local speech intervals,
  and binds source/stream/channel/speaker provenance into Pocket candidates.
  Original-audio confirmation matters because an automatic dub was exposed by
  one source. The original public retrieval checkpoint did not retrieve source
  audio; later private uploads and their provisional analysis are not committed
  as training data. Demonstrations, report narration and unresolved speaker
  origins retain separate source roles.
- [CPU Pocket candidate workflow](../android/pocket-portuguese-custom-voice.md):
  pinned local Portuguese model assets, separately supplied reference speech and
  permission, upstream voice-state export, exact PCM streaming, and blinded
  listener comparison. An exported upstream state is not an Android LiteRT voice
  import. No real candidate was generated during this change.
- [ASR evaluation workflow](../benchmarks/azorean-asr-evaluation.md):
  supplied human recordings and verified orthographic transcripts, island and
  diaspora cohorts, speaker-separated splits, exact file/run identities, and
  WER/CER with explicit missing/failed/cancelled coverage. It neither runs a model
  nor treats a failed NPU run as a CPU success.

Host model execution, Kotlin/Compose regressions and recorded source identities
establish only their tested synthesis, routing, persistence, ownership, UI and
evaluation contracts. They do not establish recognition accuracy,
naturalness, artist similarity, physical microphone latency, Android custom-state
compatibility or NPU execution. Qualifying an Azorean speaking voice requires
the actual model assets, appropriate recordings, native listeners and target
device evidence.
