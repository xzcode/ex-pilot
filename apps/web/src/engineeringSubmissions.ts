/** Only reviewed, credential-free local requests are retained across a tab reload. */
export type EngineeringSubmissionKind = 'execution' | 'milestone' | 'review' | 'accept' | 'approval' | 'cancel' | 'reconcile'
export interface EngineeringSubmission {
  kind: EngineeringSubmissionKind; projectId: string; key: string; path: string
  body: Record<string, unknown>; targetId?: string; runId?: string; createdAt: string
}
const STORAGE = 'execvori.pendingEngineeringSubmission.v1'
const UUID = /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/i
const ID = '[a-f0-9-]{36}'
const KEY = /^[A-Za-z0-9._:-]{1,128}$/
const SHA = /^[a-f0-9]{64}$/
const object = (value: unknown): value is Record<string, unknown> => !!value && typeof value === 'object' && !Array.isArray(value)
const text = (value: unknown, max: number) => typeof value === 'string' && value.trim().length > 0 && value.length <= max
const uuid = (value: unknown): value is string => typeof value === 'string' && UUID.test(value)
const fields = (value: Record<string, unknown>, allowed: string[]) => Object.keys(value).every(key => allowed.includes(key))
const revision = (value: unknown) => typeof value === 'number' && Number.isSafeInteger(value) && value >= 0

export function validEngineeringSubmission(value: unknown): value is EngineeringSubmission {
  if (!object(value) || !fields(value, ['kind','projectId','key','path','body','targetId','runId','createdAt'])
    || !uuid(value.projectId) || typeof value.key !== 'string' || !KEY.test(value.key)
    || typeof value.path !== 'string' || !object(value.body)
    || typeof value.createdAt !== 'string' || !Number.isFinite(Date.parse(value.createdAt))
    || (value.targetId !== undefined && !uuid(value.targetId)) || (value.runId !== undefined && !uuid(value.runId))) return false
  const body = value.body
  switch (value.kind) {
    case 'execution': return value.path === '/engineering/executions'
      && fields(body, ['projectId','profileId','name','sourceExecutionId']) && body.projectId === value.projectId
      && typeof body.profileId === 'string' && /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(body.profileId)
      && text(body.name, 256) && (body.sourceExecutionId === undefined || uuid(body.sourceExecutionId))
    case 'milestone': return value.path === '/engineering/milestones'
      && fields(body, ['projectId','name','description']) && body.projectId === value.projectId
      && text(body.name, 256) && typeof body.description === 'string' && body.description.length <= 4096
    case 'review': return uuid(value.targetId) && value.path === '/engineering/executions/' + value.targetId + '/review'
      && fields(body, ['decision','expectedRevision','evidenceSha256','notes'])
      && ['ACCEPTED','REJECTED'].includes(String(body.decision)) && revision(body.expectedRevision)
      && typeof body.evidenceSha256 === 'string' && SHA.test(body.evidenceSha256) && text(body.notes, 4096)
    case 'accept': return uuid(value.targetId) && value.path === '/engineering/milestones/' + value.targetId + '/accept'
      && fields(body, ['executionId','expectedRevision','notes']) && uuid(body.executionId)
      && revision(body.expectedRevision) && text(body.notes, 4096)
    case 'approval': return uuid(value.targetId) && uuid(value.runId) && value.path === '/approvals/' + value.targetId + '/decision'
      && fields(body, ['approved']) && typeof body.approved === 'boolean'
    case 'cancel': return uuid(value.targetId) && uuid(value.runId)
      && value.path === '/engineering/executions/' + value.targetId + '/cancel' && Object.keys(body).length === 0
    case 'reconcile': return uuid(value.targetId) && uuid(value.runId)
      && new RegExp('^/engineering/executions/' + ID + '/reconcile$').test(value.path)
      && value.path === '/engineering/executions/' + value.targetId + '/reconcile'
      && fields(body, ['confirmedStopped','confirmedTargetReviewed','notes'])
      && body.confirmedStopped === true && body.confirmedTargetReviewed === true && text(body.notes, 4096)
    default: return false
  }
}
export function loadEngineeringSubmission(): EngineeringSubmission | undefined {
  try {
    const raw = sessionStorage.getItem(STORAGE)
    if (raw === null) return
    if (raw.length <= 32_768) {
      const value: unknown = JSON.parse(raw)
      if (validEngineeringSubmission(value)) return value
    }
    sessionStorage.removeItem(STORAGE)
  } catch { /* Invalid tab state never becomes an API request. */ }
}
export function saveEngineeringSubmission(value: EngineeringSubmission) {
  if (!validEngineeringSubmission(value)) throw new Error('Invalid engineering submission')
  sessionStorage.setItem(STORAGE, JSON.stringify(value))
}
export function clearEngineeringSubmission() { sessionStorage.removeItem(STORAGE) }
