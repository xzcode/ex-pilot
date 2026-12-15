import {validImageReferences,type RunImageReference} from './imageInputs'

/** One explicit submission survives a page reload until its server response is confirmed. */
export interface RunSubmission {
  kind: 'start' | 'retry' | 'resume'; key: string; path: string;
  body: Record<string, string | boolean | RunImageReference[]>; projectId: string; sessionId: string
}

const STORAGE = 'execvori.pendingRunSubmission.v1'
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

function valid(value: unknown): value is RunSubmission {
  if (!value || typeof value !== 'object') return false
  const submission = value as RunSubmission
  if (!['start', 'retry', 'resume'].includes(submission.kind)
    || typeof submission.key !== 'string' || !/^[A-Za-z0-9._:-]{1,128}$/.test(submission.key)
    || !UUID.test(submission.projectId) || !UUID.test(submission.sessionId)
    || !submission.body || typeof submission.body !== 'object' || Array.isArray(submission.body)) return false
  const body = submission.body
  if (submission.kind === 'start') {
    const hasImages=Object.prototype.hasOwnProperty.call(body,'attachments')
    return submission.path === '/runs' && Object.keys(body).length === (hasImages?4:3) && body.sessionId === submission.sessionId
      && (!hasImages || (body.scenario==='normal'&&validImageReferences(body.attachments)))
      && typeof body.prompt === 'string' && body.prompt.trim().length > 0 && body.prompt.length <= 16384
      && typeof body.scenario === 'string' && ['normal', 'approval', 'wait'].includes(body.scenario)
  }
  const match = typeof submission.path === 'string' ? submission.path.match(/^\/runs\/([^/]+)\/(retry|resume)$/) : null
  return !!match && UUID.test(match[1] ?? '') && match[2] === submission.kind
    && (submission.kind === 'retry' ? Object.keys(body).length === 0
      : Object.keys(body).length === 1 && body.confirmWorkspaceReviewed === true)
}

export function loadSubmission(): RunSubmission | undefined {
  try {
    const raw = sessionStorage.getItem(STORAGE)
    if (raw === null) return
    if (raw.length <= 100000) {
      const parsed: unknown = JSON.parse(raw)
      if (valid(parsed)) return parsed
    }
    sessionStorage.removeItem(STORAGE)
  } catch { /* Invalid or unavailable optional tab state is never sent to the API. */ }
}

export function saveSubmission(submission: RunSubmission) {
  if (!valid(submission)) throw new Error('Invalid run submission')
  // Persist before sending. If the tab cannot retain the key, no mutation has been issued.
  sessionStorage.setItem(STORAGE, JSON.stringify(submission))
}

export function clearSubmission() { sessionStorage.removeItem(STORAGE) }
