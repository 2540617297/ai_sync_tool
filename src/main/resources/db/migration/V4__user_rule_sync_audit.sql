-- 用户级 Rule 同步与项目 Rule 作业、用户级 Skill/MCP 使用独立审计边界。
-- 多文件协议只记录主要正文 Hash 和 Bundle 备份目录，不保存 Rule、AGENTS 或插件 manifest 正文。
CREATE TABLE IF NOT EXISTS user_rule_sync_audit (
    id TEXT PRIMARY KEY,
    batch_id TEXT NOT NULL,
    artifact_id TEXT NOT NULL,
    active_version_id TEXT NOT NULL,
    rule_name TEXT NOT NULL,
    target_tool TEXT NOT NULL,
    protocol TEXT NOT NULL,
    target_path TEXT NOT NULL,
    operation_type TEXT NOT NULL,
    expected_central_hash TEXT NOT NULL,
    expected_target_hash TEXT,
    actual_target_hash TEXT,
    status TEXT NOT NULL,
    created_at TEXT NOT NULL,
    completed_at TEXT,
    backup_path TEXT,
    error_message TEXT
);

CREATE INDEX IF NOT EXISTS idx_user_rule_sync_audit_created
    ON user_rule_sync_audit(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_user_rule_sync_audit_batch_status
    ON user_rule_sync_audit(batch_id, status, created_at DESC);
