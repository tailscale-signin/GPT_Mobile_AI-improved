# Intelligence Engine 24: one row for each task

**Status:** implemented, 23 December 2026. Checked with host tests, not on a phone.
**Builds on:** [Intelligence Engine 23](intelligence-engine-23.md), on the integration branch of PR #2651.
**Sources:** the "Adaptive Preview Engine 2.1" design and the 13 open issues #4181 to #4194.

## 1. What went wrong

Three chat types drew their own progress: ordinary chats, GitHub chats and Combined. Each read the
saved events in its own way, so the same step could look different, appear twice or lose its result.
Rows carried counts, times and "completed" labels, and a finished run dropped findings it had already
published. Completed work ended in a generic check mark, and there was no place to read the whole
history of one task.

## 2. Rules

1. **Saved events are the only source.** Every row is computed from the message timeline and
   `tool_events`. There is no second history or database change. The opening and the summaries from
   section 3.6 are ordinary saved notices.
2. **A task owns its row.** Icon, text, steps, summary and timeline share one ID that never changes.
3. **Only a recorded outcome ends a task.** Silence is not a failure, and nothing is called stalled.
4. **The row says what is happening. The timeline says how it went.** Counts, times and failures are
   never shown under a row.
5. **Text and motion are separate.** New words never restart an animation.

## 3. From event to row

| Stage | Class | Responsibility |
|---|---|---|
| Collect | `PreviewEventCollector` | Orders one run's events, merges replays of a call, keeps real repeats as attempts, attaches app observations to their step, removes diagnostics |
| Understand | `PreviewOperationResolver` | Tool and action first, then the registered tool family, then action and subject words, then the parent task |
| Group | `PreviewTaskGrouper` | Starts a new task for another kind of work, for the change between searching and reading, another tool connection, another agent, or work after a published finding |
| Summarize | `PreviewSummaryEngine` | Two to five lines of whole recorded sentences, without anything the answer already says |
| Introduce and recap | `PreviewNotes`, `PreviewSummaryNarrator` | The opening for the request, and a summary after a few finished tasks |
| Protect | `PreviewPrivacy` | Last gate for credentials and Privacy Mode values |
| Project | `PreviewTaskProjector` | Stable IDs, one of 11 states, current text, typed waits |

A settled step is resolved once and reused. Updating a history of 2,000 steps took under 5 ms on the
build host.

### 3.1 States

Pending, waiting, active, retrying, recovering, paused, completed, partially completed, failed,
cancelled and interrupted. A tool that still says "running" after its run ended is interrupted, not
completed. A repeated attempt counts only for the same tool and the same target or arguments.

### 3.2 Icons

`PreviewOperation` names 150 kinds of work and `previewIcon` gives each its own outlined Material icon.
The mapping is an exhaustive `when`, so a new operation without an icon does not compile.

### 3.3 Motion

| Part | Value |
|---|---|
| Gradient | The most recent live task has a theme-coloured sweep across its text every 1,933 ms. The brush is 2.5 times the text width and wraps offscreen |
| Icons and dots | The operation icon and the dots stay still in the task list. The whole row remains tappable without a trailing arrow |
| Text change | A single text node stays opaque. Faster updates skip to the newest text after 650 ms |
| Finished | The previous activity label settles to neutral grey. Opening paragraphs and summaries remain fully opaque in live and restored history, white on dark backgrounds and black on light ones |
| Answer delivery | The preview and summaries slide down and fade out together. The space closes within 1,000 ms. Already visible answer text keeps its brightness |
| Reply controls | A tap reveals the upper history button and lower toolbar over 1,500 ms. The button restores public steps independently of diagnostics. The preparation label appears only in debug mode |
| Elapsed time | The duration starts hidden for every reply. A tap on an answer or a summary slides the theme-coloured time up one line above the icon, fading from 0 to 40% over 1,000 ms. A second tap reverses at the same speed. Tapping a summary or the answer keeps expanded history open. Drags, long presses and multi-touch gestures leave the duration unchanged |
| Tap feedback | The prompt face or answer text reaches the theme accent in 90 ms and fades back by 250 ms. The prompt timestamp slides in from above |
| Timeline sheet | Opens in 450 ms to 47% of the screen, expands to 88%, closes in 300 ms |

One frame clock drives a feed, and each part derives its own phase from it. The clock is read while
drawing, so a frame does not recompose text. It stops when no task is live, when the active line leaves the
screen, when the app is in the background and with reduced motion. It continues from the same phase.
While the app is short of frames it redraws every 50 ms instead of stopping, and without motion the
active text keeps a solid accent. Reduced motion also makes the duration toggle instant.

### 3.4 Timeline

A tap opens every step in order, with recorded durations, attempts, failure reasons and findings.
Rows are lazy and keyed. The list follows new steps until the reader scrolls back, then offers
"Latest". Drag, tap outside, back and a Close button all close it. It reads saved records and never
touches the running request. It also survives rotation and the end of the run.

### 3.5 Where it is used

| Chat | Previews |
|---|---|
| Ordinary, cloud and on-device models | `UniversalChatActivityFeed` with the shared feed |
| GitHub, Gateway and connected tools | The same feed. App observations explain their step |
| Research | The same feed. The research panel with its controls stays separate |
| Multi | Every profile's reply has its own feed |
| Combined | One row for each profile and one for the merge. Every row opens that profile's steps |
| Queued and follow-up requests | Each request keeps its own run ID, so steps never mix |
| Restarted or reconnected runs | The same feed is rebuilt from saved records |

### 3.6 Opening and summaries

- **Opening.** The app writes it from the request as soon as the run starts, without a model. A
  greeting or a message of one or two words has none, and a reply without any task drops it. In a
  GitHub task the first stated intention takes this place.
- **When a summary appears.** After three finished tasks, or two that contain six steps, as soon as the
  next task has started. The finished task can then no longer change, so no row moves.
- **Who writes it.** The selected model writes at most four for each answer. Each is one short request
  with the recorded results of those tasks, and it runs beside the work. A figure that is not in the
  results is rejected. After the first failure the app writes the rest from recorded states.
- **When the app always writes it.** GitHub tasks, Instant, free endpoints, models on the phone or the
  local network, Privacy Mode, and a run whose token allowance is needed for the answer.
- **Never in the way.** A pending summary is dropped when the answer starts. A failed one never counts
  against the profile. A finding the model publishes itself replaces the next summary.

## 4. Issues

Engines 22 and 23 hold the repairs for #4181 to #4194. None of those reports was caused by the
previews. This engine changes what the user sees when a similar failure happens again:

| Reports | What the preview shows |
|---|---|
| #4181, #4182, #4191: a page timed out or refused the app | The step keeps its reason, such as "The website refused access." |
| #4183, #4184, #4190: search engines failed | One search task. Every attempt is a step, and a later success with the same request marks it as recovered |
| #4186, #4187: GitHub could not be reached | A typed wait names what the task waits for. A stopped run is shown as interrupted |
| #4189, #4193: a status check or tool test ended early | Published findings and steps stay, and the task counts as partially completed |

#4190 stays open. Its report did not record why three engines failed, and Engine 23 makes the next
report say so.

## 5. Differences from the design

- **Windows Gateway window.** It keeps its own rows and timings. They are a tested contract between
  the desktop program and its fixtures.
- **Pinned GitHub bar.** It keeps its 1,800 ms pan. It shows the workspace, not a task.
- **No separate Instant and Pro engines.** Both use the same projection. A longer run simply records
  more tasks.
- **Languages.** Preview texts are English, like the ones they replace.
- **Long steps.** After 45 seconds the row says that a tool result is awaited.

## 6. Evidence

| Check | Result |
|---|---|
| Events arrive one by one, twice, late or after a restart | The same task IDs, steps and summary |
| A run stops, fails, is cancelled or waits | Each outcome has its own state. None is shown as completed |
| Two queued requests with their steps saved side by side | No step appears in the other request |
| 41 text updates in two seconds | 3 to 6 are shown, the last one always |
| New text while the row animates | Row and icon keep their exact position for 40 frames, and the clock is not restarted |
| A row scrolled away, a finished task, reduced motion | No animation loop |
| Theme accents with too little contrast | At least 4.5 to 1 on light, dark and black backgrounds |
| A timeline with 3,000 steps | At most 40 rows are composed |
| 20 updates of a 2,000-step history | Under 5 ms each on the build host |

The tests are in `data/preview` and `PreviewTaskMotionTest`, `PreviewTaskFeedViewTest` and
`PreviewTimelineSheetTest`. They also draw the rows and the timeline in both themes. Everything ran on
a build host with Robolectric. Nothing here was measured on a phone.

## 7. Still open

- **Phone check.** Frame rate, battery use, TalkBack speech and touch feel need a device.
- **Desktop.** The Gateway window could adopt the same tasks through a new contract version.
- **Translation.** Moving 150 operation names to string resources would let previews follow the app
  language.
