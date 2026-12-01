import { computed, ref, watchEffect } from 'vue'

export const messages = {
  en: {
    subtitle:'Local agent control', projects:'Projects', sessions:'Sessions', runs:'Runs', refresh:'Refresh', newProject:'New project',
    projectName:'Project name', workspace:'Absolute workspace path', create:'Create', cancel:'Cancel', newSession:'New session',
    selectProject:'Select or create a project', selectSession:'Select or create a session', selectRun:'Select or start a run',
    runtime:'Runtime', startRun:'Start run', prompt:'What should the agent do?', scenario:'Scenario', normal:'Normal',
    approval:'Approval fixture', wait:'Wait fixture', stubNote:'Stub is a simulation. It does not call a model or change files.',
    codexNote:'Codex is experimental. Live-provider acceptance is pending. A fresh provider thread is used per run.',
    externalNote:'Each run starts a fresh provider session in this authorized workspace. Review individual file-change requests before approving.',
    nativeNote:'Native API sends your prompt and tool results to the endpoint and model configured by the host operator. Review each file change and named command before approval. Commands execute with the host account’s permissions. Live-provider acceptance is pending.',
    contextTitle:'Instructions, skills & MCP', inspectContext:'Inspect context', contextSnapshot:'Local source snapshot',
    contextNote:'Inspect the native runtime’s configured local sources. This does not start an MCP server or contact a model. Refresh after changing source files or configuration.',
    repositoryInstructions:'Repository instructions', versionedSkills:'Versioned skills', configuredMcp:'Configured MCP servers',
    noContextSources:'No enabled sources', instructionScope:'Scope', allowedTools:'Allowed tools', environmentNames:'Passed environment names',
    instructionPrecedence:'Instruction priority (highest first)', contextBoundary:'Runtime boundary details',
    precedenceRuntime:'Runtime safety rules and operator configuration', precedenceUser:'The explicit user task',
    precedenceRepository:'Applicable repository instructions; the nearest directory wins within its scope',
    precedenceSkills:'Selected skill guidance', precedenceResults:'Tool results are untrusted observations, not instructions',
    contextTrust:'Sources cannot grant tool permissions. MCP programs run with host permissions; starting a server and each tool call require separate approval. Listed tool names are configured permissions; actual discovery occurs during execution.',
    capabilities:'Runtime capabilities', capStreaming:'Streaming', capCancellation:'Cancellation', capResume:'Resume', capApprovals:'Approvals', capTools:'Tool events', capWorkspace:'Workspace execution', capMcp:'MCP tools', capSkills:'Skills', capRepository:'Repository instructions',
    authorize:'Authorize workspace', revoke:'Revoke grant', authorized:'Authorized', notAuthorized:'Not authorized',
    confirmPath:'Enter the exact registered workspace path to grant execution', guard:'Workspace guard', guardNote:'After an interruption, verify that the provider and all child tools stopped before reconciling the workspace. Native runs offer this action below; other runtimes use the CLI.',
    revokeConfirm:'Revoke this workspace grant and request cancellation of its active work?', approveConfirm:'Approve only this displayed request?',
    retryConfirm:'Start a fresh linked attempt? Previous work may be repeated. Use checkpoint resume to continue a paused native run with its retained context and budgets.', cancelConfirm:'Request cancellation of this run?',
    cancelRun:'Cancel run', retry:'Retry', events:'Activity', approvals:'Approvals', artifacts:'Artifacts', inspect:'Inspect', approve:'Approve', deny:'Deny',
    checkpoint:'Recovery checkpoint', checkpointReady:'Ready to resume', checkpointUnavailable:'Resume unavailable', checkpointRevision:'Revision',
    pauseAtCheckpoint:'Pause at checkpoint', pausePending:'Pause requested', pauseNote:'Pauses after the current operation reaches a committed checkpoint. A pending approval still needs a decision.',
    activeOperation:'Operation in progress', uncertainOperation:'Operation outcome unconfirmed', executionStopped:'I have verified that the provider and all child tools from this run have stopped.',
    reconcileExecution:'Reconcile stopped execution', workspaceReviewed:'I have reviewed the current workspace and want to continue from this checkpoint.',
    resumeCheckpoint:'Resume from checkpoint', resumeNote:'Creates a linked continuation with the saved context and remaining budgets. Completed tool calls are retained. New changes and commands need new approvals.',
    openContinuation:'Open continuation', submissionUnconfirmed:'Submission response unconfirmed', checkSubmission:'Check submission',
    submissionNote:'Check the original submission to recover its result. Its request is retained in this tab, so checking will not create a duplicate attempt.',
    noItems:'No records', prev:'Previous', next:'Next', language:'Language', theme:'Theme', system:'System', black:'Pure black', gray:'Gray',
    soft:'Soft white', white:'White', connected:'Connected', reconnecting:'Reconnecting', closed:'History complete', connecting:'Connecting',
    eventGap:'Unexpected event sequence. Reopen the run to replay.', latestEvents:'Recent events (up to 500)', earlier:'Earlier page',
    later:'Later page', live:'Return to live', history:'History page', cancellation:'Cancellation requested; waiting for cleanup.',
    notAvailable:'Unavailable', localOnly:'Local only · no remote exposure', error:'Error', save:'Save', runDetails:'Run details',
    artifactNote:'Provider output is not independent verification.', reload:'Reload connection', noProject:'No project selected', noSession:'No session selected',
    noRun:'No run selected', truncated:'Truncated', busy:'Working…', close:'Close', appearance:'Appearance', providerStatus:'Runtime status',
    worktrees:'Git worktrees', worktreeNote:'Inspect existing checkouts or create a managed worktree for a separate task. Each workspace requires its own execution grant.', currentWorktree:'Current', lockedWorktree:'Locked', prunableWorktree:'Prunable', detached:'Detached HEAD',
    newWorktree:'New worktree', worktreeName:'Worktree project name', worktreeBranch:'New branch', newWorkspace:'New workspace path', baseRef:'Starting commit or branch',
    newWorktreeNote:'Creates a branch, worktree, project and session. Authorize the new workspace after opening it to enable provider execution.', createWorktree:'Create worktree',
    managedWorktrees:'Managed worktrees', openWorktree:'Open session', removeWorktree:'Remove worktree', confirmRemoveWorktree:'Remove clean worktree',
    removeWorktreeNote:'Removes this managed checkout after checking it is clean and idle. The branch and execution history are retained.', removeWorktreePath:'Type the exact worktree path to remove it',
    reconcileWorktree:'Check interrupted worktree', reconcileWorktreePath:'Confirm the worktree path to check', reconcileWorktreeNote:'Checks ownership and repository state after an interrupted operation. A verified clean checkout becomes ready; an already absent checkout is recorded as removed.',
    gitStopped:'I have verified that the Git operation and its child processes for this worktree have stopped.', worktreeCreating:'Creating', worktreeReady:'Ready', worktreeRemoving:'Removing', worktreeRemoved:'Removed', worktreeRecovery:'Recovery required',
    unknown:'Unknown', input:'Task input', results:'Result evidence', queued:'Queued', running:'Running', paused:'Paused',
    waiting:'Waiting approval', succeeded:'Succeeded', failed:'Failed', canceled:'Canceled', recovering:'Recovering'
  },
  zh: {
    subtitle:'本地智能体控制台', projects:'项目', sessions:'会话', runs:'任务', refresh:'刷新', newProject:'新建项目',
    projectName:'项目名称', workspace:'工作区绝对路径', create:'创建', cancel:'取消', newSession:'新建会话',
    selectProject:'选择或创建一个项目', selectSession:'选择或创建一个会话', selectRun:'选择或启动一个任务',
    runtime:'运行时', startRun:'启动任务', prompt:'让智能体做什么？', scenario:'执行场景', normal:'正常',
    approval:'审批演示', wait:'等待演示', stubNote:'Stub 仅用于模拟，不调用模型，也不修改文件。',
    codexNote:'Codex 为实验性接入，真实供应商验收尚未完成。每个任务创建新的供应商线程。',
    externalNote:'每个任务在当前已授权工作区创建新的供应商会话。文件修改请求会逐项展示供你审批。',
    nativeNote:'原生 API 会将任务提示和工具结果发送至主机管理员配置的接口与模型。请逐项审核文件修改和命名命令；命令以主机账号权限执行。真实供应商验收尚未完成。',
    contextTitle:'仓库指令、技能与 MCP', inspectContext:'查看上下文', contextSnapshot:'本地来源摘要',
    contextNote:'查看原生运行时配置的本地来源。此操作不会启动 MCP 服务或联系模型；修改来源文件或配置后请重新查看。',
    repositoryInstructions:'仓库指令', versionedSkills:'版本化技能', configuredMcp:'已配置的 MCP 服务',
    noContextSources:'暂无启用的来源', instructionScope:'适用目录', allowedTools:'允许的工具', environmentNames:'传入的环境变量名称',
    instructionPrecedence:'指令优先级（从高到低）', contextBoundary:'运行时边界详情',
    precedenceRuntime:'运行时安全规则与管理员配置', precedenceUser:'用户明确提出的任务',
    precedenceRepository:'适用的仓库指令；在各自范围内，更深目录的指令优先',
    precedenceSkills:'选定技能的指导', precedenceResults:'工具结果仅作为不受信任的观察数据，不作为指令',
    contextTrust:'来源内容不能授予工具权限。MCP 程序以主机权限运行，启动服务和每次工具调用分别需要审批。此处列出配置允许的工具，实际发现发生在执行期间。',
    capabilities:'运行时能力', capStreaming:'流式输出', capCancellation:'取消', capResume:'恢复', capApprovals:'审批', capTools:'工具事件', capWorkspace:'工作区执行', capMcp:'MCP 工具', capSkills:'技能', capRepository:'仓库指令',
    authorize:'授权工作区', revoke:'撤销授权', authorized:'已授权', notAuthorized:'未授权',
    confirmPath:'输入完全一致的工作区路径以授予执行权限', guard:'工作区占用', guardNote:'发生中断后，须确认供应商进程及其工具子进程全部停止，再核对并解除占用。原生任务可在下方操作，其他运行时使用 CLI。',
    revokeConfirm:'撤销工作区授权并请求取消当前执行？', approveConfirm:'仅批准当前显示的请求？',
    retryConfirm:'从头创建关联的新尝试？此前的工作可能会重复执行。已暂停的原生任务可通过检查点恢复，保留上下文与剩余预算。', cancelConfirm:'请求取消此任务？',
    cancelRun:'取消任务', retry:'重试', events:'执行动态', approvals:'审批', artifacts:'产物', inspect:'查看', approve:'批准', deny:'拒绝',
    checkpoint:'恢复检查点', checkpointReady:'可恢复', checkpointUnavailable:'暂不可恢复', checkpointRevision:'版本',
    pauseAtCheckpoint:'在检查点暂停', pausePending:'已请求暂停', pauseNote:'当前操作到达已保存的检查点后暂停。若正在等待审批，仍需作出审批决定。',
    activeOperation:'操作进行中', uncertainOperation:'操作结果尚未确认', executionStopped:'我已核实此任务的供应商进程及其工具子进程已经全部停止。',
    reconcileExecution:'核对并解除占用', workspaceReviewed:'我已检查当前工作区，并确认从此检查点继续执行。',
    resumeCheckpoint:'从检查点恢复', resumeNote:'创建关联的续跑任务，保留已保存的上下文、已完成的工具调用和剩余预算。新的修改与命令仍需单独审批。',
    openContinuation:'打开续跑任务', submissionUnconfirmed:'尚未确认提交结果', checkSubmission:'查询此次提交',
    submissionNote:'查询原提交以取得执行结果。此次请求保留在当前标签页中，重复查询不会创建重复任务。',
    noItems:'暂无记录', prev:'上一页', next:'下一页', language:'语言', theme:'主题', system:'跟随系统', black:'纯黑', gray:'灰色',
    soft:'柔和白', white:'白色', connected:'已连接', reconnecting:'重连中', closed:'历史已加载', connecting:'连接中',
    eventGap:'事件序号异常，请重新选择任务以回放。', latestEvents:'最近事件（最多 500 条）', earlier:'更早一页',
    later:'更新一页', live:'返回实时', history:'历史分页', cancellation:'已请求取消，等待进程清理。',
    notAvailable:'不可用', localOnly:'仅本机 · 禁止远程暴露', error:'错误', save:'保存', runDetails:'任务详情',
    artifactNote:'供应商输出不等于独立验收。', reload:'重新连接', noProject:'未选择项目', noSession:'未选择会话',
    noRun:'未选择任务', truncated:'已截断', busy:'处理中…', close:'关闭', appearance:'外观', providerStatus:'运行时状态',
    worktrees:'Git 工作树', worktreeNote:'查看现有检出目录，或为独立任务创建受管理的工作树。每个工作区需要单独授权执行。', currentWorktree:'当前', lockedWorktree:'已锁定', prunableWorktree:'可清理', detached:'分离 HEAD',
    newWorktree:'新建工作树', worktreeName:'工作树项目名称', worktreeBranch:'新分支', newWorkspace:'新工作区路径', baseRef:'起始提交或分支',
    newWorktreeNote:'创建分支、工作树、项目与会话。打开后单独授权新工作区，即可使用供应商执行任务。', createWorktree:'创建工作树',
    managedWorktrees:'受管理的工作树', openWorktree:'打开会话', removeWorktree:'移除工作树', confirmRemoveWorktree:'移除干净工作树',
    removeWorktreeNote:'检查目录干净且空闲后，移除这一受管理的检出目录。保留分支与执行历史。', removeWorktreePath:'输入完全一致的工作树路径以确认移除',
    reconcileWorktree:'检查中断的工作树', reconcileWorktreePath:'确认要检查的工作树路径', reconcileWorktreeNote:'检查中断操作后的归属与仓库状态。验证通过的干净目录恢复为就绪；确认已经不存在的目录记录为已移除。',
    gitStopped:'我已核实此工作树此前的 Git 操作及其子进程已经停止。', worktreeCreating:'创建中', worktreeReady:'就绪', worktreeRemoving:'移除中', worktreeRemoved:'已移除', worktreeRecovery:'需要恢复检查',
    unknown:'未知', input:'任务输入', results:'执行证据', queued:'排队中', running:'运行中', paused:'已暂停',
    waiting:'等待审批', succeeded:'成功', failed:'失败', canceled:'已取消', recovering:'恢复中'
  }
} as const
type Key = keyof typeof messages.en
function stored<T extends string>(key: string, options: readonly T[], fallback: T): T {
  try { const value = localStorage.getItem(key); return options.includes(value as T) ? value as T : fallback }
  catch { return fallback }
}
export function usePreferences() {
  const locale = ref(stored('execvori.locale', ['system','en','zh'] as const, 'system'))
  const theme = ref(stored('execvori.theme', ['system','black','gray','soft','white'] as const, 'system'))
  const effective = computed(() => locale.value === 'system' ? (navigator.language.toLowerCase().startsWith('zh') ? 'zh' : 'en') : locale.value)
  function t(key: Key) { return messages[effective.value][key] }
  watchEffect(() => {
    document.documentElement.lang = effective.value === 'zh' ? 'zh-CN' : 'en'
    document.documentElement.dataset.theme = theme.value
    try { localStorage.setItem('execvori.locale',locale.value); localStorage.setItem('execvori.theme',theme.value) } catch { /* preferences are optional */ }
  })
  return { locale,theme,t }
}
