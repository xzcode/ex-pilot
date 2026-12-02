export const qualityMessages = {
  en: {
    about: 'About', aboutTitle: 'About Execvori EX', aboutNote: 'Version and data compatibility for this local installation.',
    aboutVersion: 'Application version', aboutBuild: 'Build revision', aboutDevelopment: 'Development candidate',
    aboutUnsigned: 'Unsigned package', aboutRuntime: 'Java runtime', aboutPlatform: 'Platform',
    aboutData: 'Data format', aboutDataCurrent: 'Compatible with this application', aboutUpgradeBackup: 'Upgrade protection',
    aboutBackupEnabled: 'Backup before a data-format upgrade', aboutBackupUnavailable: 'Automatic upgrade backup unavailable',
    aboutUpdates: 'Updates', aboutManual: 'Manual installation', aboutManualNote: 'Quit the application before installing a trusted package. Keep the application data directory.',
    aboutPrivacy: 'The copied summary excludes project names, workspace paths, account credentials and logs.',
    aboutCopy: 'Copy diagnostic summary', aboutCopied: 'Diagnostic summary copied', aboutCopyFailed: 'The browser could not copy the summary. You can select and copy it below.',
    aboutSummary: 'Diagnostic summary', aboutLoadFailed: 'Version information could not be loaded. Refresh to try again.',
    aboutUnknown: 'Not recorded', aboutClose: 'Close About', skipContent: 'Skip to main content',
    displayTruncated: 'Display preview truncated; the retained event is available through the API.',
    approvalPending: 'Pending', approvalApproved: 'Approved', approvalDenied: 'Denied', approvalExpired: 'Expired'
  },
  zh: {
    about: '关于', aboutTitle: '关于 Execvori EX', aboutNote: '查看本机安装的版本与数据兼容信息。',
    aboutVersion: '应用版本', aboutBuild: '构建版本', aboutDevelopment: '开发候选版本',
    aboutUnsigned: '未签名软件包', aboutRuntime: 'Java 运行环境', aboutPlatform: '平台',
    aboutData: '数据格式', aboutDataCurrent: '与当前应用兼容', aboutUpgradeBackup: '升级保护',
    aboutBackupEnabled: '升级数据格式前自动备份', aboutBackupUnavailable: '自动升级备份不可用',
    aboutUpdates: '更新方式', aboutManual: '手动安装', aboutManualNote: '安装可信软件包前，请先退出应用，并保留应用数据目录。',
    aboutPrivacy: '复制的摘要不包含项目名称、工作区路径、账号凭据或日志。',
    aboutCopy: '复制诊断摘要', aboutCopied: '已复制诊断摘要', aboutCopyFailed: '浏览器无法复制摘要，可在下方选择文本后手动复制。',
    aboutSummary: '诊断摘要', aboutLoadFailed: '无法加载版本信息，请刷新重试。',
    aboutUnknown: '未记录', aboutClose: '关闭关于窗口', skipContent: '跳到主要内容',
    displayTruncated: '界面预览已截断；完整保留的事件可通过 API 读取。',
    approvalPending: '等待审批', approvalApproved: '已批准', approvalDenied: '已拒绝', approvalExpired: '已过期'
  }
} as const
