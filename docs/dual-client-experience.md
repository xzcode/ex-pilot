# Web and native mobile task experience

Implementation date: 2026-12-19 (Asia/Shanghai).

EX Pilot provides the graphical workbench for its configured Agents, including the optional EX Agent
Rust service. This track adds an authenticated task client for Web, Android and iOS while retaining
the local console for configuration and workspace administration. The native mobile projects are
independent applications with native connection and lifecycle controls; their task views share the
HTTPS Web client. They do not run the Java controller or an Agent engine on the phone.

## Interaction goals and references

The implementation uses the following product references, checked against official documentation
on 2026-12-19:

- [Codex on mobile](https://learn.chatgpt.com/docs/mobile): start a task, follow its progress,
  review requested actions and inspect results on a phone.
- [Codex remote connections](https://learn.chatgpt.com/docs/remote-connections): a connected host
  remains the execution environment and retains its own access requirements.
- [WorkBuddy task management](https://wb.tencentbuddy.com/docs/workbuddy/Task-Management): make
  existing work easy to find and distinguish tasks requiring attention from completed work.
- [WorkBuddy mobile task execution](https://wb.tencentbuddy.com/docs/workbuddyapp/features/Task-Execution):
  keep conversation, execution feedback and subsequent user instructions available on the phone.

These references guide navigation and feedback. They do not establish feature parity. EX Pilot
does not advertise a cloud execution environment, push notifications, running-task steering,
cross-host migration or a source diff endpoint on the human listener without those implementations.

## Local Web workspace

The startup screen first identifies the server surface and loads its corresponding interface.
The remote/phone client does not download the local administration workbench as part of its initial
task view. A failed interface download retains the existing retry screen.

Use **Find in workspace** or **Command/Ctrl+K** from the conversation workspace to search the
currently loaded projects, open sessions and current task page. The dialog supports arrows, Enter,
Escape and a normal focus cycle. Choosing a result navigates to that resource; opening, searching
or moving focus never submits work or decides an approval. A small-screen workspace exposes the
same entry in its project sidebar. Return to the conversation before using this shortcut from a
management editor, so the shortcut does not silently discard an unsaved configuration form.

Task history has a text filter and four status views. Running includes queued/running tasks;
Needs attention includes waiting approval, paused and failed tasks; Finished includes successful,
failed and canceled tasks. The groups intentionally overlap for failed work. Counts and filtering
apply to the loaded page of the current session. Pagination remains available; this is not an
index of all historical tasks or file contents.

Drafts and task/reading identities remain private to the current browser document. Only existing
appearance preferences are persisted. Navigation does not save grants or review confirmations as
future authority and does not restore an uncertain operation by executing it again.

## Give a device permission to create tasks

Configure the separate, trusted HTTPS human listener as described in [remote access](remote-access.md).
In the local remote-access invitation form, choose **OPERATOR**, the intended projects and the
expiry, then explicitly select **Allow this device to start and follow up tasks**. The same optional
capability is available when creating an invitation for an eligible team OPERATOR member.

`allowTaskCreation` defaults to `false`. Existing devices and invitations remain unchanged after the
schema-15 migration. VIEWER cannot receive this capability. The capability is frozen into the new
device; changing it requires revocation and a new invitation. Team policy, role and project scope
still apply on every request. The interface shows the capability on the issued invitation and
device entries so the operator can review the actual grant.

The device can select an existing session in one of its explicitly granted, currently authorized
projects. Its runtime/model binding comes from that session. It cannot change the host's provider
credentials, choose an arbitrary runtime, authorize a new workspace or create a new project.
Engineering and workflow-owned submissions retain their dedicated local controls. Existing
approvals and cancellation retain their own exact task and operation identities.

## Web and phone task flow

Connect to the configured HTTPS origin and pair with the single-use invitation code. Choose a
project and session, then create a task with an explicit submission. The controller persists the
same task identity that the desktop console sees. Reading a task from another permitted device
observes that task; it does not move its execution to the second device.

The client separates task navigation, conversation, results and activity. Task filters clearly state
their loaded-page scope. A connection indicator describes whether the client can receive updates;
it does not change a running task into a failure when the network drops. Returning from the
background reads current server state and resumes retained events using their sequence cursor.

The result view shows retained task artifacts and their text content. Local Web workspace file/diff
review remains a separate authorized API. A remote artifact is not presented as a complete Git diff
or permission to browse arbitrary host files.

For an eligible completed conversation, **follow up** first retrieves the complete retained
conversation context for review. The operator submits a new prompt with the exact reviewed hash.
The new task has explicit source lineage and the same immutable runtime binding; it does not
silently reopen a provider-private thread, steer an in-progress task or replay an interrupted tool.
Unfinished and uncertain work must be handled through the existing local recovery controls.

## Submission and authentication boundaries

Each new submission has a UUID request ID. The controller combines it with the authenticated device
identity and stores it in the existing durable idempotency mechanism. A changed body with the same
key conflicts. A lost response is marked unconfirmed; the client performs a read-only receipt lookup
and verifies the returned task, session, project, runtime, prompt and reviewed-context identities.
An absent receipt does not prove that execution did not start and does not trigger a new POST.

The client keeps pending submission details and drafts in memory. Reloading the document can discard
them, so inspect the actual task list before explicitly starting more work after an uncertain reload.
Session authentication remains an expiring Secure/HttpOnly/SameSite cookie. CSRF remains in page
memory. The apps never put credentials in a connection URL or copy model API keys to the phone.

The native connection screens validate a trusted HTTPS origin and restrict page navigation to that
origin. Switching or forgetting a connection clears the old Web session before opening the next
origin. An app restart or return from the background does not itself submit work. See the
[native mobile client guide](mobile-client.md) for platform requirements and actual build commands.

## Delivery and verification

Web changes use the existing core/browser and four-platform desktop package workflows. The mobile
workflow builds an Android preview APK and separate iOS simulator/device development outputs.
An unsigned iOS archive is not a phone-installable or TestFlight release; Apple signing and an
actual user-device acceptance have their own outcomes. No paid model or WAN availability is inferred
from controlled HTTPS tests or simulator launches.

Exact source, observed test counts, package identities and remaining platform limits are recorded
in [the verification report](verification/dual-client-experience.md).
