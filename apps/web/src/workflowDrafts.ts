/** Unsent drafts remain in memory while opening a worktree's grant controls. */
export interface DraftNode { uid: string; key: string; sessionId: string; prompt: string; scenario: 'normal'|'approval'|'wait'; dependencies: string[] }
export interface WorkflowDraft { name: string; concurrency: number; nodes: DraftNode[]; sequence: number }
const drafts = new Map<string, WorkflowDraft>()
export function loadWorkflowDraft(projectId: string) { return drafts.get(projectId) }
export function saveWorkflowDraft(projectId: string, draft: WorkflowDraft) { drafts.set(projectId, structuredClone(draft)) }
export function clearWorkflowDraft(projectId: string) { drafts.delete(projectId) }
