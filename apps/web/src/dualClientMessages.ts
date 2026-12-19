export const dualClientMessages = {
  en: {
    clientAllowTasks:'Allow this device to start and follow up tasks',
    clientAllowTasksNote:'Applies only to existing sessions in the selected, locally authorized projects. The device cannot configure Agents, authorize folders or recover uncertain execution.',
    clientCanStartTasks:'Task creation enabled',
    clientStartAudit:'Start task', clientFollowupAudit:'Follow up task',
    finderTitle:'Find in workspace', finderPlaceholder:'Find a project, session or task…',
    finderScope:'Searches loaded projects, open sessions and the current task page. It does not search file contents.',
    finderEmpty:'No loaded items match this search.', finderKeys:'↑ ↓ to choose · Enter to open · Esc to close',
    finderWorkspaceOnly:'Return to the conversation to use workspace search.',
    finderProjects:'Projects', finderSessions:'Sessions', finderTasks:'Tasks',
    taskSearch:'Search this task page', taskFilter:'Filter tasks on this page',
    taskAll:'All', taskActive:'Running', taskAttention:'Needs attention', taskFinished:'Finished',
    taskFilterScope:'Filters apply to this page of the current session.',
    taskNoMatches:'No tasks on this page match. Clear the filter or browse another page.',
    taskClearFilters:'Clear task filters'
  },
  zh: {
    clientAllowTasks:'允许此设备发起任务及继续追问',
    clientAllowTasksNote:'仅限所选、已在本地授权的项目及其现有会话。设备不能配置 Agent、授权文件夹或恢复结果不确定的执行。',
    clientCanStartTasks:'允许发起任务',
    clientStartAudit:'发起任务', clientFollowupAudit:'继续追问',
    finderTitle:'工作台查找', finderPlaceholder:'查找项目、会话或任务…',
    finderScope:'搜索已加载的项目、打开的会话和当前页任务，不检索文件内容。',
    finderEmpty:'已加载内容中没有匹配结果。', finderKeys:'↑ ↓ 选择 · Enter 打开 · Esc 关闭',
    finderWorkspaceOnly:'返回对话后可使用工作台查找。',
    finderProjects:'项目', finderSessions:'会话', finderTasks:'任务',
    taskSearch:'搜索本页任务', taskFilter:'筛选本页任务',
    taskAll:'全部', taskActive:'执行中', taskAttention:'需处理', taskFinished:'已结束',
    taskFilterScope:'筛选范围为当前会话的本页任务。',
    taskNoMatches:'本页没有匹配任务，可清空筛选或查看其他页。',
    taskClearFilters:'清空任务筛选'
  }
} as const
