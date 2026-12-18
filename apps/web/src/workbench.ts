export type ProviderKind = 'native-api' | 'codex' | 'claude-code' | 'opencode'
export type ApprovalPolicy = 'ASK' | 'AUTO_READ' | 'READ_ONLY'
export interface WorkbenchProvider {
  id: string; name: string; kind: ProviderKind; enabled: boolean; endpoint: string;
  revision: number; createdAt: string; updatedAt: string;
  apiKeyEnvironment: string; hasApiKey: boolean; allowLoopbackHttp: boolean;
  executable: string; arguments: string[]; startupTimeoutSeconds: number; runTimeoutSeconds: number
}
export interface WorkbenchModel {
  id: string; providerId: string; name: string; model: string; runtimeId: string;
  revision: number; createdAt: string; updatedAt: string;
  maxTurns: number; maxToolCalls: number; maxReportedTokens: number; maxCompletionTokens: number;
  requestTimeoutSeconds: number; inputPricePerMillion: number | null; outputPricePerMillion: number | null; currency: string
}
export interface AgentTemplate {
  id: string; name: string; modelId: string; instructions: string; approvalPolicy: ApprovalPolicy; runtimeId: string
  revision: number; createdAt: string; updatedAt: string;
}
export interface WorkbenchProfile {
  runtimeId: string; providerId: string; modelId: string; templateId: string | null; name: string;
  baseRuntimeId: string; model: string; selectable: boolean; enabled: boolean; instructions: string;
  approvalPolicy: ApprovalPolicy; inputPricePerMillion: number | string | null; outputPricePerMillion: number | string | null; currency: string
}
export interface RuntimeDiscovery { kind: ProviderKind; executable: string; found: boolean; configured?: boolean; message?: string }
export interface WorkbenchSnapshot {
  revision: number; providers: WorkbenchProvider[]; models: WorkbenchModel[]; templates: AgentTemplate[]; discovery: RuntimeDiscovery[]; profiles: WorkbenchProfile[]
}
export const PROVIDER_KINDS: ProviderKind[] = ['native-api','codex','claude-code','opencode']
export const PROVIDER_NAMES: Record<ProviderKind,string> = {'native-api':'OpenAI-compatible API',codex:'Codex','claude-code':'Claude Code',opencode:'OpenCode'}
export function profileName(snapshot: WorkbenchSnapshot | undefined, runtimeId: string) {
  return snapshot?.profiles?.find(item=>item.runtimeId===runtimeId)?.name ?? snapshot?.templates.find(item => item.runtimeId === runtimeId)?.name
    ?? snapshot?.models.find(item => item.runtimeId === runtimeId)?.name ?? (runtimeId==='ex-agent-api'?'EX Agent':runtimeId)
}
export interface FollowupContext {
  sourceRunId: string; sourceSessionId: string; projectId: string; runtimeId: string; context: string;
  sha256: string; characterCount: number; mode: 'reviewed-transcript'; providerThreadResumed: false
}
export interface RunUsage {
  runId: string; sessionId: string; runtimeId: string; model: string; state: string;
  promptTokens: number; completionTokens: number; totalTokens: number; reportedTurns: number;
  modelCalls: number | null; unreportedCalls: number | null; usageCoverage: 'complete'|'partial'|'unknown';
  elapsedMillis: number | null; averageModelLatencyMillis: number | null;
  inputPricePerMillion: string | null; outputPricePerMillion: string | null; currency: string | null;
  estimatedCost: string | null; estimateCoverage: 'complete'|'partial'|'unpriced'|'unknown';
  sourceRunId: string | null; contextSha256: string | null; userPrompt: string | null
}
