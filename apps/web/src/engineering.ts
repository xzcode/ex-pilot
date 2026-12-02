import { post } from './api'

export type EngineeringKind = 'PIPELINE' | 'GIT_COMMIT' | 'GIT_PUSH' | 'CI' | 'DEPLOY'
export type EngineeringState = 'QUEUED' | 'RUNNING' | 'WAITING_APPROVAL' | 'PAUSED' | 'FAILED' | 'CANCELED' | 'REVIEW_REQUIRED' | 'ACCEPTED' | 'REJECTED'
export interface EngineeringProfile { id: string; name: string; kind: EngineeringKind; stages: string[] }
export interface EngineeringSnapshot {
  profileId: string; kind: EngineeringKind; workspace: string; configurationSha256: string
  sourceHead: string; sourceSha256: string; plan: string
}
export interface EngineeringReview {
  id: string; executionId: string; revision: number; decision: 'ACCEPTED' | 'REJECTED'
  evidenceSha256: string; sourceSha256: string; notes: string; createdAt: string
}
export interface EngineeringExecution {
  id: string; projectId: string; sessionId: string; runId: string; profileId: string; name: string
  kind: EngineeringKind; sourceExecutionId: string | null; sourceReviewId: string | null
  snapshot: EngineeringSnapshot; runState: string; state: EngineeringState; evidenceSha256: string | null
  resultSourceSha256: string | null; latestReview: EngineeringReview | null; createdAt: string
}
export interface EngineeringEvidence { executionId: string; sha256: string; sourceSha256: string; content: string; createdAt: string }
export interface EngineeringMilestone {
  id: string; projectId: string; name: string; description: string; revision: number; state: 'OPEN' | 'ACCEPTED' | 'REVIEW_REQUIRED'
  acceptedExecutionId: string | null; acceptedReviewId: string | null; createdAt: string; updatedAt: string
}
export interface EngineeringAcceptance {
  id: string; milestoneId: string; revision: number; executionId: string; reviewId: string
  evidenceSha256: string; notes: string; createdAt: string
}
export interface EngineeringReconciliation { id: string; executionId: string; runId: string; notes: string; createdAt: string }

/** A timeout leaves the exact request pending; it is never an implicit second mutation. */
export async function engineeringPost<T>(path: string, body: unknown, key: string): Promise<T> {
  let timer: ReturnType<typeof setTimeout> | undefined
  try {
    return await Promise.race([
      post<T>(path, body, key),
      new Promise<never>((_, reject) => {
        timer = setTimeout(() => reject(new Error('The engineering response was not confirmed. Check the retained submission.')), 25_000)
      })
    ])
  } finally { if (timer) clearTimeout(timer) }
}
