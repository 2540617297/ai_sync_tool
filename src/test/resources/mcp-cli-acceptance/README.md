# MCP CLI 真实验收夹具

本目录只保存不含密钥、不会实际启动 Server 的最小项目级配置，用于选择性运行本机 CLI 验收。
普通 `test` 任务会跳过依赖本机安装和信任状态的用例；开发人员显式传入验收系统属性后，测试才会
调用只读的 `mcp list` 命令。

- `cursor-project`：验证 Cursor CLI 能发现 `.cursor/mcp.json` 中的项目级 Server。
- `codex-untrusted-project`：验证未信任项目会忽略 `.codex/config.toml`；运行前不得把该目录加入信任列表。

占位命令仅用于列表展示，验收过程不启动 MCP Server、不登录、不授权，也不记录 CLI 原始输出。

## Windows Codex 隔离验收

WindowsApps 内的应用绑定可执行文件可能拒绝普通开发终端启动。可以把官方 npm CLI 临时安装到
Gradle 的 `build` 目录，并通过环境变量把绝对入口传给测试；该方式不会修改全局 npm 安装或 PATH：

```powershell
npm install --prefix build/codex-cli-acceptance --no-save --ignore-scripts `
  @openai/codex@0.144.6
$env:AI_SYNC_MCP_ACCEPTANCE_CODEX_EXECUTABLE = `
  (Resolve-Path 'build/codex-cli-acceptance/node_modules/.bin/codex.cmd').Path
$env:AI_SYNC_MCP_ACCEPTANCE_CODEX_UNTRUSTED = 'true'
.\gradlew.bat test --tests `
  'com.ttxp.aisync.application.McpToolValidationRealCliAcceptanceTest.codex cli ignores project server when project is untrusted'
```

可信项目用例不会自动修改用户信任配置。调用方必须自行信任一个含有
`ai-sync-acceptance` Server 的项目，然后设置 `AI_SYNC_MCP_ACCEPTANCE_CODEX_TRUSTED=true` 和
`AI_SYNC_MCP_ACCEPTANCE_CODEX_TRUSTED_PROJECT=<绝对路径>`。
