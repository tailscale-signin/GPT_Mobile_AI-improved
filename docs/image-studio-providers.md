# Image Studio provider guide

## Start with one renderer

1. Open **Plugins & Tools → Image Studio → Free Image Providers**. Turn on **Enable providers**. This also turns on **Free only**, which blocks metered image profiles, OpenRouter image generation and Gemini image generation. Existing chat profiles stay intact.
2. Choose the provider, read its privacy and billing details and confirm access. Use your own API key on the device where indicated. Do not embed company keys in the APK. Saving checks the format locally. The first approved request tests access.
3. In a regular chat, enter `/image A brass lantern on a slate table`. Open **Advanced settings → Free providers**, pick the model and review the destination, input photos and estimated usage. **Send and render** authorizes that request. Automatic routing stays on Gateway or Device.
4. For editing, attach a photo and choose an operation before selecting the model. **AI Horde** has its own destination. Cloud text recognition is available from the focused photo editor. **Batch → Use as Image Studio prompt** creates an editable draft, with no automatic submission. Existing results can be passed to 3D Studio through the usual image selection flow.

For a quick trial without a key, enable one of the public previews and use an innocuous prompt. Use a Workers Free account with an account ID and a scoped Workers AI token for Cloudflare. Choose Schnell for drafts or Klein 4B for edits. LightCanvas includes transparent artwork. ImageKit includes background removal and upscaling.

**Free only is a local spending guard.** The app cannot see all activity on an account, verify that a card is absent or predict a change in terms. Use a separate account with billing and automatic top-ups disabled. Credit, IP, time and per-account limits can be shared outside the app. Confirm current access and commercial rights with the provider.

## Profiles available with Free only

Each link leads to the service or its documentation. The estimates below reflect the configured limits. They are not promises of service availability.

| Provider | Use in Nexus | Limits and setup |
| --- | --- | --- |
| [Cloudflare Workers AI](https://developers.cloudflare.com/workers-ai/platform/pricing/) | Schnell and Klein 4B/9B | 10,000 neurons per UTC day. Up to four references on Klein. The upload copies fit inside 496 × 496. The local estimate reserves one full input megapixel per reference. |
| [LightCanvas AI](https://lightcanvasai.com/en/image-generation-api/) | Ming and Z-Image generation, remix and transparent output | 10 standard images daily. Serialized requests. Checks remaining free usage before submission. |
| [AI Horde](https://github.com/Haidra-Org/AI-Horde) | Community generation | Anonymous 512-square or registered key with optional model refresh. Local registered cap of 100 outputs daily. Volunteer workers receive prompts. Queue and kudos affect availability. |
| [Pollinations Classic](https://github.com/pollinations/pollinations/blob/main/gen.pollinations.ai/src/docs/quick-start.md) | Public watermarked Sana previews | No key. One request per 45 seconds per IP. Prompt in URL. |
| [Anoman AI](https://www.anoman.io/docs/endpoints/images) | Fast generation | Five daily and 50 monthly. Verified email and capacity required. |
| [ImageKit](https://imagekit.io/docs/how-pricing-works) | Creation, edits, variations, fill, cutout, retouch and upscale | 650 shared extension units monthly. Enter the ImageKit ID and private key. Source deletion is best effort. Delivery URLs can be cached. |
| [Sikasio Image Gen API](https://img-gen-api.sikasio.com/) | Flash, Studio and Vivid | 25 credits monthly, six daily, three hourly. One request per minute. Cached links may be public. |
| [ImageAPI.org](https://imageapi.org/pricing) | Schnell | Watermark. Ten daily and 300 monthly. |
| [GrexLabs](https://www.grexlabs.in/image-api) | Experimental generation and edits | Advertised 100 per IP per day. No key. Multiple third parties may process content. |
| [placeholdr.dev](https://placeholdr.dev/) | Public mockups | 30 per day. Use fewer than 120 characters. Prompts appear in URLs. |
| [Hugging Face ZeroGPU Spaces](https://huggingface.co/docs/hub/spaces-zerogpu) | Anonymous public Gradio Space | Choose a Space you have permission to use. Enter subdomain/endpoint, such as owner-demo/predict. Only one string input and one image file returned from the same Space are supported. No token is transmitted. Two jobs per day locally. A ZeroGPU time allowance is separate. |
| [Cutout Labs](https://www.cutoutlabs.com/docs) | PNG cutout | 150 monthly. No resale of raw API access. |
| [Poof](https://poof.bg/pricing) | PNG cutout | 100 monthly, shared with video. Four per minute. |
| [useknockout](https://useknockout.com/) | PNG cutout | 30 monthly. The free plan covers a subset of tools. |
| [FAPIhub](https://fapihub.com/) | PNG cutout | 100 monthly. Ten per minute. Upload copies are size limited. |
| [OCR.space](https://ocr.space/ocrapi) | Cloud text recognition | 25,000 monthly and 500 per public IP daily. Uploads use JPEG under 1 MB. |
| [Azure Vision](https://azure.microsoft.com/en-us/pricing/details/computer-vision/) | Cloud text recognition | Existing Azure F0 resource. Enter its lowercase name and key. 5,000 monthly, 20 per minute. Image Analysis 4.0 is scheduled to retire in September 2028. |

## Restricted profiles

These profiles require turning off **Free only**. An account with paid credit can be charged. The app still requires review. A local cap limits attempts on this installation and does not represent a provider grant.

| Provider | Use in Nexus | Limits and setup |
| --- | --- | --- |
| [Cloudinary Image Generation](https://production.cloudinary.com/documentation/image_generation_addon) | Economy generation and edits | Cloud name and own API key/secret pair. Ten jobs monthly locally. Verify add-on access and storage. Check source cleanup in your account. |
| [Vercel AI Gateway](https://vercel.com/docs/ai-gateway/pricing) | Recraft Flash, Seedream 4.5 and Klein 4B | Local US$5 monthly estimate. Verify grant eligibility, plan use and actual cycle dates. Buying credit can end the grant. |
| [CLōD](https://clod.io/free-cheap-ai) | Schnell | Five daily locally. Confirm model eligibility. Media is stored. |
| [ClipCloud](https://clipcloud.cliplabs.top/openai/) | HD-HQ | 25 daily. The provider spends paid balance first. |
| [ImageRouter](https://imagerouter.io/pricing/) | Free-tagged Qwen and Nano Banana models | Three daily. Requests use ephemeral base64 output. Model availability changes. |
| [Ximilar](https://www.ximilar.com/pricing/) | Fast or precise cutout | Shared credits. Ten monthly locally. Results may be stored. |
| [Erase.bg](https://www.erase.bg/g/api/remove-background) | Background removal from a hosted file | Enter your Pixelbin cloud/zone. Choose the hosted cutout model explicitly in Create, Original style. Enter an existing file path such as props/gate.png. No local upload. Public URL. Three attempts daily locally. |
| [ModelScope](https://www.modelscope.ai/models/Tongyi-MAI/Z-Image-Turbo/summary) | Z-Image Turbo and Qwen Image | Development use. Verify available Magic Grains. Three daily locally. |
| [NVIDIA hosted NIM](https://build.nvidia.com/black-forest-labs/flux-3-image-klein/apireference) | Klein text generation | Developer preview with no reference images. Three daily locally. |
| [Zhipu BigModel](https://docs.bigmodel.cn/cn/guide/models/free/cogview-3-flash) | CogView-3-Flash | Individual noncommercial testing. Three daily locally. |
| [Toshiv](https://toshiv.com/api-access) | Prompt generation via paired PC | PC holds the key. Personal testing. Local cap of 50 attempts total per PC and per phone. |
| [Removal.AI](https://removal.ai/api-documentation/) | Preview cutouts via paired PC | PC holds the key. Ten attempts per UTC month. A provider may charge before the client can check the returned preview dimensions. |
| [Google Cloud Vision](https://cloud.google.com/vision/pricing) | Document text recognition | 1,000 local requests monthly. External billing applies over the grant. |

**Debug builds only** also offer the [Photoroom sandbox](https://docs.photoroom.com/image-editing-api-plus-plan/sandbox-mode). Requests always use the sandbox key prefix. Watermarked test output is for development only. The local cap is 100 daily and 1,000 monthly.

Pixazo requires a paid deposit. One-time trials, paid-only APIs and retired services are excluded from this recurring free-access catalog. No credits or accounts are provisioned by installing Nexus.

## Device and Windows options

- Private and temporary sessions stay on the phone. Download the optional, checksum-verified vision pack from a regular session first. Magic Touch selects a subject by touch and can isolate the central subject. DeepLab provides object labels. These MediaPipe models use the existing LiteRT runtime. Local OCR uses the bundled engine. None of these actions needs a cloud image key.
- For ComfyUI, Real-ESRGAN, LocalAI, stable-diffusion.cpp, Diffusers, AUTOMATIC1111, rembg and withoutBG, see [Windows setup](../gateway/IMAGE_STUDIO.md). Models, local compute and electricity are the operator’s responsibility. The two server-key cloud profiles require both an explicit environment switch on Windows and activation on Android.
- **Follow chat intelligence** maps Instant through Ultra to render quality. Explicit one-job choices win. Providers with fixed quality keep their fixed tier. Quality alone never requests more images or switches to another account.

## Failure handling and verification

The phone uses an encrypted, device-local credential vault. Replacing or disconnecting a credential invalidates pending submissions using its old revision. Each provider shares a local usage counter across all of its models. Daily counters turn over at UTC midnight and monthly counters on the first UTC day. Attempts are reserved before dispatch, including the entire requested batch. Reconnecting a profile does not clear its counter. A failed attempt may consume local allowance.

The app polls saved remote IDs for resumable jobs. For an interrupted submission without an ID, check the provider dashboard before choosing a different renderer. **Review another free provider** preserves the draft for a new review. Public preview URLs, volunteers, remote processing and cached links can disclose prompts or photos. Use non-sensitive test inputs.

For release qualification, use unfunded test accounts to compare the dashboard before and after a draft, a two-reference edit, a fine-edged cutout and a disconnect during polling. Check the result format, alpha, actual cost and number of remote submissions. Run the Studio unit tests, Android device tests and [Gateway tests](../gateway/IMAGE_STUDIO.md) against the release candidate. Provider fixtures cannot establish live availability or account billing.
