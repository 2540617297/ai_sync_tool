package com.ttxp.aisync.domain

/**
 * 更新同名中央 Skill 前由用户显式确认的一次性授权。
 *
 * 授权同时绑定中央制品、确认时的中央工作目录 Hash 与待导入目录 Hash。应用服务在真正复制历史
 * Revision 和替换工作目录前会重新计算两侧内容；任一值漂移时，本授权立即失效，调用方必须重新
 * 生成 Diff 并再次取得用户确认。该对象不持久化，也不能用于项目同步覆盖授权。
 *
 * @property artifactId 被更新的中央 Skill 稳定 ID。
 * @property expectedCentralHash 用户查看 Diff 时中央工作目录的完整 SHA-256；目录不存在时为 `null`。
 * @property incomingHash 用户查看 Diff 时待导入 Skill 的完整 SHA-256。
 */
data class SkillCentralImportApproval(
    val artifactId: String,
    val expectedCentralHash: String?,
    val incomingHash: String,
)

/**
 * 同名中央 Skill 更新确认页所需的只读证据。
 *
 * @property artifact 当前数据库中的中央 Skill；只用于展示身份与 ACTIVE Revision。
 * @property incomingName 按 `SKILL.md` 名称策略重新解析后的待导入名称。
 * @property incomingLocation 用户选择、扫描或仓库定位得到的来源说明，仅用于界面展示，不作为可信路径。
 * @property incomingHash 确认时待导入目录的完整 SHA-256。
 * @property centralHash 确认时中央工作目录的完整 SHA-256；目录不存在时为 `null`。
 * @property files 从待导入版本到中央现有版本的文件级和逐行 Diff；只读且不包含延迟文件访问。
 */
data class SkillCentralImportConflict(
    val artifact: CentralArtifact,
    val incomingName: String,
    val incomingLocation: String,
    val incomingHash: String,
    val centralHash: String?,
    val files: List<SkillVariantFileDiff>,
) {
    /** 生成只在当前 Diff 证据仍成立时有效的一次性导入授权。 */
    fun approval(): SkillCentralImportApproval = SkillCentralImportApproval(
        artifactId = artifact.id,
        expectedCentralHash = centralHash,
        incomingHash = incomingHash,
    )
}

/**
 * 表示同名中央 Skill 内容将被改变、但调用方尚未携带精确用户确认。
 *
 * 这是预期的交互分支而非写盘失败：抛出前没有创建 Revision、替换中央目录或修改 SQLite。UI 应展示
 * [conflict] 中的 Diff，并仅在用户明确确认后携带 [SkillCentralImportConflict.approval] 重试原请求。
 */
class SkillCentralImportConfirmationRequired(
    val conflict: SkillCentralImportConflict,
) : IllegalStateException("中央制品库已存在内容不同的 Skill ${conflict.artifact.name}，请查看 Diff 并确认后再导入。")
