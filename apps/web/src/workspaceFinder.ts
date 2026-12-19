export type WorkspaceFinderKind = 'project' | 'session' | 'task'
export interface WorkspaceFinderItem {
  key: string
  kind: WorkspaceFinderKind
  label: string
  detail: string
  keywords?: string
}
export type TaskFilter = 'all' | 'active' | 'attention' | 'finished'
export function matchesTaskState(state:string, filter:TaskFilter):boolean {
  if (filter === 'all') return true
  if (filter === 'active') return state === 'QUEUED' || state === 'RUNNING'
  if (filter === 'attention') return ['WAITING_APPROVAL','PAUSED','FAILED'].includes(state)
  return ['SUCCEEDED','FAILED','CANCELED'].includes(state)
}
