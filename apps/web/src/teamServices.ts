export const TEAM_RUNTIME_IDS = ['stub','codex','claude-code','opencode','native-api','remote','engineering'] as const
export type TeamStatus = 'ACTIVE' | 'SUSPENDED'
export type TeamRole = 'VIEWER' | 'OPERATOR'
export interface TeamPolicy {
  allowedRuntimeIds: string[]
  maxActiveRuns: number
  remoteOperatorAllowed: boolean
  maxSessionSeconds: number
}
export interface Team {
  id: string
  name: string
  revision: number
  status: TeamStatus
  policy: TeamPolicy
  createdAt: string
  updatedAt: string
}
export interface TeamMember {
  id: string
  teamId: string
  name: string
  role: TeamRole
  projectIds: string[]
  createdAt: string
  revokedAt: string | null
}
export interface TeamProjectAssignment { teamId: string; projectId: string; createdAt: string }
export interface TeamWorkerAssignment { teamId: string; workerId: string; createdAt: string }
export interface TeamChange { team: Team; revokedInvitations: number; revokedDevices: number }
export interface TeamUsageRow {
  runId: string; projectId: string; runtimeId: string; policyRevision: number; state: string
  createdAt: string; updatedAt: string
  tokenStatus: 'NOT_REPORTED' | 'REPORTED'
  usageEventCount: number
  promptTokens: number | null; completionTokens: number | null; totalTokens: number | null
}
export interface TeamUsageReport {
  teamId: string; from: string; to: string; asOf: string
  runCount: number; reportedRunCount: number; notReportedRunCount: number
  tokenStatus: 'NOT_REPORTED' | 'REPORTED' | 'PARTIAL'
  promptTokens: number | null; completionTokens: number | null; totalTokens: number | null
  rows: TeamUsageRow[]; limit: number; offset: number
}
export interface TeamAuditEntry {
  sequence: number; id: string; teamId: string; action: string; resourceId: string
  revision: number; revokedInvitations: number; revokedDevices: number; createdAt: string
}
export function initialTeamPolicy(): TeamPolicy {
  return {allowedRuntimeIds:['stub'],maxActiveRuns:0,remoteOperatorAllowed:false,maxSessionSeconds:3600}
}
