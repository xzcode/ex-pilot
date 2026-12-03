import type { WorkflowInput } from './api'
import { shallowRef } from 'vue'

/** Retain the exact reviewed graph until the server confirms this one submission. */
export interface WorkflowSubmission { key: string; body: WorkflowInput }
const STORAGE = 'execvori.pendingWorkflowSubmission.v1'
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const KEY = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/

function valid(value: unknown): value is WorkflowSubmission {
  if (!value || typeof value !== 'object') return false
  const request = value as WorkflowSubmission, body = request.body
  if (typeof request.key !== 'string' || !/^[A-Za-z0-9._:-]{1,128}$/.test(request.key)
    || !body || typeof body !== 'object' || Array.isArray(body)
    || Object.keys(body).sort().join(',') !== 'maxConcurrency,name,nodes,projectId'
    || !UUID.test(body.projectId) || typeof body.name !== 'string' || !body.name.trim() || body.name.length > 256
    || !Number.isInteger(body.maxConcurrency) || body.maxConcurrency < 1 || body.maxConcurrency > 256
    || !Array.isArray(body.nodes) || body.nodes.length < 1 || body.nodes.length > 128) return false
  const keys = new Set<string>(), sessions = new Set<string>()
  for (const node of body.nodes) {
    if (!node || typeof node !== 'object' || Array.isArray(node)
      || Object.keys(node).sort().join(',') !== 'dependsOn,key,prompt,scenario,sessionId'
      || typeof node.key !== 'string' || !KEY.test(node.key) || keys.has(node.key)
      || typeof node.sessionId !== 'string' || !UUID.test(node.sessionId) || sessions.has(node.sessionId)
      || typeof node.prompt !== 'string' || !node.prompt.trim() || node.prompt.length > 16384
      || !['normal','approval','wait'].includes(node.scenario)
      || !Array.isArray(node.dependsOn) || node.dependsOn.length > 127
      || node.dependsOn.some(key => typeof key !== 'string' || !KEY.test(key) || key === node.key)
      || new Set(node.dependsOn).size !== node.dependsOn.length) return false
    keys.add(node.key); sessions.add(node.sessionId)
  }
  if (body.nodes.some(node => node.dependsOn.some(key => !keys.has(key)))) return false
  const done = new Set<string>()
  for (let pass = 0; pass < body.nodes.length; pass++) {
    for (const node of body.nodes) if (node.dependsOn.every(key => done.has(key))) done.add(node.key)
  }
  return done.size === body.nodes.length
}

export function loadWorkflowSubmission(): WorkflowSubmission | undefined {
  try {
    const raw = sessionStorage.getItem(STORAGE)
    if (raw === null) return
    if (raw.length <= 2_500_000) {
      const parsed: unknown = JSON.parse(raw)
      if (valid(parsed)) return parsed
    }
    sessionStorage.removeItem(STORAGE)
  } catch { /* Invalid optional tab state is never sent to the API. */ }
}
export function saveWorkflowSubmission(request: WorkflowSubmission) {
  if (!valid(request)) throw new Error('Invalid workflow submission')
  sessionStorage.setItem(STORAGE, JSON.stringify(request))
  workflowSubmission.value = request
}
export function clearWorkflowSubmission(key: string) {
  if (workflowSubmission.value?.key !== key) return
  sessionStorage.removeItem(STORAGE); workflowSubmission.value = undefined
}
export const workflowSubmission = shallowRef<WorkflowSubmission | undefined>(loadWorkflowSubmission())
