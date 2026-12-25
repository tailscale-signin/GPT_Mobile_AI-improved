# Nexus AI chat interactions

The composer owns queue visibility. A pending prompt keeps its existing identity, position, routing snapshot and dispatch rules. The line below the editor also provides an accessible button with a spoken count. When the editor contains a selection or multiple lines, use the line to open the drawer. The transcript keeps its own scroll behaviour.

GitHub questions use the saved decision record for review. The preview reads the question from its original turn and workspace. The review has no submission or continuation handler. Approvals, delegation choices and server forms use a separate, conversation-scoped preview. These summaries last for the current session. Server form previews record Submit or Decline and exclude the submitted fields.

**Advanced → Questions → Question frequency** defaults to More. The setting changes clarification guidance for new chat requests. Mandatory permissions, existing automatic decision settings, voice response policy and final synthesis are independent of this preference.

## Acceptance cases

| Case | Expected behaviour | Regression coverage |
| --- | --- | --- |
| 1 | Pull the input up and down. The list stays below the input and a short drag leaves the draft intact. | MessageQueueDrawerTest, ComposerEffortControlsTest |
| 2 | Text selection, multiline editing and transcript scrolling keep priority. Back closes the drawer. | MessageQueueDrawerTest, ChatScrollInputTest, PromptDeliveryInstrumentedTest |
| 3 | Dispatch during editing disables the stale save. Later items retain their order and the last removal hides the handle. | MessageQueueDrawerTest, QueueManagementInstrumentedTest, PendingPromptContinuationTest |
| 4 | A nonblank draft replaces Workflows with one Send in the same position. Clear and restore both states. | ComposerEffortControlsTest |
| 5 | During generation keep Stop accessible, target a live run for Follow up and enqueue once on repeated taps. | ChatPromptQueueTest, PromptDeliveryTest, ComposerEffortControlsTest |
| 6 | Later retains the unanswered question and draft. Saving changes the same row to answered and opens a read-only review. | GitHubDecisionCardTest, GitHubQuestionCardInstrumentedTest |
| 7 | A notification and dialog compete for one decision. Preserve custom answers and reject stale requests. | GitHubDecisionNotificationActionTest, GitHubChatDecisionsTest, GitHubRepositoryApprovalTest, McpInteractionScopeTest |
| 8 | Persist each frequency, verify the next provider request and keep compulsory permission checks. | QuestionFrequencyTest, ChatRepositoryImplTest, ToolGrantRevocationTest |
| 9 | Enter the chooser directly. Start one exact plan, recover from low storage or interruption and keep verified packs. | VoiceIntroductionScreenTest, VoiceLanguageSetupTest, VoiceSetupPlanPreferencesTest, VoiceSetupPreferencesTest |
| 10 | Reset to 1.0×. Pass the saved speed to sample playback and retain an explicit 1.2× across pack switches and restart. | VoicePreferenceStoreTest, VoiceSettingsNavigationTest |
| 11 | Reserve space after the title, before the pin. Opening without displaying the answer leaves it unread. | ConversationSubjectTest, HomeUnreadRepliesTest, ReplyPublicationAndFolderTest |
| 12 | Acknowledging one displayed reply leaves other conversations and newer revisions unread. | ReplyPublicationAndFolderTest, HomeUnreadRepliesTest |

## Verification scope

Host Compose tests exercise editor state changes, restored state, gestures and dialog actions on Android API 34 under Robolectric. Room tests exercise committed reply revisions. Recording providers and a captured speech engine rate verify request and playback configuration. The tests use simulated download states and local fixtures. Device checks still include a physical keyboard and IME, live dictation, microphone permission, pack transfer over a changing network, audio quality, frame pacing and battery use.
