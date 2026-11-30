import { computed, ref, watchEffect } from 'vue'

export const messages = {
  en: {
    subtitle:'Local agent control', projects:'Projects', sessions:'Sessions', runs:'Runs', refresh:'Refresh', newProject:'New project',
    projectName:'Project name', workspace:'Absolute workspace path', create:'Create', cancel:'Cancel', newSession:'New session',
    selectProject:'Select or create a project', selectSession:'Select or create a session', selectRun:'Select or start a run',
    runtime:'Runtime', startRun:'Start run', prompt:'What should the agent do?', scenario:'Scenario', normal:'Normal',
    approval:'Approval fixture', wait:'Wait fixture', stubNote:'Stub is a simulation. It does not call a model or change files.',
    codexNote:'Codex is experimental. Live-provider acceptance is pending. A fresh provider thread is used per run.',
    authorize:'Authorize workspace', revoke:'Revoke grant', authorized:'Authorized', notAuthorized:'Not authorized',
    confirmPath:'Enter the exact registered workspace path to grant execution', guard:'Workspace guard', guardNote:'If interrupted, verify that the provider and all child tools stopped, then reconcile using the CLI. Do not clear the guard blindly.',
    revokeConfirm:'Revoke this workspace grant and request cancellation of its active work?', approveConfirm:'Approve only this displayed request?',
    retryConfirm:'Create a new linked attempt? This will not resume the previous provider thread.', cancelConfirm:'Request cancellation of this run?',
    cancelRun:'Cancel run', retry:'Retry', events:'Activity', approvals:'Approvals', artifacts:'Artifacts', inspect:'Inspect', approve:'Approve', deny:'Deny',
    noItems:'No records', prev:'Previous', next:'Next', language:'Language', theme:'Theme', system:'System', black:'Pure black', gray:'Gray',
    soft:'Soft white', white:'White', connected:'Connected', reconnecting:'Reconnecting', closed:'History complete', connecting:'Connecting',
    eventGap:'Unexpected event sequence. Reopen the run to replay.', latestEvents:'Recent events (up to 500)', earlier:'Earlier page',
    later:'Later page', live:'Return to live', history:'History page', cancellation:'Cancellation requested; waiting for cleanup.',
    notAvailable:'Unavailable', localOnly:'Local only · no remote exposure', error:'Error', save:'Save', runDetails:'Run details',
    artifactNote:'Provider output is not independent verification.', reload:'Reload connection', noProject:'No project selected', noSession:'No session selected',
    noRun:'No run selected', truncated:'Truncated', busy:'Working…', close:'Close', appearance:'Appearance', providerStatus:'Runtime status',
    worktrees:'Git worktrees', worktreeNote:'Read-only repository metadata. Other worktrees are not authorized automatically.', currentWorktree:'Current', lockedWorktree:'Locked', prunableWorktree:'Prunable', detached:'Detached HEAD',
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
    authorize:'授权工作区', revoke:'撤销授权', authorized:'已授权', notAuthorized:'未授权',
    confirmPath:'输入完全一致的工作区路径以授予执行权限', guard:'工作区占用', guardNote:'发生中断后，须确认供应商进程及其工具子进程全部停止，再通过 CLI 解除占用。不得盲目解除。',
    revokeConfirm:'撤销工作区授权并请求取消当前执行？', approveConfirm:'仅批准当前显示的请求？',
    retryConfirm:'创建关联的新尝试？不会续跑此前的供应商线程。', cancelConfirm:'请求取消此任务？',
    cancelRun:'取消任务', retry:'重试', events:'执行动态', approvals:'审批', artifacts:'产物', inspect:'查看', approve:'批准', deny:'拒绝',
    noItems:'暂无记录', prev:'上一页', next:'下一页', language:'语言', theme:'主题', system:'跟随系统', black:'纯黑', gray:'灰色',
    soft:'柔和白', white:'白色', connected:'已连接', reconnecting:'重连中', closed:'历史已加载', connecting:'连接中',
    eventGap:'事件序号异常，请重新选择任务以回放。', latestEvents:'最近事件（最多 500 条）', earlier:'更早一页',
    later:'更新一页', live:'返回实时', history:'历史分页', cancellation:'已请求取消，等待进程清理。',
    notAvailable:'不可用', localOnly:'仅本机 · 禁止远程暴露', error:'错误', save:'保存', runDetails:'任务详情',
    artifactNote:'供应商输出不等于独立验收。', reload:'重新连接', noProject:'未选择项目', noSession:'未选择会话',
    noRun:'未选择任务', truncated:'已截断', busy:'处理中…', close:'关闭', appearance:'外观', providerStatus:'运行时状态',
    worktrees:'Git 工作树', worktreeNote:'只读仓库元数据，不自动授权其他工作树。', currentWorktree:'当前', lockedWorktree:'已锁定', prunableWorktree:'可清理', detached:'分离 HEAD',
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
