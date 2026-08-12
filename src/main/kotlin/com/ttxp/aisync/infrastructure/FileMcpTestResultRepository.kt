package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.ttxp.aisync.application.McpPreviewCliTestStatus
import com.ttxp.aisync.application.McpPreviewServerProbeStatus
import com.ttxp.aisync.application.McpTestResultRecord
import com.ttxp.aisync.application.McpTestResultRepository
import com.ttxp.aisync.application.McpToolValidationStatus
import com.ttxp.aisync.domain.ToolType
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.UUID

/**
 * 使用应用数据根中的原子 JSON 文件保存 MCP 测试安全摘要。
 *
 * 文件不是中央制品、普通日志或部署证据，只保存每个 artifactId + tool 的最近一条本机结果。读写均
 * 施加数量和字符串上限，损坏文件会明确失败而不是静默把旧结果解释为通过。写入先生成同目录 staging，
 * 再执行严格 ATOMIC_MOVE；不支持原子替换时保留旧文件并报告失败。
 *
 * @property resultsFile 结果文件；测试传入临时目录，生产默认使用 [AppPaths.mcpTestResultsFile]。
 * @property objectMapper Jackson 2.x Tree Model；不依赖 Kotlin 反射序列化。
 */
class FileMcpTestResultRepository(
    private val resultsFile: Path = AppPaths.mcpTestResultsFile(),
    private val objectMapper: ObjectMapper = ObjectMapper(),
) : McpTestResultRepository {
    /**
     * 读取全部最近结果。
     *
     * 文件不存在时返回空列表。符号链接、超大文件、未知 Schema 或非法字段均抛出
     * [IllegalStateException]，由主页面隔离为测试历史加载提示，不影响中央 MCP 列表。
     */
    @Synchronized
    override fun loadAll(): List<McpTestResultRecord> = readAll()

    /**
     * 原子替换同一中央制品、同一目标工具的最近结果。
     *
     * 方法在仓储实例内串行化完整 read-modify-write，防止用户快速切换工具并行测试时后完成的写入
     * 覆盖另一个工具刚保存的记录。不同进程同时写入不在支持范围内，桌面应用只允许单用户实例。
     */
    @Synchronized
    override fun upsert(record: McpTestResultRecord) {
        validateRecord(record)
        val updated = readAll()
            .filterNot { existing -> existing.artifactId == record.artifactId && existing.tool == record.tool }
            .plus(record)
            .sortedWith(compareBy(McpTestResultRecord::artifactId, { it.tool.name }))
        require(updated.size <= MAX_RECORDS) { "MCP 测试结果数量超过安全上限" }
        writeAll(updated)
    }

    /** 读取并校验整个文档；任何一条非法都拒绝加载，避免展示部分可信、部分损坏的混合结果。 */
    private fun readAll(): List<McpTestResultRecord> {
        val normalized = resultsFile.toAbsolutePath().normalize()
        if (!Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)) return emptyList()
        require(!Files.isSymbolicLink(normalized)) { "MCP 测试结果文件不能是符号链接" }
        val size = Files.size(normalized)
        require(size in 1..MAX_FILE_BYTES) { "MCP 测试结果文件大小无效" }
        val root = runCatching {
            Files.newInputStream(normalized).use(objectMapper::readTree)
        }.getOrElse { error ->
            throw IllegalStateException("MCP 测试结果文件无法解析", error)
        }
        require(root?.isObject == true) { "MCP 测试结果根节点必须是对象" }
        require(root.path(FIELD_SCHEMA_VERSION).asInt(-1) == SCHEMA_VERSION) {
            "MCP 测试结果 Schema 版本不受支持"
        }
        val results = root.path(FIELD_RESULTS)
        require(results.isArray) { "MCP 测试结果列表缺失" }
        require(results.size() <= MAX_RECORDS) { "MCP 测试结果数量超过安全上限" }
        return results.map(::decodeRecord).also { records ->
            require(records.distinctBy { it.artifactId to it.tool }.size == records.size) {
                "MCP 测试结果存在重复的制品与工具"
            }
        }
    }

    /** 把经过校验的结果写入 staging 后严格原子替换，失败时删除 staging 并保留旧文件。 */
    private fun writeAll(records: List<McpTestResultRecord>) {
        val normalized = resultsFile.toAbsolutePath().normalize()
        val parent = normalized.parent ?: error("MCP 测试结果文件缺少父目录")
        Files.createDirectories(parent)
        require(!Files.isSymbolicLink(parent)) { "MCP 测试结果目录不能是符号链接" }
        val staging = parent.resolve(".${normalized.fileName}.staging-${UUID.randomUUID()}")
        try {
            val root = objectMapper.createObjectNode()
            root.put(FIELD_SCHEMA_VERSION, SCHEMA_VERSION)
            val array = objectMapper.createArrayNode()
            records.forEach { array.add(encodeRecord(it)) }
            root.set<ArrayNode>(FIELD_RESULTS, array)
            val bytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root)
            require(bytes.size <= MAX_FILE_BYTES) { "MCP 测试结果文件超过安全上限" }
            Files.newOutputStream(staging).use { output -> output.write(bytes) }
            try {
                Files.move(
                    staging,
                    normalized,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (unsupported: AtomicMoveNotSupportedException) {
                throw IllegalStateException("MCP 测试结果目录不支持原子写入：$parent", unsupported)
            }
        } finally {
            Files.deleteIfExists(staging)
        }
    }

    /** 将一条记录编码为不含诊断原文和认证值的稳定 JSON 对象。 */
    private fun encodeRecord(record: McpTestResultRecord): JsonNode = objectMapper.createObjectNode().apply {
        put(FIELD_ARTIFACT_ID, record.artifactId)
        put(FIELD_REVISION_ID, record.revisionId)
        put(FIELD_CATALOG_REVISION, record.catalogRevision)
        put(FIELD_TOOL, record.tool.name)
        put(FIELD_TESTED_AT, record.testedAt.toString())
        put(FIELD_STATUS, record.status.name)
        record.cliValidationStatus?.let { put(FIELD_CLI_STATUS, it.name) }
        record.cliValidationMessage?.let { put(FIELD_CLI_MESSAGE, it) }
        record.protocolProbeStatus?.let { put(FIELD_PROTOCOL_STATUS, it.name) }
        record.protocolProbeMessage?.let { put(FIELD_PROTOCOL_MESSAGE, it) }
        val names = putArray(FIELD_TOOL_NAMES)
        record.toolNames.forEach(names::add)
        record.toolsCapabilityDeclared?.let { put(FIELD_TOOLS_DECLARED, it) }
        put(FIELD_TOOL_LIST_TRUNCATED, record.toolListTruncated)
    }

    /** 从 JSON 恢复并再次执行完整边界校验，枚举未知值不会降级成成功。 */
    private fun decodeRecord(node: JsonNode): McpTestResultRecord {
        require(node.isObject) { "MCP 测试结果条目必须是对象" }
        val toolNamesNode = node.path(FIELD_TOOL_NAMES)
        require(toolNamesNode.isArray) { "MCP 测试结果缺少工具列表" }
        val record = McpTestResultRecord(
            artifactId = node.requiredText(FIELD_ARTIFACT_ID),
            revisionId = node.requiredText(FIELD_REVISION_ID),
            catalogRevision = node.path(FIELD_CATALOG_REVISION).asLong(-1L),
            tool = enumValue<ToolType>(node.requiredText(FIELD_TOOL), FIELD_TOOL),
            testedAt = runCatching { Instant.parse(node.requiredText(FIELD_TESTED_AT)) }
                .getOrElse { throw IllegalArgumentException("MCP 测试时间无效", it) },
            status = enumValue<McpPreviewCliTestStatus>(node.requiredText(FIELD_STATUS), FIELD_STATUS),
            cliValidationStatus = node.optionalText(FIELD_CLI_STATUS)
                ?.let { enumValue<McpToolValidationStatus>(it, FIELD_CLI_STATUS) },
            cliValidationMessage = node.optionalText(FIELD_CLI_MESSAGE),
            protocolProbeStatus = node.optionalText(FIELD_PROTOCOL_STATUS)
                ?.let { enumValue<McpPreviewServerProbeStatus>(it, FIELD_PROTOCOL_STATUS) },
            protocolProbeMessage = node.optionalText(FIELD_PROTOCOL_MESSAGE),
            toolNames = toolNamesNode.map { it.asText("") },
            toolsCapabilityDeclared = node.optionalBoolean(FIELD_TOOLS_DECLARED),
            toolListTruncated = node.path(FIELD_TOOL_LIST_TRUNCATED).asBoolean(false),
        )
        validateRecord(record)
        return record
    }

    /** 校验所有可展示字段，限制损坏或手工篡改文件占用 UI 与内存。 */
    private fun validateRecord(record: McpTestResultRecord) {
        require(record.artifactId.isSafeText(MAX_ID_LENGTH)) { "MCP 测试结果 artifactId 无效" }
        require(record.revisionId.isSafeText(MAX_ID_LENGTH)) { "MCP 测试结果 revisionId 无效" }
        require(record.catalogRevision > 0L) { "MCP 测试结果 Revision 序号无效" }
        require(record.cliValidationMessage.isSafeOptionalText(MAX_MESSAGE_LENGTH)) {
            "MCP CLI 测试说明无效"
        }
        require(record.protocolProbeMessage.isSafeOptionalText(MAX_MESSAGE_LENGTH)) {
            "MCP 协议测试说明无效"
        }
        require(record.toolNames.size <= MAX_TOOL_NAMES) { "MCP 工具名数量超过安全上限" }
        require(record.toolNames.distinct().size == record.toolNames.size) { "MCP 工具名存在重复" }
        require(record.toolNames.all { it.isSafeText(MAX_TOOL_NAME_LENGTH) }) { "MCP 工具名无效" }
    }

    /** 必填文本只接受真实文本节点，禁止把对象或数组通过 asText 静默转换为空字符串。 */
    private fun JsonNode.requiredText(field: String): String {
        val value = get(field)
        require(value?.isTextual == true) { "MCP 测试结果字段 $field 缺失或类型无效" }
        return value.asText()
    }

    /** 可选文本字段缺失时为空；存在时必须是文本。 */
    private fun JsonNode.optionalText(field: String): String? {
        val value = get(field) ?: return null
        require(value.isTextual) { "MCP 测试结果字段 $field 类型无效" }
        return value.asText()
    }

    /** 可选布尔字段缺失时为空；存在时必须是 JSON Boolean。 */
    private fun JsonNode.optionalBoolean(field: String): Boolean? {
        val value = get(field) ?: return null
        require(value.isBoolean) { "MCP 测试结果字段 $field 类型无效" }
        return value.asBoolean()
    }

    /** 按稳定枚举名解析，未知值明确失败，不能映射成任意默认状态。 */
    private inline fun <reified T : Enum<T>> enumValue(value: String, field: String): T =
        enumValues<T>().firstOrNull { it.name == value }
            ?: throw IllegalArgumentException("MCP 测试结果字段 $field 的枚举值无效")

    /** 安全文本不得为空、包含控制字符或超过字段上限。 */
    private fun String.isSafeText(maxLength: Int): Boolean =
        isNotBlank() && length <= maxLength && none(Char::isISOControl)

    /** 可选说明允许换行，但拒绝 NUL 和除换行、制表符外的控制字符。 */
    private fun String?.isSafeOptionalText(maxLength: Int): Boolean =
        this == null || (
            length <= maxLength &&
                none { character -> character == '\u0000' || (character.isISOControl() && character !in "\r\n\t") }
            )

    private companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_FILE_BYTES = 2L * 1024L * 1024L
        const val MAX_RECORDS = 3_000
        const val MAX_ID_LENGTH = 256
        const val MAX_MESSAGE_LENGTH = 4_096
        const val MAX_TOOL_NAMES = 200
        const val MAX_TOOL_NAME_LENGTH = 128

        const val FIELD_SCHEMA_VERSION = "schemaVersion"
        const val FIELD_RESULTS = "results"
        const val FIELD_ARTIFACT_ID = "artifactId"
        const val FIELD_REVISION_ID = "revisionId"
        const val FIELD_CATALOG_REVISION = "catalogRevision"
        const val FIELD_TOOL = "tool"
        const val FIELD_TESTED_AT = "testedAt"
        const val FIELD_STATUS = "status"
        const val FIELD_CLI_STATUS = "cliValidationStatus"
        const val FIELD_CLI_MESSAGE = "cliValidationMessage"
        const val FIELD_PROTOCOL_STATUS = "protocolProbeStatus"
        const val FIELD_PROTOCOL_MESSAGE = "protocolProbeMessage"
        const val FIELD_TOOL_NAMES = "toolNames"
        const val FIELD_TOOLS_DECLARED = "toolsCapabilityDeclared"
        const val FIELD_TOOL_LIST_TRUNCATED = "toolListTruncated"
    }
}
