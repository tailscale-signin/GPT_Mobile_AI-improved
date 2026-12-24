# Choosing privacy for a new conversation

This change targets tailscale-signin/GPT_Mobile_AI-improved, draft PR #2651 on
`feature/windows-native-benchmark-kit`. The initial review used
`ed245abe4a05f582c98587bac516c9f588eb8b69` against main
`6435462ac6f306d63b720205a9f2aafc33de1e4d`.

## Interaction and storage

The chat composer places Privacy Mode at the bottom right above Send. The
alternate picker keeps the control by its continuation action. The options panel
shows common categories first and expands provider status only on request.
A fresh choice starts from the user's default. The choice follows the draft
through profile selection and restoration. Saving a protected conversation
locks it. Changing the default, selecting a different profile, retrying a
message or returning to an older draft cannot unlock a saved conversation.

Temporary Chat controls local retention. Privacy Mode controls outbound access.
A user can choose both. Temporary chats can have working database rows during
the session. Closing a temporary chat must clean up the associated work. A
saved private chat retains its local transcript until the user deletes it.

## Which chats can be private

Privacy Mode covers exactly Single, Multi and Combined chats
(`PrivateWorkflowPolicy`). GitHub and Research need services that receive
unmasked text, so they cannot switch it on. Moving a protected draft to one of
them keeps the protection and blocks the send until the user turns it off.
Credentials are hidden from the AI, and in progress rows, only in a private
chat. Gateway chats and jobs are never private, so they are exact as well.

A Combined chat masks every contribution and every merge request. It always
uses local masking and the ordinary provider route, because that route reserves
the Combined budget and proves the frozen writer plan. It does not add a
provider's zero-retention routing. A private merge opens no page reader or
verifier.
The merge prompt is JSON, so `PrivateStructuredText` inspects the decoded
strings and maps each match back to the original characters.

## Dispatch and evidence

The saved room owns dispatch. Look up its protection at execution and check
again after queuing. A missing or mismatched owner stops the attempt. Device
inference can stay local. Protected remote text always requires local masking.
Before any send, a bounded read-only check can select additional provider
protections with the regular inference key. An unavailable result selects
the masked text session. It never authorizes a plaintext request, a second
send after failure, remote tools or a durable Gateway job. A changed request
owner, permission or masked payload stops the send. Only reviewed transport-free tools may run locally.

Temporary and protected sessions suppress ordinary journal and request
snapshots. A metadata export can establish the selected protection and
retention settings without disclosing message text. A full forensic export
requires a separate explicit review. The exported settings cannot prove
what a remote provider received or retained.

## Acceptance

Exercise both pickers with each default, explicit overrides, navigation back,
restart and stale editor updates. Compare ordinary, temporary, private and
private temporary chats. Repeat with a queued request whose owner changes,
a missing room, unavailable provider metadata, a changed local Gateway backend, and
unverified web, delegated and research work. Check an ordinary request still
works after a masked private retry. Verify export refusal, temporary cleanup,
and preservation of an unrelated saved chat. Device UI, live accounts and real
Windows execution require matching installed builds for qualification.
