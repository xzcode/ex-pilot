# Interface and interaction refresh

Date: 2026-12-19 (Asia/Shanghai).

This refresh covers the existing EX Pilot Web/desktop workspace and remote supervision interface,
including the graphical entry for EX Agent. EX Agent remains a separate Rust CLI/API/Worker engine;
this does not introduce another desktop application or a mobile native application.

## Everyday navigation

- Projects, sessions and task history retain their separate identities. Selected rows and the
  current session tab use a stronger highlight. Clear project search with its button or Escape.
- Conversation and Files & changes are directly available in the project header. Project tools
  retains workflow, collaboration, engineering, memory, scope and context controls.
- Project tools opens with Ctrl/Command+Shift+P or ArrowDown on its button. Arrow keys and Home/End
  move focus within project tools, session tabs, project shortcuts, settings and inspector navigation.
  Enter activates the focused button; focus movement alone never sends a task or makes a decision.
- Closing a session tab still leaves its active task and pending approval available in task history.
  Drafts, reading position and execution identity retain the existing per-document behavior.

## Writing and reviewing

Agent/model selection sits above the draft. Attachment/document tools and submission form a separate
bottom row. The draft grows up to a bounded height, then scrolls; Ctrl/Command+Enter remains the
explicit send shortcut. A near-limit character count helps shorten a long draft.

EX Agent displays a host-configured service binding. Its endpoint, token and actual model profile
cannot be retargeted from the browser. Other configured Agents keep their model selection and
explicit reviewed follow-up behavior.

Pending approvals show a notice with their actual count. Review requests scrolls to the first pending
request and focuses that card. It does not approve, deny, resume or retry. The existing exact request
confirmation and uncertain-operation handling continue to apply.

Messages, code blocks and tool output can be copied with success/failure feedback. Code wrapping is
optional and does not modify copied text. Usage cards retain unknown values when data is missing.

## Settings, dialogs and mobile

Agent configuration can be filtered locally by name, provider or model. Arrow keys, Home and End move
focus between tabs; Enter or Space selects one. An edit opens at its first input; selecting the same tab preserves the form.
Provider credentials remain confined to their existing private store.

Creation, appearance, About, attachment, import and file-edit dialogs use a common native-modal focus
cycle. Escape and close continue to honor the caller's busy/unsaved state. Closing returns focus to
the original control when it still exists.

All management pages share the four-theme palette, control sizing, form spacing and selection states.
The remote console keeps its separate role/project restrictions. Mobile task selection can bring
loaded details into view; explicit links return to task history. Pairing-code reveal is temporary and
cleared when the pairing/authentication state resets.

The desktop launcher and Web connection screen share the brand and actual loading/error feedback.
Reduced-motion preferences suppress decorative animation. Native Mac window/Dock interaction,
networked Worker availability and live-provider quality remain separate from browser UI verification.

See [verification](verification/interface-refresh.md) for exact source and observed checks.
