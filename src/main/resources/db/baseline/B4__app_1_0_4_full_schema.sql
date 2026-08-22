-- ============================================================================
-- B4 完整初始化基线（首次随 AI Sync Tool 1.0.4 发布）
--
-- 仅允许空数据库使用；已有正式数据库必须继续执行 V<N> 连续迁移。该文件发布后永久冻结。
-- 当前基线由截至 V4 的纯新增结构迁移机械汇总；发布检查必须用结构指纹证明它与
-- V1 -> V4 增量路径完全一致。后续若迁移包含数据转换，应人工整理最终 DDL，不能
-- 把已淘汰的历史转换继续拼入新基线。
-- ============================================================================

-- 来源：V1__initial_schema.sql
-- ============================================================================
-- V1__initial_schema.sql（AI Sync Tool 1.0.0 正式首版基线）
--
-- 此文件定义首次正式发布的完整结构。从 1.0.0 发布起禁止修改既有 SQL；新增字段、表、索引或
-- 数据回填必须创建下一个连续版本迁移。DatabaseMigrator 在执行时直接保存本脚本 SHA-256。
--
-- 业务背景：应用不会修改用户的真实项目目录，只会在这里缓存“扫描结果的摘要”，
-- 方便界面在不重新扫描磁盘的情况下快速展示项目列表和上一次识别到的制品。
-- ============================================================================

-- project：已登记项目的主表，一行对应界面“项目”页面左侧树中的一个叶子节点。
CREATE TABLE IF NOT EXISTS project (
    id TEXT PRIMARY KEY,                          -- 项目登记的稳定唯一标识（应用层生成的 UUID 等）。
    name TEXT NOT NULL,                           -- 展示名称，通常来自目录名。
    root_path TEXT NOT NULL UNIQUE,                -- 项目自身的绝对根目录；全库唯一，避免重复登记同一项目。
    workspace_path TEXT NOT NULL,                  -- 该项目归属的工作区根目录，用于界面两级树形分组。
    build_system TEXT NOT NULL,                    -- 识别出的构建体系（MAVEN/GRADLE/UNKNOWN），仅用于展示。
    last_scanned_at TEXT,                          -- 最近一次成功刷新扫描缓存的时间（ISO-8601），未扫描过为空。
    artifact_count INTEGER NOT NULL DEFAULT 0,     -- 最近一次扫描识别到的制品（Skill/MCP/Rule）总数缓存值。
    issue_count INTEGER NOT NULL DEFAULT 0         -- 最近一次扫描记录的非致命问题数量缓存值。
);

-- project_tag：项目的用户自定义标签，多对多关系用“项目 ID + 标签”联合主键实现去重。
CREATE TABLE IF NOT EXISTS project_tag (
    project_id TEXT NOT NULL,
    tag TEXT NOT NULL,
    PRIMARY KEY (project_id, tag),
    FOREIGN KEY (project_id) REFERENCES project(id) ON DELETE CASCADE  -- 项目被移除登记时标签一并清理。
);

-- project_scan_cache：每个项目最近一次扫描的摘要信息（一对一，主键即项目 ID）。
CREATE TABLE IF NOT EXISTS project_scan_cache (
    project_id TEXT PRIMARY KEY,
    scanned_at TEXT NOT NULL,               -- 本次扫描发生的时间。
    scanned_file_count INTEGER NOT NULL,    -- 本次扫描实际进入适配器识别流程的文件数量。
    duration_millis INTEGER NOT NULL,       -- 本次扫描耗时，单位毫秒，用于性能观察。
    FOREIGN KEY (project_id) REFERENCES project(id) ON DELETE CASCADE
);

-- discovered_artifact_cache：某次扫描中识别出的单个制品（Skill/MCP/Rule）快照缓存。
CREATE TABLE IF NOT EXISTS discovered_artifact_cache (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    project_id TEXT NOT NULL,
    name TEXT NOT NULL,                 -- 制品名称（来自 frontmatter 或路径推导）。
    type TEXT NOT NULL,                 -- 制品类型：SKILL / MCP / RULE。
    tool TEXT NOT NULL,                 -- 识别出该制品的 AI 工具：CODEX / CURSOR / CLAUDE。
    scope TEXT NOT NULL,                -- 生效范围：PROJECT（项目级）或 USER（用户级，当前未使用）。
    path TEXT NOT NULL,                 -- 制品文件或目录的绝对路径。
    checksum TEXT NOT NULL,             -- 内容 SHA-256（小写十六进制），用于跨项目比较是否相同版本。
    recognition_reason TEXT NOT NULL,   -- 说明该文件为何被识别为此类制品的可读原因。
    FOREIGN KEY (project_id) REFERENCES project(id) ON DELETE CASCADE
);

-- artifact_metadata_cache：制品快照的附加元数据（如 frontmatter 中的自定义字段），一对多。
CREATE TABLE IF NOT EXISTS artifact_metadata_cache (
    artifact_cache_id INTEGER NOT NULL,
    metadata_key TEXT NOT NULL,
    metadata_value TEXT NOT NULL,
    PRIMARY KEY (artifact_cache_id, metadata_key),
    FOREIGN KEY (artifact_cache_id) REFERENCES discovered_artifact_cache(id) ON DELETE CASCADE
);

-- scan_issue_cache：某次扫描中遇到的非致命问题（如单个文件读取/解析失败），不影响其它文件。
CREATE TABLE IF NOT EXISTS scan_issue_cache (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    project_id TEXT NOT NULL,
    path TEXT NOT NULL,       -- 出问题的文件系统路径。
    message TEXT NOT NULL,    -- 可直接展示给用户的脱敏错误说明。
    FOREIGN KEY (project_id) REFERENCES project(id) ON DELETE CASCADE
);

-- 按项目 ID 查询制品/问题缓存是最高频的查询路径，建立索引避免全表扫描。
CREATE INDEX IF NOT EXISTS idx_artifact_cache_project ON discovered_artifact_cache(project_id);
CREATE INDEX IF NOT EXISTS idx_issue_cache_project ON scan_issue_cache(project_id);

-- artifact：中央制品身份；正文由 artifact_version 指向的文件系统快照保存。
CREATE TABLE IF NOT EXISTS artifact (
    id TEXT PRIMARY KEY,
    namespace TEXT NOT NULL,                    -- COMPANY / LOCAL。
    type TEXT NOT NULL,                         -- SKILL / MCP / RULE。
    name TEXT NOT NULL,
    normalized_name TEXT NOT NULL,
    storage_key TEXT NOT NULL,
    working_path TEXT,                          -- Skill 当前可编辑工作目录；其它类型为空。
    last_refreshed_at TEXT,
    active_version_id TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (namespace, type, normalized_name),
    UNIQUE (namespace, type, storage_key)
);

-- artifact_version：中央制品不可变 Revision；同一内容 Hash 不重复制造版本。
CREATE TABLE IF NOT EXISTS artifact_version (
    id TEXT PRIMARY KEY,
    artifact_id TEXT NOT NULL,
    catalog_revision INTEGER NOT NULL,
    content_hash TEXT NOT NULL,
    source_project_id TEXT,
    source_path TEXT,
    storage_path TEXT NOT NULL,
    status TEXT NOT NULL,
    created_at TEXT NOT NULL,
    UNIQUE (artifact_id, catalog_revision),
    UNIQUE (artifact_id, content_hash),
    FOREIGN KEY (artifact_id) REFERENCES artifact(id) ON DELETE CASCADE,
    FOREIGN KEY (source_project_id) REFERENCES project(id) ON DELETE SET NULL
);

-- 每次激活 Revision 的独立审计；制品删除后随制品清理。
CREATE TABLE IF NOT EXISTS artifact_activation_history (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    artifact_id TEXT NOT NULL,
    version_id TEXT NOT NULL,
    activated_at TEXT NOT NULL,
    reason TEXT NOT NULL,
    FOREIGN KEY (artifact_id) REFERENCES artifact(id) ON DELETE CASCADE,
    FOREIGN KEY (version_id) REFERENCES artifact_version(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_artifact_version_artifact ON artifact_version(artifact_id);
CREATE INDEX IF NOT EXISTS idx_artifact_active_version ON artifact(active_version_id);

-- skill_repository：用户显式添加的公开 GitHub Skill 仓库。
-- 仓库只负责远程发现和下载，任何 Skill 必须先进入 local 中央工作目录和不可变 Revision，
-- 后续才能通过订阅/计划同步到项目或用户目录；本表不保存 GitHub Token 或其它认证信息。
CREATE TABLE IF NOT EXISTS skill_repository (
    id TEXT PRIMARY KEY,
    owner TEXT NOT NULL,
    name TEXT NOT NULL,
    branch TEXT NOT NULL,
    enabled INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (owner COLLATE NOCASE, name COLLATE NOCASE, branch COLLATE NOCASE)
);

CREATE INDEX IF NOT EXISTS idx_skill_repository_enabled
    ON skill_repository(enabled, owner COLLATE NOCASE, name COLLATE NOCASE);

-- subscription：项目、制品、目标工具和物理目标路径的稳定绑定；Codex Skill 一个逻辑订阅最多有两条路径绑定。
CREATE TABLE IF NOT EXISTS subscription (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL,
    artifact_id TEXT NOT NULL,
    target_tool TEXT NOT NULL,
    target_relative_path TEXT NOT NULL,
    enabled INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (project_id, artifact_id, target_tool, target_relative_path),
    FOREIGN KEY (project_id) REFERENCES project(id) ON DELETE CASCADE,
    FOREIGN KEY (artifact_id) REFERENCES artifact(id) ON DELETE CASCADE
);

-- sync_baseline：最近一次成功同步的三方比较基线；只在真实写入校验完成后提交。
CREATE TABLE IF NOT EXISTS sync_baseline (
    subscription_id TEXT PRIMARY KEY,
    artifact_version_id TEXT NOT NULL,
    central_hash TEXT NOT NULL,
    target_hash TEXT NOT NULL,
    synced_at TEXT NOT NULL,
    FOREIGN KEY (subscription_id) REFERENCES subscription(id) ON DELETE CASCADE,
    FOREIGN KEY (artifact_version_id) REFERENCES artifact_version(id) ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_subscription_project ON subscription(project_id);
CREATE INDEX IF NOT EXISTS idx_subscription_artifact ON subscription(artifact_id);

-- 中央制品硬删除后的最小审计；不设外键，确保原制品删除后记录仍可解释。
CREATE TABLE IF NOT EXISTS artifact_removal_history (
    id TEXT PRIMARY KEY,
    artifact_id TEXT NOT NULL,
    namespace TEXT NOT NULL,
    type TEXT NOT NULL,
    name TEXT NOT NULL,
    storage_key TEXT NOT NULL,
    trash_path TEXT,
    revision_count INTEGER NOT NULL,
    subscription_count INTEGER NOT NULL,
    removed_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_artifact_removal_artifact ON artifact_removal_history(artifact_id);
CREATE INDEX IF NOT EXISTS idx_artifact_removal_time ON artifact_removal_history(removed_at);

-- 项目级/用户级 MCP 单 Server 移除审计；与同步作业隔离，避免用户级操作伪造项目或被恢复器领取。
-- 只保存身份、路径和 Hash 证据，不保存共享配置正文、Literal、环境变量值或其它潜在密钥。
CREATE TABLE IF NOT EXISTS mcp_removal_audit (
    id TEXT PRIMARY KEY,
    scope TEXT NOT NULL,                         -- PROJECT / USER。
    tool TEXT NOT NULL,                          -- CODEX / CURSOR / CLAUDE。
    server_name TEXT NOT NULL,
    target_path TEXT NOT NULL,
    project_id TEXT,                             -- 用户级移除为空；审计快照不设外键。
    project_name TEXT,                           -- 用户级移除为空；项目删除后仍可解释历史。
    expected_file_hash TEXT NOT NULL,
    expected_server_hash TEXT NOT NULL,
    status TEXT NOT NULL,                        -- STARTED / SUCCEEDED / FAILED。
    created_at TEXT NOT NULL,
    completed_at TEXT,
    installed_file_hash TEXT,
    backup_path TEXT,
    error_message TEXT
);

CREATE INDEX IF NOT EXISTS idx_mcp_removal_audit_created ON mcp_removal_audit(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_mcp_removal_audit_scope_status ON mcp_removal_audit(scope, status, created_at DESC);

-- 项目级/用户级 Skill 目录移除审计；正文仅保存在受信备份中，SQLite 不保存 Skill 文件内容。
-- STARTED 必须先于目录原子移出目标路径落库，供异常退出后在操作日志中明确提示人工核对。
CREATE TABLE IF NOT EXISTS skill_removal_audit (
    id TEXT PRIMARY KEY,
    scope TEXT NOT NULL,                         -- PROJECT / USER。
    skill_name TEXT NOT NULL,
    target_path TEXT NOT NULL,
    project_id TEXT,                             -- 用户级移除为空；历史快照不设外键。
    project_name TEXT,
    expected_directory_hash TEXT NOT NULL,
    status TEXT NOT NULL,                        -- STARTED / SUCCEEDED / FAILED。
    created_at TEXT NOT NULL,
    completed_at TEXT,
    backup_path TEXT,
    error_message TEXT
);

CREATE INDEX IF NOT EXISTS idx_skill_removal_audit_created ON skill_removal_audit(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_skill_removal_audit_scope_status ON skill_removal_audit(scope, status, created_at DESC);

-- 最近目录独立于项目登记保存，供目录输入框历史下拉使用。
CREATE TABLE IF NOT EXISTS recent_directory (
    path TEXT PRIMARY KEY COLLATE NOCASE,
    last_used_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_recent_directory_last_used ON recent_directory(last_used_at DESC);

-- Rule 列表元数据；不提供标签列，标题同时镜像 Revision 中的路由标题。
CREATE TABLE IF NOT EXISTS rule_artifact_metadata (
    artifact_id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    rule_kind TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (artifact_id) REFERENCES artifact(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_rule_metadata_kind ON rule_artifact_metadata(rule_kind);

-- sync_job：一次项目级安全事务的作业头；batch_id 把一次用户确认的跨协议作业聚合展示。
CREATE TABLE IF NOT EXISTS sync_job (
    id TEXT PRIMARY KEY,
    batch_id TEXT NOT NULL,
    project_id TEXT NOT NULL,                    -- 审计快照，不设外键，项目移除后历史仍可读。
    project_name TEXT NOT NULL,
    plan_id TEXT NOT NULL,
    status TEXT NOT NULL,
    created_at TEXT NOT NULL,
    completed_at TEXT,
    error_message TEXT,
    artifact_type TEXT NOT NULL DEFAULT 'SKILL'  -- SKILL / MCP / RULE，恢复协议严格隔离。
);

-- sync_execution：逐操作安全日志、恢复路径、双 Hash 和历史撤销证据的最终结构。
CREATE TABLE IF NOT EXISTS sync_execution (
    id TEXT PRIMARY KEY,
    job_id TEXT NOT NULL,
    subscription_id TEXT NOT NULL,               -- 审计快照；订阅移除后仍保留。
    artifact_name TEXT NOT NULL,
    active_version_id TEXT NOT NULL,
    operation_type TEXT NOT NULL,                 -- CREATE / UPDATE / NO_CHANGE。
    target_path TEXT NOT NULL,
    expected_central_hash TEXT NOT NULL,
    expected_target_hash TEXT,
    stage TEXT NOT NULL,
    backup_path TEXT,
    rollback_path TEXT,
    staging_path TEXT,
    actual_target_hash TEXT,
    error_message TEXT,
    operation_order INTEGER NOT NULL,
    expected_container_hash TEXT,                 -- MCP/Rule 共享容器写入前 Hash。
    actual_container_hash TEXT,                   -- 作业完成后的最终容器 Hash。
    installed_container_hash TEXT,                -- MCP 单步刚安装后的容器 Hash，供倒序历史回滚。
    rule_management_mode TEXT NOT NULL DEFAULT 'INDEPENDENT_FILE',
    desired_target_hash TEXT,
    expected_previous_container_hash TEXT,
    manifest_path TEXT,
    expected_manifest_hash TEXT,
    desired_manifest_hash TEXT,
    actual_manifest_hash TEXT,
    manifest_rollback_path TEXT,
    manifest_staging_path TEXT,
    rollback_metadata_captured INTEGER NOT NULL DEFAULT 0,
    previous_baseline_version_id TEXT,
    previous_baseline_central_hash TEXT,
    previous_baseline_target_hash TEXT,
    previous_baseline_synced_at TEXT,
    FOREIGN KEY (job_id) REFERENCES sync_job(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_sync_job_created_at ON sync_job(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_sync_job_artifact_status ON sync_job(artifact_type, status, created_at);
CREATE INDEX IF NOT EXISTS idx_sync_job_batch_created_at ON sync_job(batch_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_sync_job_batch_status ON sync_job(batch_id, status, created_at);
CREATE INDEX IF NOT EXISTS idx_sync_execution_job_order ON sync_execution(job_id, operation_order);
CREATE INDEX IF NOT EXISTS idx_sync_execution_stage ON sync_execution(stage);

-- ai_recognition_run：项目 AI 识别的结构化草稿/确认批次；原始 CLI 输出正文禁止进入本表。
CREATE TABLE IF NOT EXISTS ai_recognition_run (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL,
    project_fingerprint TEXT NOT NULL,
    status TEXT NOT NULL,
    access_mode TEXT NOT NULL,
    cli_tool TEXT,
    cli_version TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    confirmed_at TEXT,
    error_summary TEXT,
    stdout_bytes INTEGER NOT NULL DEFAULT 0,
    stderr_bytes INTEGER NOT NULL DEFAULT 0,
    raw_output_truncated INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY (project_id) REFERENCES project(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_ai_recognition_run_project_updated
    ON ai_recognition_run(project_id, updated_at DESC);

-- recognized_asset：一个逻辑资产组。id 是“run_id + 稳定逻辑 UUID”的仓储存储键，避免相同逻辑资产跨批次复用 UUID 时冲突；root_relative_path 可以为空表示跨目录组合资产。
CREATE TABLE IF NOT EXISTS recognized_asset (
    id TEXT PRIMARY KEY,
    run_id TEXT NOT NULL,
    name TEXT NOT NULL,
    kind TEXT NOT NULL,
    root_relative_path TEXT,
    source TEXT NOT NULL,
    confidence REAL NOT NULL,
    user_confirmed INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY (run_id) REFERENCES ai_recognition_run(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_recognized_asset_run ON recognized_asset(run_id);

-- recognized_asset_member：资产组的跨目录成员；同一项目路径的 PRIMARY 唯一性由仓储事务校验。
CREATE TABLE IF NOT EXISTS recognized_asset_member (
    asset_id TEXT NOT NULL,
    relative_path TEXT NOT NULL,
    role TEXT NOT NULL,
    ownership TEXT NOT NULL,
    entry_point INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (asset_id, relative_path),
    FOREIGN KEY (asset_id) REFERENCES recognized_asset(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_recognized_asset_member_path ON recognized_asset_member(relative_path);

-- recognized_asset_dependency：Skill 对项目根内普通文件或受限目录快照的人工外部依赖。
-- REFERENCE_ONLY 只保存关系；VENDOR_INTO_SKILL 还保存 Skill 根内目标路径和建立关系时的来源 Hash。
CREATE TABLE IF NOT EXISTS recognized_asset_dependency (
    asset_id TEXT NOT NULL,
    source_relative_path TEXT NOT NULL,
    source_kind TEXT NOT NULL DEFAULT 'FILE',
    role TEXT NOT NULL,
    inclusion_mode TEXT NOT NULL,
    target_relative_path TEXT,
    source_hash TEXT NOT NULL,
    PRIMARY KEY (asset_id, source_relative_path),
    FOREIGN KEY (asset_id) REFERENCES recognized_asset(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_recognized_asset_dependency_source
ON recognized_asset_dependency(source_relative_path);

-- 一个识别资产可以声明多个目标工具，不通过逗号字符串表达集合。
CREATE TABLE IF NOT EXISTS recognized_asset_tool (
    asset_id TEXT NOT NULL,
    tool TEXT NOT NULL,
    PRIMARY KEY (asset_id, tool),
    FOREIGN KEY (asset_id) REFERENCES recognized_asset(id) ON DELETE CASCADE
);

-- 证据和警告分表保存，正文只允许项目内相对路径或面向用户的安全摘要。
CREATE TABLE IF NOT EXISTS recognized_asset_note (
    asset_id TEXT NOT NULL,
    note_type TEXT NOT NULL,
    note_order INTEGER NOT NULL,
    content TEXT NOT NULL,
    PRIMARY KEY (asset_id, note_type, note_order),
    FOREIGN KEY (asset_id) REFERENCES recognized_asset(id) ON DELETE CASCADE
);

-- 源码直读授权精确绑定项目、规范化根路径和 CLI，不能由 CLI 登录状态替代。
CREATE TABLE IF NOT EXISTS project_ai_access_policy (
    project_id TEXT NOT NULL,
    normalized_root_path TEXT NOT NULL,
    cli_tool TEXT NOT NULL,
    access_mode TEXT NOT NULL,
    confirmed_at TEXT NOT NULL,
    PRIMARY KEY (project_id, normalized_root_path, cli_tool),
    FOREIGN KEY (project_id) REFERENCES project(id) ON DELETE CASCADE
);

-- project_ai_asset_decision：项目级人工确认/忽略/撤销事实；不保存源码正文或绝对路径。
-- identity_key 由资产代表相对路径生成，不能使用识别批次 UUID，否则下一轮扫描将无法命中人工决定。
CREATE TABLE IF NOT EXISTS project_ai_asset_decision (
    project_id TEXT NOT NULL,
    identity_key TEXT NOT NULL,
    relative_path TEXT NOT NULL,
    decision_state TEXT NOT NULL,
    asset_kind TEXT NOT NULL,
    source_run_id TEXT NOT NULL,
    source_asset_id TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (project_id, identity_key),
    FOREIGN KEY (project_id) REFERENCES project(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_project_ai_asset_decision_state
    ON project_ai_asset_decision(project_id, decision_state, updated_at DESC);


-- 来源：V2__user_skill_sync_audit.sql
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


-- 来源：V3__user_mcp_sync_audit.sql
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


-- 来源：V4__user_rule_sync_audit.sql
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
