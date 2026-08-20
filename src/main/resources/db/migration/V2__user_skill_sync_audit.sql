-- 用户级 Skill 同步使用独立审计表，避免把当前用户目录伪造成项目或让项目恢复器领取。
-- 只保存身份、路径和 Hash 证据；Skill 正文仅存在于中央 Revision、用户目标和受控备份中。
CREATE TABLE IF NOT EXISTS user_skill_sync_audit (
    id TEXT PRIMARY KEY,
    batch_id TEXT NOT NULL,                       -- 同一次界面确认共享的展示批次 ID。
    artifact_id TEXT NOT NULL,                    -- 中央制品身份快照；不设外键，删除制品后历史仍可解释。
    active_version_id TEXT NOT NULL,
    skill_name TEXT NOT NULL,
    target_tool TEXT NOT NULL,                    -- CODEX / CURSOR / CLAUDE。
    target_path TEXT NOT NULL,
    operation_type TEXT NOT NULL,                 -- CREATE / UPDATE / NO_CHANGE / CONFLICT。
    expected_central_hash TEXT NOT NULL,
    expected_target_hash TEXT,
    status TEXT NOT NULL,                         -- STARTED / SUCCEEDED / FAILED。
    created_at TEXT NOT NULL,
    completed_at TEXT,
    actual_target_hash TEXT,
    backup_path TEXT,
    error_message TEXT
);

CREATE INDEX IF NOT EXISTS idx_user_skill_sync_audit_created
    ON user_skill_sync_audit(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_user_skill_sync_audit_batch_status
    ON user_skill_sync_audit(batch_id, status, created_at DESC);
