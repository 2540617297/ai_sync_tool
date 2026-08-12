package com.ttxp.aisync.infrastructure.database

import com.ttxp.aisync.domain.ProjectAiAccessPolicy
import com.ttxp.aisync.domain.ProjectAiAssetDecision
import com.ttxp.aisync.domain.RecognitionDraft
import com.ttxp.aisync.domain.RecognizedAssetKind

/**
 * AI 识别草稿、用户确认结果和项目源码授权的持久化边界。
 *
 * 实现只能保存结构化结果与运行元数据；CLI stdout/stderr 原始正文不属于本接口，避免调用方误把
 * 可能包含源码或绝对路径的内容写入 SQLite。
 */
interface AiRecognitionRepository {
    /** 原子替换一个批次的全部结构化资产、成员和 Skill 外部依赖。 */
    fun saveDraft(draft: RecognitionDraft)

    /**
     * 在同一 SQLite 事务中替换草稿并写入一条项目级人工决策。
     *
     * 用于“移除标签并永久忽略”这类不能容忍草稿和决策只成功一半的操作。
     */
    fun saveDraftWithDecision(draft: RecognitionDraft, decision: ProjectAiAssetDecision)

    /** 返回项目最近更新的草稿或确认结果；从未识别时返回 `null`。 */
    fun findLatestDraft(projectId: String): RecognitionDraft?

    /** 返回项目最近一次正式确认结果；较新的未确认草稿不会遮蔽它，从未确认时返回 `null`。 */
    fun findLatestConfirmedDraft(projectId: String): RecognitionDraft?

    /** 按批次 UUID 读取草稿；不存在时返回 `null`。 */
    fun findDraft(runId: String): RecognitionDraft?

    /** 用户手工修改单个资产类型，并把来源提升为 USER。 */
    fun updateAssetKind(runId: String, assetId: String, kind: RecognizedAssetKind): RecognitionDraft

    /**
     * 单独确认一个资产；同批次仍有未确认资产时批次继续保持待确认，全部确认后才进入 CONFIRMED。
     */
    fun confirmAsset(runId: String, assetId: String, decision: ProjectAiAssetDecision): RecognitionDraft

    /**
     * 撤销一个已确认资产，并在同一事务写入 REVOKED 决策。
     *
     * 只修改应用数据库中的确认事实，不删除项目文件、中央制品、订阅或同步历史。
     */
    fun revokeAsset(runId: String, assetId: String, decision: ProjectAiAssetDecision): RecognitionDraft

    /** 兼容批量确认入口：把合法草稿中的全部资产一次性转换为正式确认结果。 */
    fun confirmDraft(runId: String, decisions: List<ProjectAiAssetDecision>): RecognitionDraft

    /** 返回项目当前全部长期人工决策；每个 identityKey 只有最后一条状态。 */
    fun findAssetDecisions(projectId: String): List<ProjectAiAssetDecision>

    /**
     * 删除项目下指定身份的一条人工决策。
     *
     * 用于用户从“手动操作项”恢复误移除路径；只删除应用决策，不修改项目文件或历史识别草稿。
     * 返回 `true` 表示确实删除了一条记录，`false` 表示记录已不存在。
     */
    fun deleteAssetDecision(projectId: String, identityKey: String): Boolean

    /**
     * 删除项目下全部会抑制后续识别的人工决策。
     *
     * 仅清理 `IGNORED / REVOKED`，保留 `CONFIRMED` 正式确认事实，避免“恢复默认”意外撤销已经
     * 生效的项目资产。返回实际删除的记录数。
     */
    fun deleteSuppressingAssetDecisions(projectId: String): Int

    /** 保存项目根与 CLI 精确组合的访问授权。 */
    fun saveAccessPolicy(policy: ProjectAiAccessPolicy)

    /** 读取精确授权；根路径或 CLI 变化时自然返回空。 */
    fun findAccessPolicy(projectId: String, normalizedRootPath: String, cliTool: com.ttxp.aisync.domain.ToolType): ProjectAiAccessPolicy?
}
