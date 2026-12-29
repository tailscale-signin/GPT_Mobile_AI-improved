# Privacy Mode

New chats start with **Privacy Mode** off. Turn it on above Send in Single, Multi or Combined.
The private chat shortcut turns it on for that draft. Open **Privacy options** to choose what
to hide or add private words.
A saved private chat stays locked. Starting a new private chat leaves earlier
messages in the original conversation unchanged.

## What the switches do

- **Background privacy** pauses Virtual Assist independently of the switch in each chat.
- **Names, contact details and addresses** can be switched separately. More
  categories include health, finances, private dates and credentials.
- **My private words** lets you add phrases to match on this device.
- **Temporary Chat** is a separate choice. It controls local cleanup on exit.
  Saved private chats keep their local transcripts until deletion.

Before a remote request, the device replaces matching text in the prompt,
system instructions and conversation history. It restores recognized markers
locally. Yellow highlights indicate actual replacements or restorations.
Detection can miss details. A provider can see and retain whatever text it
receives. Choose an on-device model to keep inference on the device.

## Provider privacy

Expand **Provider privacy** inside Privacy Options and choose **Check a model now**
to see the result. The conversation and profile picker do not show provider
verification labels. **Unverified** means the app could not confirm an eligible
route. Masking still applies and a text chat can proceed with the selected
profile. Combined chats use masking without these extra provider controls.
Explicit provider restrictions, credentials and service availability still apply. A failed send is never automatically repeated through a less
restricted route.

The app checks OpenRouter with the saved inference key. It makes read-only
requests for the current key, model details, zero data retention (ZDR) endpoint
catalog and model endpoint list. These probes contain no messages and change
no account settings. No management credential is needed. If you previously
saved one, you can remove it in the advanced settings.

For an eligible endpoint the app pins the selected model and provider, requests
ZDR, denies data collection, disables provider fallbacks and turns off supported
plugins. It checks that the credential, route and conversation still match at
dispatch. A catalog listing does not prove actual retention or all account
settings. In particular, logging, forwarding, locked plugin defaults and
safety exceptions may depend on the account.

- [OpenRouter current key](https://openrouter.ai/docs/api/api-reference/api-keys/get-current-api-key)
- [ZDR endpoint catalog](https://openrouter.ai/docs/api/api-reference/endpoints/preview-the-impact-of-zdr-on-the-available-endpoints)
- [Provider routing](https://openrouter.ai/docs/guides/routing/provider-selection)
- [Retention and exceptions](https://openrouter.ai/docs/guides/features/zdr)

## Other profiles and diagnostics

On-device inference does not require a provider check. The private Windows
Gateway route needs a matching Gateway build and local model. Private chats
do not submit durable Gateway jobs. Connected tools, research, delegation and
attachments remain outside private text chat. Eligible device-only tools may
run locally.

For other supported services, existing administrator approvals can enable
additional stateless controls. Managed configuration uses
`verified_provider_routes`. Signed provider statements must match the exact
credential, endpoint, model, terms and validity period. These approvals are
separate from automatic OpenRouter discovery.

Routine exports for private and temporary chats contain privacy-state metadata.
Full forensic exports can include original text and require explicit review on
each attempt. Removing a local chat cannot recall material already shared.
