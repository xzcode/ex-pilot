import { computed, effectScope, ref, watch } from 'vue'
import { accessMessages } from './accessMessages'
import { engineeringMessages } from './engineeringMessages'
import { qualityMessages } from './qualityMessages'
import { teamMessages } from './teamMessages'
import { workbenchMessages } from './workbenchMessages'
import { harnessMessages } from './harnessMessages'
import { collaborationMessages } from './collaborationMessages'
import { workspaceMessages } from './workspaceMessages'
import { attachmentMessages } from './attachmentMessages'
import { dualClientMessages } from './dualClientMessages'

export const messages = {
  en: {
    ...accessMessages.en,
    ...engineeringMessages.en,
    ...qualityMessages.en,
    ...teamMessages.en,
    ...workbenchMessages.en,
    ...harnessMessages.en,
    ...collaborationMessages.en,
    ...workspaceMessages.en,
    ...attachmentMessages.en,
    ...dualClientMessages.en,
    remoteGateway:'Worker listener', remoteGatewayDisabled:'Enable the worker listener in server configuration before enrolling a worker.', remoteGatewayListening:'Listening', remoteGatewayStopped:'Not listening', remoteCertificate:'Server certificate SHA-256', remoteListenerAddress:'Listener address', remoteWorkerLeases:'Leases for this worker', remoteThisProject:'Current project', remoteBindingReview:'Review the remote path and runtime before saving this binding.', remoteRegisterUnconfirmed:'The token response was not received. A token may have been created; it will expire. Create a new one if needed.', remoteTokenSecure:'Keep this token private; it permits one worker identity to enroll.',
    remoteWorkers:'Remote workers', remoteWorkersNote:'Connect an operator-configured worker, then bind this project to one of its authorized workspaces.',
    remoteBack:'Back to project', remoteRegister:'Register a worker', remoteWorkerName:'Worker name', remoteCreateToken:'Create enrollment token',
    remoteToken:'Enrollment token', remoteTokenNote:'Use this token in the worker configuration before it expires. It is shown only here and is cleared when this panel closes.',
    remoteTokenExpires:'Expires', remoteTokenExpired:'The enrollment token has expired. Create a new token to enroll a worker.', remoteCopyToken:'Copy token', remoteTokenCopied:'Token copied',
    remoteForgetToken:'Hide token', remoteNoWorkers:'No workers have enrolled yet.', remoteSelectWorker:'Select a worker', remoteWorkerId:'Worker identity',
    remoteOnline:'Online', remoteOffline:'No recent heartbeat', remoteRevoked:'Revoked', remoteHeartbeat:'Last heartbeat',
    remoteBoot:'Current worker start', remoteCatalog:'Authorized worker workspaces', remoteNoCatalog:'No workspaces are available from this worker.',
    remoteWorkspace:'Worker workspace', remoteRevoke:'Revoke worker', remoteRevokeConfirm:'Revoke this worker identity and prevent new work? Running work may still need a separate stopped-process review.',
    remoteRevokedNote:'This identity can no longer take work. Revocation alone does not confirm that remote processes have stopped.',
    remoteBinding:'Project remote binding', remoteBindingNote:'The local project directory is an authorization scope. Remote execution uses the worker workspace selected here; files are not automatically copied or synchronized.',
    remoteBindingNone:'This project has no remote binding.', remoteBind:'Save binding', remoteBindingSaved:'Binding saved',
    remoteBindingRevision:'Binding revision', remoteRuntime:'Worker runtime', remoteChooseWorkspace:'Choose an authorized workspace',
    remoteBindingGrant:'Authorize the local project scope before binding remote execution.', remoteNoProject:'Select a project in the sidebar to configure its remote binding.',
    remoteStartSession:'Create remote session',
    remoteLease:'Lease', remoteLeaseRun:'Run', remoteLeaseProject:'Project identity', remoteLeaseExpires:'Lease expires', remoteLeaseGeneration:'Generation',
    remoteLeaseSequence:'Acknowledged event', remoteOpenRun:'Open run',
    remoteLeaseActive:'Active', remoteLeaseOffered:'Awaiting worker', remoteLeaseCompleted:'Completed', remoteLeaseUncertain:'Outcome uncertain',
    remoteCleanupConfirmed:'Stopped processes confirmed', remoteCleanupUnconfirmed:'Remote stop not confirmed', remoteReconciled:'Reviewed and released',
    remoteReconcile:'Record stopped-process review', remoteStopReview:'I have verified on the worker host that this lease and all of its owned processes have stopped, and reviewed the remote workspace.',
    remoteReconcileNote:'Check the worker host before confirming. This records the controller-side review and releases its retained ownership; it does not replay this attempt.',
    remoteLocalRecovery:'The worker host retains its own execution record and workspace ownership. After checking stopped processes, run its local inspect and reconcile steps for this lease before restarting the worker.',
    remoteReconcileDone:'Stopped-process review recorded', remoteProtocolScope:'Worker transport is separate from this local console. Enrollment does not expose the management API.',
    remoteNote:'This task runs in the project’s bound worker workspace. Review the worker, workspace and runtime before submitting; approvals and results appear here.',
    remoteLocalDag:'These workflows support local worktrees. Remote sessions are not included in this workflow profile.',
    remoteManageBinding:'Configure remote execution', capRemote:'Remote execution', remoteRefresh:'Refresh workers',
    workflows:'Agent workflows', workflowNote:'Run related tasks in separate worktrees. Dependencies set execution order; code is not copied or merged between worktrees.',
    newWorkflow:'New workflow', workflowName:'Workflow name', workflowConcurrency:'Maximum parallel agents', workflowAgents:'Agent tasks',
    workflowNode:'Task key', workflowNodeHint:'Letters, numbers, dots, underscores and hyphens; up to 64 characters.',
    workflowAssignment:'Worktree and session', workflowSelectAssignment:'Choose an independent worktree session',
    workflowDependencies:'Wait for tasks', workflowNoDependencies:'Starts when a slot is available', addWorkflowNode:'Add agent task', removeWorkflowNode:'Remove task',
    workflowTaskPrompt:'Task instructions', createWorkflow:'Create and run', workflowWorkspaceNote:'Use clean, separately authorized managed worktrees from this project, all starting from the same commit.',
    workflowNoWorkspaces:'Create managed worktrees above, open each one to authorize it, then return here and refresh the choices.',
    workflowRefreshWorkspaces:'Refresh worktree choices', workflowOpenWorkspace:'Open workspace to authorize', workflowBase:'Starting commit',
    workflowInvalidKeys:'Each task needs a unique valid key.', workflowMissingAssignment:'Select a different authorized worktree session for every task.',
    workflowMissingPrompt:'Enter instructions for every task.', workflowCycle:'Dependencies must not form a cycle.',
    workflowDifferentBase:'All selected worktrees must start from the same commit.', workflowParallelLimit:'Parallel agents must be a whole number between 1 and 256.',
    workflowReviewRequired:'Ready for review', workflowCanceling:'Canceling', cancelWorkflow:'Cancel workflow',
    workflowQueued:'Waiting for an available slot', workflowBlocked:'Waiting for successful dependencies', workflowStopped:'Workflow needs attention before further execution',
    workflowProgress:'Tasks succeeded', workflowActive:'Active agents', workflowOpenNode:'Open task', workflowReturn:'Back to workflow',
    workflowReviewNote:'Finished runs still need review. Check the actual changes and verification evidence before integrating the branches.',
    workflowRecoveryNote:'Inspect paused or failed tasks and reconcile retained guards. Workflow attempts cannot be retried or resumed independently; use Agent collaboration to review reassignment or failure takeover.',
    workflowEvidence:'Conflict and verification evidence', workflowCaptureEvidence:'Capture evidence', workflowEvidenceNote:'Captures actual Git changes and overlapping paths from all idle task worktrees. It does not merge branches or independently run tests.',
    workflowEvidenceUnavailable:'Evidence capture becomes available when every task is finished. Paused work must be reconciled and canceled first.',
    workflowEvidenceSnapshot:'Saved snapshot · later file changes are not included', workflowNoEvidence:'No evidence snapshot has been captured.',
    workflowEvidenceHistory:'Saved reports', workflowReportHistoryNote:'Choose a captured report to inspect its original evidence.',
    copyEvidence:'Copy report', evidenceCopied:'Report copied', workflowSubmissionUnconfirmed:'Workflow submission unconfirmed',
    workflowSubmissionNote:'The exact graph and request key are retained in this tab. Check this submission to recover its result without starting duplicate tasks.',
    workflowPendingProject:'Pending project', workflowNewTask:'agent', workflowDraft:'Configure agents', workflowEmpty:'No workflows yet',
    workflowSelected:'Selected workflow', workflowNodeCount:'Tasks', workflowOpenSelected:'Open workflow',
    subtitle:'Local agent control', projects:'Projects', sessions:'Sessions', runs:'Runs', refresh:'Refresh', newProject:'New project',
    projectName:'Project name', workspace:'Absolute workspace path', create:'Create', cancel:'Cancel', newSession:'New session',
    selectProject:'Select or create a project', selectSession:'Select or create a session', selectRun:'Select or start a run',
    runtime:'Runtime', startRun:'Start run', prompt:'What should the agent do?', scenario:'Scenario', normal:'Normal',
    approval:'Approval fixture', wait:'Wait fixture', stubNote:'Stub is a simulation. It does not call a model or change files.',
    codexNote:'Codex is experimental. Live-provider acceptance is pending. A fresh provider thread is used per run.',
    externalNote:'Each run starts a fresh provider session in this authorized workspace. Review individual file-change requests before approving.',
    exAgentNote:'EX Agent runs this task in the reviewed workspace. Tool actions require exact approval. Interrupted service requests retain their execution guard until the outcome is confirmed.',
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
    notAvailable:'Unavailable', localOnly:'Local console · loopback only', error:'Error', save:'Save', runDetails:'Run details',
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
    ...accessMessages.zh,
    ...engineeringMessages.zh,
    ...qualityMessages.zh,
    ...teamMessages.zh,
    ...workbenchMessages.zh,
    ...harnessMessages.zh,
    ...collaborationMessages.zh,
    ...workspaceMessages.zh,
    ...attachmentMessages.zh,
    ...dualClientMessages.zh,
    remoteGateway:'Worker 监听器', remoteGatewayDisabled:'请先在服务配置中启用 Worker 监听器，再注册 Worker。', remoteGatewayListening:'监听中', remoteGatewayStopped:'未监听', remoteCertificate:'服务端证书 SHA-256', remoteListenerAddress:'监听地址', remoteWorkerLeases:'此 Worker 的租约', remoteThisProject:'当前项目', remoteBindingReview:'保存绑定前，请核对远程目录与运行时。', remoteRegisterUnconfirmed:'尚未收到令牌响应。可能已创建的令牌会自行到期；需要时可生成新令牌。', remoteTokenSecure:'请妥善保管此令牌，它允许注册一个 Worker 身份。',
    remoteWorkers:'远程 Worker', remoteWorkersNote:'接入由主机管理员配置的 Worker，再将项目绑定到该 Worker 已授权的工作区。',
    remoteBack:'返回项目', remoteRegister:'注册 Worker', remoteWorkerName:'Worker 名称', remoteCreateToken:'生成注册令牌',
    remoteToken:'注册令牌', remoteTokenNote:'请在到期前将令牌用于 Worker 配置。令牌仅在此处显示，关闭面板后即清除。',
    remoteTokenExpires:'到期时间', remoteTokenExpired:'注册令牌已到期。请生成新令牌后再注册 Worker。', remoteCopyToken:'复制令牌', remoteTokenCopied:'令牌已复制',
    remoteForgetToken:'隐藏令牌', remoteNoWorkers:'尚无已注册的 Worker。', remoteSelectWorker:'选择 Worker', remoteWorkerId:'Worker 身份',
    remoteOnline:'在线', remoteOffline:'暂无近期心跳', remoteRevoked:'已撤销', remoteHeartbeat:'最后心跳',
    remoteBoot:'本次 Worker 启动', remoteCatalog:'Worker 已授权工作区', remoteNoCatalog:'此 Worker 暂无可用工作区。',
    remoteWorkspace:'Worker 工作区', remoteRevoke:'撤销 Worker', remoteRevokeConfirm:'撤销此 Worker 身份并阻止新任务？正在执行的任务仍可能需要单独核实进程已停止。',
    remoteRevokedNote:'此身份不能再领取任务。撤销身份本身不能证明远程进程已经停止。',
    remoteBinding:'项目远程绑定', remoteBindingNote:'本机项目目录用于确定授权范围。远程任务在此处选定的 Worker 工作区执行；文件不会自动复制或同步。',
    remoteBindingNone:'此项目尚未配置远程绑定。', remoteBind:'保存绑定', remoteBindingSaved:'绑定已保存',
    remoteBindingRevision:'绑定版本', remoteRuntime:'Worker 运行时', remoteChooseWorkspace:'选择已授权工作区',
    remoteBindingGrant:'请先授权本机项目范围，再配置远程执行绑定。', remoteNoProject:'请在侧边栏选择项目，以配置其远程绑定。',
    remoteStartSession:'创建远程会话',
    remoteLease:'租约', remoteLeaseRun:'任务', remoteLeaseProject:'项目标识', remoteLeaseExpires:'租约到期', remoteLeaseGeneration:'代次',
    remoteLeaseSequence:'已确认事件', remoteOpenRun:'打开任务',
    remoteLeaseActive:'执行中', remoteLeaseOffered:'等待 Worker 领取', remoteLeaseCompleted:'已完成', remoteLeaseUncertain:'结果尚未确认',
    remoteCleanupConfirmed:'已确认进程停止', remoteCleanupUnconfirmed:'尚未确认远端停止', remoteReconciled:'已核对并解除占用',
    remoteReconcile:'记录停止核对', remoteStopReview:'我已在 Worker 主机上核实此租约及其全部子进程已经停止，并检查了远程工作区。',
    remoteReconcileNote:'请先检查 Worker 主机再确认。此操作记录控制端核对结果并解除控制端的遗留占用，不会重放本次任务。',
    remoteLocalRecovery:'Worker 主机保留独立的执行记录与工作区占用。核实进程已停止后，还须在该主机对本租约执行本机检查与核对，再重启 Worker。',
    remoteReconcileDone:'已记录停止核对', remoteProtocolScope:'Worker 通道独立于本机控制台。注册 Worker 不会公开管理接口。',
    remoteNote:'任务会在项目绑定的 Worker 工作区执行。提交前请核对 Worker、工作区及运行时；审批和结果仍在此处展示。',
    remoteLocalDag:'此工作流使用本机工作树，当前不包含远程会话。',
    remoteManageBinding:'配置远程执行', capRemote:'远程执行', remoteRefresh:'刷新 Worker',
    workflows:'多 Agent 工作流', workflowNote:'将关联任务放在独立工作树中执行。依赖决定执行顺序，代码不会自动在工作树之间复制或合并。',
    newWorkflow:'新建工作流', workflowName:'工作流名称', workflowConcurrency:'最大并行 Agent 数', workflowAgents:'Agent 任务',
    workflowNode:'任务标识', workflowNodeHint:'使用字母、数字、点、下划线或连字符，最多 64 个字符。',
    workflowAssignment:'工作树与会话', workflowSelectAssignment:'选择独立工作树中的会话',
    workflowDependencies:'等待前置任务', workflowNoDependencies:'有空闲名额后即可开始', addWorkflowNode:'添加 Agent 任务', removeWorkflowNode:'移除任务',
    workflowTaskPrompt:'任务说明', createWorkflow:'创建并运行', workflowWorkspaceNote:'选择当前项目下干净且分别授权的受管理工作树；所有工作树须从同一提交开始。',
    workflowNoWorkspaces:'请先在上方创建受管理工作树，分别打开并授权，再回到此处刷新选项。',
    workflowRefreshWorkspaces:'刷新工作树选项', workflowOpenWorkspace:'打开工作区并授权', workflowBase:'起始提交',
    workflowInvalidKeys:'每个任务需要唯一且符合格式的标识。', workflowMissingAssignment:'请为每个任务选择不同且已授权的工作树会话。',
    workflowMissingPrompt:'请填写每个任务的说明。', workflowCycle:'任务依赖不能形成循环。',
    workflowDifferentBase:'所有选定工作树须从同一提交开始。', workflowParallelLimit:'并行 Agent 数须为 1 至 256 的整数。',
    workflowReviewRequired:'等待验收', workflowCanceling:'取消中', cancelWorkflow:'取消工作流',
    workflowQueued:'等待空闲执行名额', workflowBlocked:'等待前置任务成功', workflowStopped:'工作流需要检查后再处理',
    workflowProgress:'已成功任务', workflowActive:'正在执行', workflowOpenNode:'打开任务', workflowReturn:'返回工作流',
    workflowReviewNote:'任务执行结束后仍需验收。整合分支前，请检查实际改动和验证证据。',
    workflowRecoveryNote:'检查暂停或失败的任务，并核对遗留占用。工作流内的尝试不能单独重试或恢复；请在 Agent 协作中审阅重新分配或失败接管。',
    workflowEvidence:'冲突与验证证据', workflowCaptureEvidence:'采集证据', workflowEvidenceNote:'从全部已空闲的任务工作树采集实际 Git 改动及重叠路径。此操作不合并分支，也不单独执行测试。',
    workflowEvidenceUnavailable:'所有任务结束后才能采集证据。暂停的任务须先核对占用并取消。',
    workflowEvidenceSnapshot:'已保存快照 · 不包含后续文件改动', workflowNoEvidence:'尚未采集证据快照。',
    workflowEvidenceHistory:'历史报告', workflowReportHistoryNote:'选择已保存的报告，查看当次采集的原始证据。',
    copyEvidence:'复制报告', evidenceCopied:'报告已复制', workflowSubmissionUnconfirmed:'尚未确认工作流提交结果',
    workflowSubmissionNote:'当前标签页保留了完整任务图和提交标识。查询原提交即可取得结果，不会重复启动任务。',
    workflowPendingProject:'待确认项目', workflowNewTask:'agent', workflowDraft:'配置 Agent', workflowEmpty:'暂无工作流',
    workflowSelected:'当前工作流', workflowNodeCount:'任务数', workflowOpenSelected:'打开工作流',
    subtitle:'本地智能体控制台', projects:'项目', sessions:'会话', runs:'任务', refresh:'刷新', newProject:'新建项目',
    projectName:'项目名称', workspace:'工作区绝对路径', create:'创建', cancel:'取消', newSession:'新建会话',
    selectProject:'选择或创建一个项目', selectSession:'选择或创建一个会话', selectRun:'选择或启动一个任务',
    runtime:'运行时', startRun:'启动任务', prompt:'让智能体做什么？', scenario:'执行场景', normal:'正常',
    approval:'审批演示', wait:'等待演示', stubNote:'Stub 仅用于模拟，不调用模型，也不修改文件。',
    codexNote:'Codex 为实验性接入，真实供应商验收尚未完成。每个任务创建新的供应商线程。',
    externalNote:'每个任务在当前已授权工作区创建新的供应商会话。文件修改请求会逐项展示供你审批。',
    exAgentNote:'EX Agent 在已审核的工作区执行任务。工具操作需要逐项批准；服务连接中断时会保留执行占用，直到确认实际结果。',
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
    notAvailable:'不可用', localOnly:'本机控制台 · 仅监听本机', error:'错误', save:'保存', runDetails:'任务详情',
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
export type MessageKey = keyof typeof messages.en
const LOCALES = ['system','en','zh'] as const
const THEMES = ['system','black','gray','soft','white'] as const
export type LocalePreference = typeof LOCALES[number]
export type ThemePreference = typeof THEMES[number]
export type DisplayLanguage = 'en' | 'zh'

function valid<T extends string>(value: string | null, options: readonly T[], fallback: T): T {
  return options.includes(value as T) ? value as T : fallback
}
function stored<T extends string>(key: string, options: readonly T[], fallback: T): T {
  try { return valid(localStorage.getItem(key), options, fallback) }
  catch { return fallback }
}
/** Match the first supported language in the user's ordered browser preferences. */
export function systemLanguage(languages: readonly string[]): DisplayLanguage {
  for (const language of languages) {
    const family = language.toLowerCase().replaceAll('_','-').split('-')[0]
    if (family === 'en' || family === 'zh') return family
  }
  return 'en'
}
function browserLanguage(): DisplayLanguage {
  return typeof navigator === 'undefined' ? 'en' : systemLanguage(navigator.languages?.length ? navigator.languages : [navigator.language])
}

// All console components use one preference state. It contains appearance choices only;
// authentication, CSRF values and execution/submission state never enter this store.
const locale = ref(stored('execvori.locale', LOCALES, 'system'))
const theme = ref(stored('execvori.theme', THEMES, 'system'))
const browserLocale = ref(browserLanguage())
const effective = computed(() => locale.value === 'system' ? browserLocale.value : locale.value)
const dateLocale = computed(() => effective.value === 'zh' ? 'zh-CN' : 'en-US')
let started = false
let acceptingStorage = false
function persist(key: string, value: string) {
  if (acceptingStorage) return
  try { localStorage.setItem(key,value) } catch { /* In-memory preferences work when storage is blocked. */ }
}
function readChangedPreference(event: StorageEvent) {
  try { if (event.storageArea && event.storageArea !== localStorage) return } catch { return }
  if (event.key !== null && event.key !== 'execvori.locale' && event.key !== 'execvori.theme') return
  acceptingStorage = true
  try {
    if (event.key === null || event.key === 'execvori.locale') locale.value = stored('execvori.locale',LOCALES,'system')
    if (event.key === null || event.key === 'execvori.theme') theme.value = stored('execvori.theme',THEMES,'system')
  } finally { acceptingStorage = false }
}
function refreshLanguage() { browserLocale.value = browserLanguage() }
function initializePreferences() {
  if (started || typeof document === 'undefined') return
  started = true
  // Detached scope lives with this browser document, rather than whichever panel uses it first.
  effectScope(true).run(() => {
    watch(locale, value => persist('execvori.locale',value), {flush:'sync'})
    watch(theme, value => persist('execvori.theme',value), {flush:'sync'})
    watch(effective, value => { document.documentElement.lang = value === 'zh' ? 'zh-CN' : 'en' }, {immediate:true,flush:'sync'})
    watch(theme, value => { document.documentElement.dataset.theme = value }, {immediate:true,flush:'sync'})
  })
  window.addEventListener('languagechange',refreshLanguage)
  window.addEventListener('storage',readChangedPreference)
}
export function formatDate(value?: string | null): string {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '—' : new Intl.DateTimeFormat(dateLocale.value, {dateStyle:'medium',timeStyle:'medium'}).format(date)
}
function t(key: MessageKey) { return messages[effective.value][key] }
export function usePreferences() {
  initializePreferences()
  return {locale,theme,effective,t,formatDate}
}
