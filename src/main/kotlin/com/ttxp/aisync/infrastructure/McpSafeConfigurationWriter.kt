package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.McpConfigValue
import com.ttxp.aisync.domain.McpRawValue
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.McpTransport
import com.ttxp.aisync.domain.ToolType
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * Codex、Cursor 与 Claude Code 项目级 MCP 配置的安全局部写入器。
 *
 * 写入协议固定为：路径与整文件 Hash 复核 → 读取并合并单个 Server → 持久化旧文件备份 →
 * 同目录 staging 语法/语义校验 → 两次原子重命名安装 → 重新解析验证。任何失败都会尝试恢复旧文件。
 * JSON 工具只替换 `mcpServers.<name>`，TOML 工具只替换对应 Server table；均不删除其它 Server
 * 或顶层未知字段。SecretRef 始终写为目标工具支持的环境变量占位符，不在此层解析明文。
 */
class McpSafeConfigurationWriter(
    private val parser: McpConfigurationParser = McpConfigurationParser(),
    private val codec: McpCanonicalCodec = McpCanonicalCodec(),
    private val fileHasher: FileHasher = FileHasher(),
    private val safeFiles: SafeDirectoryOperations = SafeDirectoryOperations(),
    private val mover: AtomicPathMover = NioAtomicPathMover,
    private val backupRoot: Path = AppPaths.backupsDirectory(),
    private val objectMapper: ObjectMapper = ObjectMapper(),
    private val faultInjector: McpWriteFaultInjector = McpWriteFaultInjector.NONE,
) {
    /**
     * 使用与真实删除完全相同的解析、双 Hash 校验和渲染逻辑生成目标文件 Diff 输入。
     *
     * 本方法只读取目标文件并在内存中渲染“删除后”字节，不创建备份、staging 或 rollback，也不修改
     * 任何文件。返回的是整个共享配置文件的前后文本，调用方可明确展示目标 Server 被删除、其它
     * Server 和顶层配置被保留；环境变量引用仍是文件中的占位符，不解析实际环境变量值。
     *
     * @param request 与真实删除相同的受信路径和双 Hash 请求。
     * @return 删除前、删除后的完整 UTF-8 目标文件文本。
     * @throws StaleMcpConfigurationException 文件或 Server 在计划期间变化时抛出。
     * @throws IllegalArgumentException 路径、文件或 Codex inline table 不满足安全写入约束时抛出。
     */
    fun previewRemoval(request: McpConfigurationRemovalRequest): McpConfigurationRemovalPreview {
        val validated = validateRemovalRequest(request)
        val afterBytes = renderRemoval(validated.target, request.tool, request.serverName, validated.document)
        return McpConfigurationRemovalPreview(
            beforeContent = Files.readString(validated.target, StandardCharsets.UTF_8),
            afterContent = String(afterBytes, StandardCharsets.UTF_8),
        )
    }

    /**
     * 从共享配置中安全移除一个明确存在的 MCP Server。
     *
     * 删除沿用更新协议的双 Hash 并发保护、持久化备份、同目录 staging、严格原子切换和失败回滚；
     * 只删除目标 Server，保留其它 Server、顶层设置和未知字段。即使删除后 `mcpServers` 为空，也
     * 保留共享配置文件，避免把“删除一个 Server”扩大成删除宿主配置入口。
     *
     * @param request 包含受信根目录、标准目标路径、工具、Server 名和预览 Hash。
     * @return 写后文件 Hash 与持久化备份位置；目标 Server 不存在或现场变化时不会写入。
     * @throws StaleMcpConfigurationException 文件或目标 Server 在预览后变化时抛出。
     * @throws IllegalArgumentException 路径越界、目标不是普通文件或 Codex 使用不支持的 inline table 时抛出。
     * @throws IllegalStateException 原子安装或自动回滚失败时抛出。
     */
    fun remove(request: McpConfigurationRemovalRequest): McpConfigurationRemovalResult {
        val validated = validateRemovalRequest(request)
        val root = validated.root
        val target = validated.target
        val actualFileHash = validated.actualFileHash
        val document = validated.document

        val operationId = UUID.randomUUID().toString()
        val extension = if (request.tool == ToolType.CODEX) ".toml" else ".json"
        val backupDirectory = request.backupBatchId?.let { batchId ->
            SyncBackupLayout.operationDirectory(
                backupRoot = backupRoot,
                batchId = batchId,
                jobId = requireNotNull(request.backupJobId) { "MCP 移除统一备份缺少作业 ID" },
                projectName = requireNotNull(request.backupProjectName) { "MCP 移除统一备份缺少作用域名称" },
                artifactType = ArtifactType.MCP,
                artifactName = request.serverName,
                operationId = requireNotNull(request.backupOperationId) { "MCP 移除统一备份缺少操作 ID" },
            )
        } ?: backupRoot.resolve("mcp-removals").resolve(operationId)
        val backup = backupDirectory.resolve("before$extension")
        val staging = target.resolveSibling(".${target.fileName}.ai-sync-remove-staging-$operationId")
        val rollback = target.resolveSibling(".${target.fileName}.ai-sync-remove-rollback-$operationId")
        var oldMoved = false
        var newInstalled = false
        try {
            Files.createDirectories(backupDirectory)
            safeFiles.copyTree(target, backup)
            require(fileHasher.hash(backup) == actualFileHash) { "MCP 移除备份 Hash 校验失败" }
            require(!Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) { "MCP 移除 staging 已存在：$staging" }
            require(!Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) { "MCP 移除 rollback 已存在：$rollback" }

            val bytes = renderRemoval(target, request.tool, request.serverName, document)
            Files.write(staging, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            validateServerRemoved(request.tool, staging, request.serverName)
            val installedFileHash = fileHasher.hash(staging)

            mover.move(target, rollback)
            oldMoved = true
            mover.move(staging, target)
            newInstalled = true
            faultInjector.afterInstall(target)
            validateServerRemoved(request.tool, target, request.serverName)
            require(fileHasher.hash(target) == installedFileHash) { "MCP 移除写后文件 Hash 不一致" }
            safeFiles.deleteCreatedPath(rollback, root)
            return McpConfigurationRemovalResult(
                targetPath = target,
                backupPath = backup,
                previousFileHash = actualFileHash,
                installedFileHash = installedFileHash,
            )
        } catch (removeError: Exception) {
            val rollbackError = runCatching {
                rollbackAfterFailure(root, target, staging, rollback, true, oldMoved, newInstalled, actualFileHash)
            }.exceptionOrNull()
            // 只有复制和 Hash 校验均完成后才暴露备份路径；空目录或半成品不能进入操作日志误导用户。
            val verifiedBackup = backup
                .takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                ?.takeIf { candidate -> runCatching { fileHasher.hash(candidate) == actualFileHash }.getOrDefault(false) }
            if (rollbackError != null) {
                removeError.addSuppressed(rollbackError)
                throw McpConfigurationRemovalFailedException(
                    "MCP 移除失败且自动回滚未完成，已保留持久化备份：$backup",
                    verifiedBackup,
                    removeError,
                )
            }
            throw McpConfigurationRemovalFailedException(
                removeError.message ?: "MCP 移除失败，目标已自动恢复。",
                verifiedBackup,
                removeError,
            )
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
            safeFiles.deleteEmptyParents(target.parent, root)
        }
    }

    /**
     * 统一预览与执行的路径、整文件 Hash、Server 存在性和 Server Hash 校验。
     *
     * 调用返回后目标仍可能被外部修改，因此真实执行必须再次调用本方法；预览结果不能替代执行时复核。
     */
    private fun validateRemovalRequest(request: McpConfigurationRemovalRequest): ValidatedMcpRemoval {
        val backupIdentity = listOf(
            request.backupBatchId,
            request.backupJobId,
            request.backupOperationId,
            request.backupProjectName,
        )
        require(backupIdentity.all { it == null } || backupIdentity.all { !it.isNullOrBlank() }) {
            "MCP 移除统一备份身份必须同时提供或同时为空"
        }
        val root = request.rootPath.toAbsolutePath().normalize()
        val target = request.targetPath.toAbsolutePath().normalize()
        safeFiles.validateTarget(root, target)
        require(request.serverName.isNotBlank()) { "待移除 MCP Server 名不能为空" }
        require(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) { "MCP 目标不是普通文件：$target" }
        val actualFileHash = fileHasher.hash(target)
        if (actualFileHash != request.expectedFileHash) {
            throw StaleMcpConfigurationException("MCP 共享配置文件在确认后已变化，请重新操作。")
        }
        val document = parser.parse(request.tool, target).document
        val currentServer = document.servers.firstOrNull { it.name == request.serverName }
            ?: throw StaleMcpConfigurationException("待移除 MCP Server 已不存在，请刷新后重试。")
        val actualServerHash = codec.encode(currentServer).contentHash
        if (actualServerHash != request.expectedServerHash) {
            throw StaleMcpConfigurationException("待移除 MCP Server 在确认后已变化，请重新操作。")
        }
        return ValidatedMcpRemoval(root, target, actualFileHash, document)
    }

    /** 使用目标工具原有局部删除渲染器生成完整共享文件；预览和执行必须调用同一入口。 */
    private fun renderRemoval(
        target: Path,
        tool: ToolType,
        serverName: String,
        document: com.ttxp.aisync.domain.McpConfigurationDocument,
    ): ByteArray = when (tool) {
        ToolType.CURSOR, ToolType.CLAUDE -> renderJsonRemoval(target, tool, serverName)
        ToolType.CODEX -> renderCodexRemoval(target, serverName, document)
    }

    /** 已完成只读安全校验的删除输入；只在一次方法调用期间使用，不跨线程缓存现场状态。 */
    private data class ValidatedMcpRemoval(
        val root: Path,
        val target: Path,
        val actualFileHash: String,
        val document: com.ttxp.aisync.domain.McpConfigurationDocument,
    )

    /**
     * 将一个中央 Server 合并到目标共享配置文件。
     *
     * @param request 包含项目边界、预览 Hash、目标工具和中央 Server 的不可变请求。
     * @return 写后整文件 Hash、Server Hash和持久化备份位置；新建文件时备份为空。
     * @throws StaleMcpConfigurationException 整文件或同名 Server 在预览后发生变化时抛出，且不会写文件。
     * @throws IllegalArgumentException 路径、工具或 Server 结构不安全时抛出。
     * @throws IllegalStateException 写入、解析、验证或回滚失败时抛出；异常消息不包含配置正文或密钥值。
     * 方法不是线程安全入口，同一个目标文件不得并发调用。
     */
    fun update(
        request: McpConfigurationWriteRequest,
        observer: McpWriteStageObserver = McpWriteStageObserver.NONE,
    ): McpConfigurationWriteResult {
        require(request.server.transport != McpTransport.UNKNOWN) { "未知 MCP transport 禁止写入" }
        val compatibilityIssues = McpTargetCompatibilityPolicy.issues(request.tool, request.server)
        require(compatibilityIssues.isEmpty()) { compatibilityIssues.joinToString("；") }
        val projectRoot = request.projectRoot.toAbsolutePath().normalize()
        val target = request.targetPath.toAbsolutePath().normalize()
        safeFiles.validateTarget(projectRoot, target)

        val existed = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        if (existed) require(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) { "MCP 目标不是普通文件：$target" }
        val actualFileHash = if (existed) fileHasher.hash(target) else null
        if (actualFileHash != request.expectedFileHash) {
            throw StaleMcpConfigurationException("MCP 共享配置文件在预览后已变化，请重新生成计划。")
        }

        val currentDocument = if (existed) parser.parse(request.tool, target).document else null
        val currentServer = currentDocument?.servers?.firstOrNull { it.name == request.server.name }
        val actualServerHash = currentServer?.let { codec.encode(it).contentHash }
        if (actualServerHash != request.expectedServerHash) {
            throw StaleMcpConfigurationException("MCP Server 在预览后已变化，请重新生成计划。")
        }

        val operationId = UUID.randomUUID().toString()
        val extension = if (request.tool == ToolType.CODEX) ".toml" else ".json"
        val backupDirectory = request.backupBatchId?.let { batchId ->
            SyncBackupLayout.operationDirectory(
                backupRoot = backupRoot,
                batchId = batchId,
                jobId = requireNotNull(request.backupJobId) { "MCP 统一备份缺少作业 ID" },
                projectName = request.backupProjectName ?: projectRoot.fileName?.toString().orEmpty(),
                artifactType = ArtifactType.MCP,
                artifactName = request.server.name,
                operationId = requireNotNull(request.backupOperationId) { "MCP 统一备份缺少操作 ID" },
            )
        } ?: backupRoot.resolve("mcp").resolve(operationId)
        val backup = if (existed) backupDirectory.resolve("before$extension") else null
        val staging = target.resolveSibling(".${target.fileName}.ai-sync-staging-$operationId")
        val rollback = if (existed) target.resolveSibling(".${target.fileName}.ai-sync-rollback-$operationId") else null
        // 目标已有的未知键不属于当前版本的受管字段，但 M4 明确要求局部更新不得删除它们。
        // 已明确识别的其它宿主专属字段不再属于“未知”：例如 envFile 只能在 Cursor 保留，旧版误写
        // 到 Codex/Claude 时必须随下一次受管更新删除。写后真实 Hash仍允许因其它扩展与中央不同。
        val installedExpectation = expectedInstalledServer(request.tool, request.server).copy(
            unknownFields = mergeUnknownFields(request.tool, currentServer?.unknownFields.orEmpty(), request.server.unknownFields),
        )
        var oldMoved = false
        var newInstalled = false

        try {
            // CREATE 同样建立操作目录；目录为空明确表示执行前没有可备份文件。
            Files.createDirectories(backupDirectory)
            // 路径在创建备份或临时文件前交给观察器持久化；进程随后即使异常退出，启动恢复也知道
            // 本次操作唯一允许触碰的 backup/staging/rollback 位置。
            observer.prepared(McpWriteRecoveryPaths(backup, staging, rollback))
            val bytes = when (request.tool) {
                ToolType.CURSOR, ToolType.CLAUDE -> renderJson(target, request.server, existed, request.tool)
                ToolType.CODEX -> renderCodex(target, request.server, currentDocument, existed)
            }
            backup?.let { path ->
                safeFiles.copyTree(target, path)
                require(fileHasher.hash(path) == actualFileHash) { "MCP 持久化备份 Hash 校验失败" }
            }
            observer.backupVerified()

            require(!Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) { "MCP staging 路径已存在：$staging" }
            rollback?.let { path -> require(!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) { "MCP rollback 路径已存在：$path" } }
            Files.createDirectories(target.parent)
            Files.write(staging, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            validateWrittenServer(request.tool, staging, installedExpectation)
            val stagedFileHash = fileHasher.hash(staging)
            observer.stagingReady(stagedFileHash)

            if (existed) {
                mover.move(target, rollback!!)
                oldMoved = true
                observer.targetMoved()
            }
            mover.move(staging, target)
            newInstalled = true
            observer.newTargetInstalled(stagedFileHash)
            faultInjector.afterInstall(target)
            val installedServerHash = validateWrittenServer(request.tool, target, installedExpectation)
            val installedFileHash = fileHasher.hash(target)
            val result = McpConfigurationWriteResult(
                targetPath = target,
                backupPath = backup,
                previousFileHash = actualFileHash,
                installedFileHash = installedFileHash,
                installedServerHash = installedServerHash,
            )
            observer.verified(result)

            rollback?.takeIf { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
                ?.let { safeFiles.deleteCreatedPath(it, projectRoot) }
            return result
        } catch (writeError: Exception) {
            val rollbackError = runCatching {
                rollbackAfterFailure(projectRoot, target, staging, rollback, existed, oldMoved, newInstalled, actualFileHash)
            }.exceptionOrNull()
            if (rollbackError != null) {
                writeError.addSuppressed(rollbackError)
                throw IllegalStateException("MCP 配置写入失败且自动回滚未完成，已保留持久化备份：$backup", writeError)
            }
            // update 未返回时上层还没有 AppliedMcpWrite，必须由 writer 明确告诉日志观察器内部
            // 补偿已经完成，否则记录可能永久停留在 NEW_TARGET_INSTALLED。
            runCatching { observer.rollbackCompleted() }.onFailure(writeError::addSuppressed)
            throw writeError
        } finally {
            // staging 在安装成功后已经被移动；失败时这里兜底清理由本次操作创建的残留文件。
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
            safeFiles.deleteEmptyParents(target.parent, projectRoot)
        }
    }

    /**
     * 使用 [update] 产生的持久化备份补偿恢复一条已经成功安装的配置。
     *
     * @param projectRoot 目标所属已登记项目根目录。
     * @param result 本写入器返回的安装结果。
     * @throws StaleMcpConfigurationException 目标在安装成功后又被外部修改时拒绝覆盖现场。
     * @throws IllegalStateException 备份丢失、原子移动或恢复 Hash 校验失败时抛出。
     * 此方法用于项目级多 Server 执行后续步骤失败时倒序回滚，不删除持久化备份。
     */
    fun restore(projectRoot: Path, result: McpConfigurationWriteResult) {
        val root = projectRoot.toAbsolutePath().normalize()
        val target = result.targetPath.toAbsolutePath().normalize()
        safeFiles.validateTarget(root, target)
        val currentHash = if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) fileHasher.hash(target) else null
        if (currentHash != result.installedFileHash) {
            throw StaleMcpConfigurationException("MCP 配置在安装成功后又被修改，拒绝自动覆盖恢复现场。")
        }

        if (result.backupPath == null) {
            safeFiles.deleteCreatedPath(target, root)
            safeFiles.deleteEmptyParents(target.parent, root)
            return
        }
        val backup = result.backupPath.toAbsolutePath().normalize()
        require(Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) { "MCP 持久化备份不存在：$backup" }
        require(fileHasher.hash(backup) == result.previousFileHash) { "MCP 持久化备份 Hash 已变化" }

        val restoreId = UUID.randomUUID().toString()
        val staging = target.resolveSibling(".${target.fileName}.ai-sync-restore-$restoreId")
        val failedVersion = target.resolveSibling(".${target.fileName}.ai-sync-failed-$restoreId")
        safeFiles.copyTree(backup, staging)
        try {
            mover.move(target, failedVersion)
            mover.move(staging, target)
            require(fileHasher.hash(target) == result.previousFileHash) { "MCP 补偿恢复后旧文件 Hash 不一致" }
            safeFiles.deleteCreatedPath(failedVersion, root)
        } catch (error: Exception) {
            // 若新目标尚未装回且失败版本仍存在，优先把刚才移出的当前版本恢复到原路径，
            // 防止补偿动作自身把目标留空；调用方仍会收到原始异常并保留备份。
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS) && Files.exists(failedVersion, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { mover.move(failedVersion, target) }.onFailure(error::addSuppressed)
            }
            throw error
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
        }
    }

    /**
     * 读取 Cursor/Claude 原始 JSON Tree，只替换目标 `mcpServers.<name>` 节点。
     *
     * 目标文件已存在但内容为空或仅空白时，与 [McpConfigurationParser] 保持一致：按“尚未声明任何
     * Server 的空对象根”渲染，而不是把 Jackson 对空输入返回的 null 误报成“根节点必须是对象”。
     * 这是 Cursor 用户级 `~/.cursor/mcp.json` 常见占位形态；非空但根不是对象的损坏文件仍拒绝写入。
     */
    private fun renderJson(
        target: Path,
        server: McpServerDefinition,
        existed: Boolean,
        tool: ToolType,
    ): ByteArray {
        require(tool == ToolType.CURSOR || tool == ToolType.CLAUDE) { "JSON MCP writer 只支持 Cursor/Claude Code" }
        val root = if (existed) {
            // 先读文本再决定是否 parse：空白占位文件不能走 readTree，否则 null 根会阻断首次 CREATE。
            val raw = Files.readString(target, StandardCharsets.UTF_8)
            if (raw.isBlank()) {
                objectMapper.createObjectNode()
            } else {
                val parsed = objectMapper.readTree(raw)
                require(parsed is ObjectNode) { "${tool.displayName} MCP JSON 根节点必须是对象" }
                parsed
            }
        } else {
            objectMapper.createObjectNode()
        }
        val servers = root.get("mcpServers")?.let { node ->
            require(node is ObjectNode) { "${tool.displayName} MCP JSON 的 mcpServers 必须是对象" }
            node
        } ?: root.putObject("mcpServers")
        val existingServer = servers.get(server.name) as? ObjectNode
        servers.set<ObjectNode>(server.name, renderJsonServer(server, existingServer, tool))
        return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root)
    }

    /** 读取 JSON 共享配置并只删除目标 `mcpServers.<name>` 节点。 */
    private fun renderJsonRemoval(target: Path, tool: ToolType, serverName: String): ByteArray {
        require(tool == ToolType.CURSOR || tool == ToolType.CLAUDE) { "JSON MCP 移除只支持 Cursor/Claude Code" }
        val root = objectMapper.readTree(target.toFile())
        require(root is ObjectNode) { "${tool.displayName} MCP JSON 根节点必须是对象" }
        val servers = root.get("mcpServers")
        require(servers is ObjectNode) { "${tool.displayName} MCP JSON 的 mcpServers 必须是对象" }
        require(servers.remove(serverName) != null) { "待移除 MCP Server 已不存在" }
        return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root)
    }

    /**
     * 构造 JSON Server 节点；先复制原节点并仅移除已建模键，因此目标工具未来新增的未知键仍会保留。
     */
    private fun renderJsonServer(server: McpServerDefinition, existing: ObjectNode?, tool: ToolType): ObjectNode {
        val node = existing?.deepCopy() ?: objectMapper.createObjectNode()
        JSON_MANAGED_KEYS.forEach(node::remove)
        if (tool != ToolType.CURSOR) {
            // envFile 是 Cursor 已知宿主字段，不是 Claude 需要保留的未来扩展；清理旧版误写残留。
            node.remove(CURSOR_ENV_FILE_KEY)
        }
        server.command?.let { node.put("command", it) }
        if (server.arguments.isNotEmpty()) node.set<ArrayNode>("args", objectMapper.valueToTree(server.arguments))
        server.url?.let { node.put("url", it) }
        // Claude 官方项目配置示例显式声明 type；Cursor 保持既有最小输出，避免无意义改写。
        if (tool == ToolType.CLAUDE || server.transport != McpTransport.STDIO) {
            node.put(
                "type",
                when (server.transport) {
                    McpTransport.STDIO -> "stdio"
                    McpTransport.HTTP -> "http"
                    McpTransport.SSE -> "sse"
                    McpTransport.UNKNOWN -> error("前置校验已阻断未知 transport")
                },
            )
        }
        server.workingDirectory?.let { node.put("cwd", it) }
        putJsonConfigMap(node, "env", server.environment, tool)
        if (server.forwardedEnvironmentVariables.isNotEmpty()) {
            node.set<ArrayNode>("envVars", objectMapper.valueToTree(server.forwardedEnvironmentVariables))
        }
        putJsonConfigMap(node, "headers", server.headers, tool)
        server.bearerToken?.let { reference ->
            // Cursor/Claude 项目 JSON 没有 Codex 的 bearer_token_env_var 字段，必须投影为标准
            // Authorization Header。只写目标工具占位符，不在普通项目配置中展开真实 Token。
            val headers = (node.get("headers") as? ObjectNode) ?: node.putObject("headers")
            headers.put("Authorization", "Bearer ${jsonSecretPlaceholder(tool, reference.sourceKey)}")
        }
        if (server.environmentHeaders.isNotEmpty()) {
            node.set<ObjectNode>("envHeaders", objectMapper.valueToTree(server.environmentHeaders))
        }
        /*
         * enabled/required 是 Codex 配置开关，不属于 Cursor/Claude 普通 MCP JSON 的可移植字段。
         * 兼容性策略已经只允许默认语义（enabled=true、required=false）到达这里，因此 JSON 目标
         * 直接省略二者；写后
         * 期望模型也会做相同投影，避免完整 Hash 校验把合法的宿主格式差异误判为写入损坏。
         */
        if (server.enabledTools.isNotEmpty()) node.set<ArrayNode>("enabledTools", objectMapper.valueToTree(server.enabledTools))
        if (server.disabledTools.isNotEmpty()) node.set<ArrayNode>("disabledTools", objectMapper.valueToTree(server.disabledTools))
        server.unknownFields.forEach { (key, value) -> node.set<JsonNode>(key, rawToJson(value, tool)) }
        return node
    }

    /** JSON SecretRef 使用目标工具占位符，不在目标普通文件中展开真实密钥。 */
    private fun putJsonConfigMap(
        target: ObjectNode,
        fieldName: String,
        values: Map<String, McpConfigValue>,
        tool: ToolType,
    ) {
        if (values.isEmpty()) return
        val map = target.putObject(fieldName)
        values.forEach { (key, value) ->
            map.put(
                key,
                when (value) {
                    is McpConfigValue.Literal -> value.value
                    is McpConfigValue.Secret -> jsonSecretPlaceholder(tool, value.reference.sourceKey)
                },
            )
        }
    }

    /** MCP 原始值转 Jackson 节点；未知 Secret 仍只写环境变量占位符。 */
    private fun rawToJson(value: McpRawValue, tool: ToolType): JsonNode = when (value) {
        McpRawValue.NullValue -> objectMapper.nodeFactory.nullNode()
        is McpRawValue.StringValue -> objectMapper.nodeFactory.textNode(value.value)
        is McpRawValue.SecretValue -> objectMapper.nodeFactory.textNode(jsonSecretPlaceholder(tool, value.reference.sourceKey))
        is McpRawValue.IntegerValue -> objectMapper.nodeFactory.numberNode(value.value)
        is McpRawValue.DecimalValue -> objectMapper.nodeFactory.numberNode(value.value)
        is McpRawValue.BooleanValue -> objectMapper.nodeFactory.booleanNode(value.value)
        is McpRawValue.ArrayValue -> objectMapper.createArrayNode().also { array ->
            value.values.forEach { array.add(rawToJson(it, tool)) }
        }
        is McpRawValue.ObjectValue -> objectMapper.createObjectNode().also { node ->
            value.values.forEach { (key, child) -> node.set<JsonNode>(key, rawToJson(child, tool)) }
        }
    }

    /** Claude 使用官方 `${VAR}`；Cursor 延续其 `${env:VAR}` 表达，二者都不包含真实值。 */
    private fun jsonSecretPlaceholder(tool: ToolType, sourceKey: String): String = when (tool) {
        ToolType.CLAUDE -> "\${$sourceKey}"
        ToolType.CURSOR -> "\${env:$sourceKey}"
        ToolType.CODEX -> error("Codex SecretRef 必须由 TOML renderer 处理")
    }

    /** 删除目标 Codex Server 的现有 table 集，再追加一份规范化 table；其它 section 原样保留。 */
    private fun renderCodex(
        target: Path,
        server: McpServerDefinition,
        currentDocument: com.ttxp.aisync.domain.McpConfigurationDocument?,
        existed: Boolean,
    ): ByteArray {
        val source = if (existed) Files.readString(target) else ""
        val newline = if (source.contains("\r\n")) "\r\n" else "\n"
        val lines = if (source.isEmpty()) emptyList() else source.replace("\r\n", "\n").split("\n")
        var removedServerTable = false
        var skipSection = false
        val retained = buildList {
            lines.forEach { line ->
                val header = TOML_TABLE_HEADER.matchEntire(line)?.groupValues?.get(1)
                if (header != null) {
                    skipSection = tomlKeyPath(header).let { path ->
                        path.size >= 2 && path[0] == "mcp_servers" && path[1] == server.name
                    }
                    if (skipSection) removedServerTable = true
                }
                if (!skipSection) add(line)
            }
        }
        val currentServer = currentDocument?.servers?.firstOrNull { it.name == server.name }
        if (currentServer != null && !removedServerTable) {
            throw IllegalArgumentException("Codex MCP Server 使用当前写入器无法安全局部修改的 inline table 表达，请先改为标准 table。")
        }
        val mergedUnknown = mergeUnknownFields(
            ToolType.CODEX,
            currentServer?.unknownFields.orEmpty(),
            server.unknownFields,
        )
        val renderedServer = renderTomlServer(server.copy(unknownFields = mergedUnknown), newline)
        val prefix = retained.joinToString(newline).trimEnd()
        val output = if (prefix.isBlank()) renderedServer else "$prefix$newline$newline$renderedServer"
        return (output.trimEnd() + newline).toByteArray(StandardCharsets.UTF_8)
    }

    /** 删除目标 Codex Server 的标准 table 集；其它 section 和原始行保持原样。 */
    private fun renderCodexRemoval(
        target: Path,
        serverName: String,
        currentDocument: com.ttxp.aisync.domain.McpConfigurationDocument,
    ): ByteArray {
        val source = Files.readString(target)
        val newline = if (source.contains("\r\n")) "\r\n" else "\n"
        val lines = source.replace("\r\n", "\n").split("\n")
        var removedServerTable = false
        var skipSection = false
        val retained = buildList {
            lines.forEach { line ->
                val header = TOML_TABLE_HEADER.matchEntire(line)?.groupValues?.get(1)
                if (header != null) {
                    skipSection = tomlKeyPath(header).let { path ->
                        path.size >= 2 && path[0] == "mcp_servers" && path[1] == serverName
                    }
                    if (skipSection) removedServerTable = true
                }
                if (!skipSection) add(line)
            }
        }
        require(currentDocument.servers.any { it.name == serverName }) { "待移除 MCP Server 已不存在" }
        require(removedServerTable) {
            "Codex MCP Server 使用当前写入器无法安全局部删除的 inline table 表达，请先改为标准 table。"
        }
        return (retained.joinToString(newline).trimEnd() + newline).toByteArray(StandardCharsets.UTF_8)
    }

    /** staging 与正式目标都必须能重新解析，且精确名称 Server 已消失。 */
    private fun validateServerRemoved(tool: ToolType, path: Path, serverName: String) {
        val document = parser.parse(tool, path).document
        require(document.servers.none { it.name == serverName }) { "MCP 移除写后仍能读取目标 Server" }
    }

    /**
     * 将统一 Server 序列化为单个 Codex table；子 Map 使用 inline table，避免误删其它 Server section。
     *
     * Codex 会合并用户级与项目级配置。同名 Server 若在用户级被设为 `enabled = false`，项目级省略该字段
     * 不会恢复默认值，而会继续沿用停用状态。因此中央模型未声明 [McpServerDefinition.enabled] 时，本应用
     * 必须在项目配置中显式写入 `true`，保证“同步并部署”产生的 Server 在目标项目内默认开启；中央模型
     * 明确声明 `false` 时仍尊重该值，不擅自改变用户保存的制品语义。
     */
    private fun renderTomlServer(server: McpServerDefinition, newline: String): String = buildList {
        val literalEnvironment = server.environment.filterValues { it is McpConfigValue.Literal }
        val literalHeaders = server.headers.filterValues { it is McpConfigValue.Literal }
        val forwardedEnvironment = (
            server.forwardedEnvironmentVariables +
                server.environment.values.mapNotNull { (it as? McpConfigValue.Secret)?.reference?.sourceKey }
            ).distinct()
        val secretEnvironmentHeaders = server.headers.mapNotNull { (headerName, value) ->
            val secret = value as? McpConfigValue.Secret ?: return@mapNotNull null
            headerName to secret.reference.sourceKey
        }.toMap()
        // Codex 原生使用 env_http_headers 表达“Header 名 -> 环境变量名”。把统一模型中的 Header
        // SecretRef 投影到该字段后，目标文件只包含来源键，既不写密钥明文，也不依赖非官方占位符。
        val projectedEnvironmentHeaders = server.environmentHeaders + secretEnvironmentHeaders
        add("[mcp_servers.${tomlKey(server.name)}]")
        server.command?.let { add("command = ${tomlString(it)}") }
        if (server.arguments.isNotEmpty()) add("args = ${tomlStringArray(server.arguments)}")
        server.url?.let { add("url = ${tomlString(it)}") }
        server.workingDirectory?.let { add("cwd = ${tomlString(it)}") }
        if (literalEnvironment.isNotEmpty()) add("env = ${tomlConfigMap(literalEnvironment)}")
        if (forwardedEnvironment.isNotEmpty()) {
            add("env_vars = ${tomlStringArray(forwardedEnvironment)}")
        }
        if (literalHeaders.isNotEmpty()) add("http_headers = ${tomlConfigMap(literalHeaders)}")
        if (projectedEnvironmentHeaders.isNotEmpty()) {
            add("env_http_headers = ${tomlPlainMap(projectedEnvironmentHeaders)}")
        }
        server.bearerToken?.let { add("bearer_token_env_var = ${tomlString(it.sourceKey)}") }
        add("enabled = ${server.enabled ?: true}")
        server.required?.let { add("required = $it") }
        if (server.enabledTools.isNotEmpty()) add("enabled_tools = ${tomlStringArray(server.enabledTools)}")
        if (server.disabledTools.isNotEmpty()) add("disabled_tools = ${tomlStringArray(server.disabledTools)}")
        server.unknownFields.toSortedMap().forEach { (key, value) -> add("${tomlKey(key)} = ${rawToToml(value)}") }
    }.joinToString(newline)

    /** TOML 配置 Map；SecretRef 写为占位符以保持引用身份，绝不在此层读取环境变量。 */
    private fun tomlConfigMap(values: Map<String, McpConfigValue>): String = values.entries.joinToString(", ", "{ ", " }") { (key, value) ->
        val text = when (value) {
            is McpConfigValue.Literal -> value.value
            is McpConfigValue.Secret -> "\${env:${value.reference.sourceKey}}"
        }
        "${tomlKey(key)} = ${tomlString(text)}"
    }

    /** 普通字符串 Map 的 TOML inline table。 */
    private fun tomlPlainMap(values: Map<String, String>): String = values.entries.joinToString(", ", "{ ", " }") { (key, value) ->
        "${tomlKey(key)} = ${tomlString(value)}"
    }

    /** 未知字段的 TOML 表达；TOML 没有 null，因此遇到 null 时拒绝而不是静默删除。 */
    private fun rawToToml(value: McpRawValue): String = when (value) {
        McpRawValue.NullValue -> throw IllegalArgumentException("Codex TOML 无法表达 null 未知字段")
        is McpRawValue.StringValue -> tomlString(value.value)
        is McpRawValue.SecretValue -> tomlString("\${env:${value.reference.sourceKey}}")
        is McpRawValue.IntegerValue -> value.value.toString()
        is McpRawValue.DecimalValue -> value.value.toString()
        is McpRawValue.BooleanValue -> value.value.toString()
        is McpRawValue.ArrayValue -> value.values.joinToString(", ", "[", "]", transform = ::rawToToml)
        is McpRawValue.ObjectValue -> value.values.entries.joinToString(", ", "{ ", " }") { (key, child) ->
            "${tomlKey(key)} = ${rawToToml(child)}"
        }
    }

    /** 使用 JSON 字符串转义的 TOML basic string；两者对当前受管控制字符的转义规则兼容。 */
    private fun tomlString(value: String): String = objectMapper.writeValueAsString(value)

    /** 自由键统一使用双引号，避免点号被 TOML 解释为层级分隔符。 */
    private fun tomlKey(value: String): String = tomlString(value)

    /** TOML 字符串数组。 */
    private fun tomlStringArray(values: List<String>): String = values.joinToString(", ", "[", "]", transform = ::tomlString)

    /** 保留真正未知字段，同时删除目标工具已知无法解释的其它宿主扩展。 */
    private fun mergeUnknownFields(
        tool: ToolType,
        current: Map<String, McpRawValue>,
        incoming: Map<String, McpRawValue>,
    ): Map<String, McpRawValue> = current
        .filterKeys { key -> key != CURSOR_ENV_FILE_KEY || tool == ToolType.CURSOR }
        .plus(incoming)

    /**
     * 解析 TOML table header 的 dotted key。只为识别 section 所属关系，不负责解析值；标准双引号、
     * 单引号和 bare key 均支持，无法解析时返回空集合并保守保留该 section。
     */
    private fun tomlKeyPath(header: String): List<String> = runCatching {
        val parts = mutableListOf<String>()
        var index = 0
        while (index < header.length) {
            while (index < header.length && header[index].isWhitespace()) index++
            if (index >= header.length) break
            val value = when (header[index]) {
                '"' -> {
                    val start = index
                    index++
                    var escaped = false
                    while (index < header.length) {
                        val character = header[index++]
                        if (character == '"' && !escaped) break
                        escaped = character == '\\' && !escaped
                        if (character != '\\') escaped = false
                    }
                    objectMapper.readValue(header.substring(start, index), String::class.java)
                }
                '\'' -> {
                    index++
                    val start = index
                    while (index < header.length && header[index] != '\'') index++
                    require(index < header.length) { "TOML literal key 未闭合" }
                    header.substring(start, index++)
                }
                else -> {
                    val start = index
                    while (index < header.length && header[index] != '.' && !header[index].isWhitespace()) index++
                    header.substring(start, index)
                }
            }
            require(value.isNotEmpty()) { "TOML key 为空" }
            parts += value
            while (index < header.length && header[index].isWhitespace()) index++
            if (index < header.length) {
                require(header[index] == '.') { "TOML dotted key 分隔符无效" }
                index++
            }
        }
        parts
    }.getOrDefault(emptyList())

    /** staging 和安装后均执行语法解析及目标 Server canonical Hash 校验。 */
    private fun validateWrittenServer(tool: ToolType, path: Path, expected: McpServerDefinition): String {
        val written = parser.parse(tool, path).document.servers.firstOrNull { it.name == expected.name }
            ?: error("写入校验未找到 MCP Server：${expected.name}")
        val actualHash = codec.encode(written).contentHash
        val expectedHash = codec.encode(expected).contentHash
        require(actualHash == expectedHash) { "MCP 写入后 Server 语义校验失败：${expected.name}" }
        return actualHash
    }

    /**
     * 把中央统一模型投影为目标工具重新解析后应得到的等价模型。
     *
     * Cursor/Claude JSON 可以在 `env` 中保留“目标变量名 + SecretRef 来源键”，解析后仍与中央模型一致；
     * Codex 专属的 enabled/required 默认值不会写入 JSON，并在期望模型中投影为未声明。
     * Codex 使用 `env_vars` 转发同名进程变量：写入时环境 SecretRef 会从 [McpServerDefinition.environment]
     * 移入 [McpServerDefinition.forwardedEnvironmentVariables]。此外，未声明 enabled 的中央 Server 会在
     * Codex 项目配置中被投影为显式启用，防止用户级同名停用设置穿透项目配置。因此写后 Hash 必须比较
     * 该目标投影，不能把工具格式造成的结构差异误报为语义损坏。不同名别名已由
     * [McpTargetCompatibilityPolicy] 前置阻断。
     *
     * @param tool 本次写入目标工具。
     * @param server 中央脱敏 Server，不包含真实密钥。
     * @return 目标文件经统一解析器读回时应得到的模型；不访问文件或环境变量实际值。
     */
    private fun expectedInstalledServer(tool: ToolType, server: McpServerDefinition): McpServerDefinition = when (tool) {
        ToolType.CURSOR, ToolType.CLAUDE -> server.copy(
            enabled = null,
            required = null,
        )
        ToolType.CODEX -> {
            val secretSourceKeys = server.environment.values.mapNotNull { value ->
                (value as? McpConfigValue.Secret)?.reference?.sourceKey
            }
            val secretEnvironmentHeaders = server.headers.mapNotNull { (headerName, value) ->
                val secret = value as? McpConfigValue.Secret ?: return@mapNotNull null
                headerName to secret.reference.sourceKey
            }.toMap()
            server.copy(
                // Codex env table 只保留普通常量；SecretRef 通过官方 env_vars 表达，不写占位符明文。
                environment = server.environment.filterValues { it is McpConfigValue.Literal },
                forwardedEnvironmentVariables = (server.forwardedEnvironmentVariables + secretSourceKeys).distinct(),
                // Codex http_headers 只接受普通 Header；SecretRef 通过官方 env_http_headers 表达。
                headers = server.headers.filterValues { it is McpConfigValue.Literal },
                environmentHeaders = server.environmentHeaders + secretEnvironmentHeaders,
                // 项目部署必须覆盖用户级同名 Server 的停用值；显式 false 则仍按中央制品原样部署。
                enabled = server.enabled ?: true,
            )
        }
    }

    /** 按文件安装阶段恢复旧目标；恢复后必须重新验证整文件 Hash。 */
    private fun rollbackAfterFailure(
        projectRoot: Path,
        target: Path,
        staging: Path,
        rollback: Path?,
        existed: Boolean,
        oldMoved: Boolean,
        newInstalled: Boolean,
        expectedOldHash: String?,
    ) {
        if (newInstalled && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) safeFiles.deleteCreatedPath(target, projectRoot)
        if (existed && oldMoved) {
            require(rollback != null && Files.exists(rollback, LinkOption.NOFOLLOW_LINKS)) { "MCP rollback 文件不存在" }
            mover.move(rollback, target)
            require(fileHasher.hash(target) == expectedOldHash) { "MCP 回滚后旧文件 Hash 不一致" }
        }
        if (!existed && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) safeFiles.deleteCreatedPath(target, projectRoot)
        if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) Files.delete(staging)
    }

    private companion object {
        /** Cursor dotenv 路径键；Codex/Claude 更新时应清理旧版误写残留。 */
        const val CURSOR_ENV_FILE_KEY = "envFile"
        /** Cursor/Claude 已建模键；仅这些键会重建，未知键始终从原节点保留。 */
        val JSON_MANAGED_KEYS = setOf(
            "command", "args", "url", "type", "transport", "cwd", "workingDirectory", "env", "envVars",
            "headers", "envHeaders", "bearerTokenEnvVar", "enabled", "required", "enabledTools", "disabledTools",
        )

        /** 只匹配普通 TOML table header，不处理 array-of-tables；MCP Server 不应使用数组表。 */
        val TOML_TABLE_HEADER = Regex("^\\s*\\[([^\\[\\]]+)]\\s*(?:#.*)?$")

    }
}

/**
 * 安全写入请求。
 *
 * @property expectedFileHash 预览时整个共享文件 Hash；目标缺失时必须为 null。
 * @property expectedServerHash 预览时同名 Server canonical Hash；Server 缺失时为 null。
 */
data class McpConfigurationWriteRequest(
    val projectRoot: Path,
    val tool: ToolType,
    val targetPath: Path,
    val server: McpServerDefinition,
    val expectedFileHash: String?,
    val expectedServerHash: String?,
    /** 新版执行器提供的统一备份批次；三个 ID 必须同时提供或同时为空。 */
    val backupBatchId: String? = null,
    val backupJobId: String? = null,
    val backupOperationId: String? = null,
    /** 操作日志中的项目显示名，仅用于生成可浏览目录；为空时回退项目根目录名。 */
    val backupProjectName: String? = null,
)

/**
 * 单 Server 安全移除请求。
 *
 * @property rootPath 受信边界；项目级为登记项目根，用户级为当前用户主目录。
 * @property targetPath 工具标准 MCP 共享配置文件，必须严格位于 [rootPath] 内。
 * @property expectedFileHash 确认时整份共享文件 Hash，不可为空，因为移除要求目标文件存在。
 * @property expectedServerHash 确认时目标 Server canonical Hash，用于阻止同名内容变化后误删。
 */
data class McpConfigurationRemovalRequest(
    val rootPath: Path,
    val tool: ToolType,
    val targetPath: Path,
    val serverName: String,
    val expectedFileHash: String,
    val expectedServerHash: String,
    /** 操作日志统一备份批次；四个备份身份字段必须同时提供或同时为空，预览调用保持为空。 */
    val backupBatchId: String? = null,
    val backupJobId: String? = null,
    val backupOperationId: String? = null,
    val backupProjectName: String? = null,
)

/**
 * 单 Server 删除前后的完整目标文件只读预览。
 *
 * 两份文本由真实删除渲染器在内存中生成，只用于当前确认窗口 Diff，不进入 SQLite、普通日志、备份或
 * Hash。调用方不得把 [afterContent] 直接写盘；真实执行必须重新复核现场并再次渲染。
 */
data class McpConfigurationRemovalPreview(
    val beforeContent: String,
    val afterContent: String,
)

/** 单 Server 移除结果；持久化备份保留用于人工审计与恢复。 */
data class McpConfigurationRemovalResult(
    val targetPath: Path,
    val backupPath: Path,
    val previousFileHash: String,
    val installedFileHash: String,
)

/** 写入结果；持久化备份不会在成功后删除，供用户后续审计和手动恢复。 */
data class McpConfigurationWriteResult(
    val targetPath: Path,
    val backupPath: Path?,
    val previousFileHash: String?,
    val installedFileHash: String,
    val installedServerHash: String,
)

/** 预览后共享文件或目标 Server 已变化；调用方应重新生成计划而不是重试旧请求。 */
class StaleMcpConfigurationException(message: String) : IllegalStateException(message)

/**
 * MCP 移除进入备份/原子替换阶段后失败的安全异常。
 *
 * [backupPath] 只在 before 备份已经通过执行前文件 Hash 校验时存在，供应用服务写入失败审计；异常不
 * 携带配置正文。预检阶段失败仍直接抛 [StaleMcpConfigurationException]，因为那时尚未创建备份。
 */
class McpConfigurationRemovalFailedException(
    message: String,
    val backupPath: Path?,
    cause: Throwable,
) : IllegalStateException(message, cause)

/** 测试专用故障注入点，用于验证安装后异常可以恢复旧配置。 */
fun interface McpWriteFaultInjector {
    /** 新文件安装到目标路径后调用；生产实现无副作用，测试实现可抛异常或篡改目标。 */
    fun afterInstall(target: Path)

    companion object {
        /** 生产默认实现。 */
        val NONE = McpWriteFaultInjector { _ -> }
    }
}

/** writer 在开始文件操作前确定的全部恢复路径；路径均由内部 UUID 生成，不接受用户输入。 */
data class McpWriteRecoveryPaths(
    val backupPath: Path?,
    val stagingPath: Path,
    val rollbackPath: Path?,
)

/**
 * MCP 写入阶段观察器。
 *
 * 生产执行服务用它在每个危险动作前后同步写 SQLite；默认实现无副作用，基础设施单元测试可继续
 * 独立调用 writer。任一回调失败都会中止写入并触发 writer 自身回滚。
 */
interface McpWriteStageObserver {
    /** 任何备份或 staging 创建之前记录全部恢复路径。 */
    fun prepared(paths: McpWriteRecoveryPaths)

    /** 旧目标持久化备份已创建并通过 Hash 校验；CREATE 也会进入该阶段但 backupPath 为空。 */
    fun backupVerified()

    /** staging 已通过语法/语义校验；[containerHash] 是安装后整文件预期 Hash。 */
    fun stagingReady(containerHash: String)

    /** 旧目标已从正式路径原子移动到 rollback；CREATE 不触发。 */
    fun targetMoved()

    /** staging 已成为正式目标；[containerHash] 供崩溃恢复识别本次安装版本。 */
    fun newTargetInstalled(containerHash: String)

    /** 新目标重新解析和双 Hash 校验完成。 */
    fun verified(result: McpConfigurationWriteResult)

    /** writer 在抛出原始错误前已经恢复旧目标。 */
    fun rollbackCompleted()

    companion object {
        /** 不记录阶段的默认实现，仅供 writer 独立使用；正式执行服务必须传入持久化观察器。 */
        val NONE = object : McpWriteStageObserver {
            override fun prepared(paths: McpWriteRecoveryPaths) = Unit
            override fun backupVerified() = Unit
            override fun stagingReady(containerHash: String) = Unit
            override fun targetMoved() = Unit
            override fun newTargetInstalled(containerHash: String) = Unit
            override fun verified(result: McpConfigurationWriteResult) = Unit
            override fun rollbackCompleted() = Unit
        }
    }
}
