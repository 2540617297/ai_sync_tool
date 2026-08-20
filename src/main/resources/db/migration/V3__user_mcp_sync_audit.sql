-- 用户级 MCP 同步拥有独立于项目作业和 Skill 目录同步的审计边界。
-- MCP 只修改共享配置中的单个 Server；本表禁止保存配置正文、密钥值以及可能由密钥值派生的 Hash。
CREATE TABLE IF NOT EXISTS user_mcp_sync_audit (
    id TEXT PRIMARY KEY,
    batch_id TEXT NOT NULL,                       -- 同一次界面确认共享的展示批次 ID。
    source_kind TEXT NOT NULL,                    -- CENTRAL / USER_TOOL。
    artifact_id TEXT,                             -- 中央来源填写；工具间补齐为空。
    active_version_id TEXT,                       -- 中央来源的 Revision 身份；工具间补齐为空。
    server_name TEXT NOT NULL,
    source_tool TEXT,                             -- USER_TOOL 来源填写；中央来源为空。
    target_tool TEXT NOT NULL,
    target_path TEXT NOT NULL,
    operation_type TEXT NOT NULL,                 -- CREATE / UPDATE / NO_CHANGE / CONFLICT。
    status TEXT NOT NULL,                         -- STARTED / SUCCEEDED / FAILED。
    created_at TEXT NOT NULL,
    completed_at TEXT,
    backup_path TEXT,
    error_message TEXT
);

CREATE INDEX IF NOT EXISTS idx_user_mcp_sync_audit_created
    ON user_mcp_sync_audit(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_user_mcp_sync_audit_batch_status
    ON user_mcp_sync_audit(batch_id, status, created_at DESC);
