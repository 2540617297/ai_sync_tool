package com.ttxp.aisync.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import com.ttxp.aisync.domain.McpServerDefinition
import com.ttxp.aisync.domain.ToolType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 验证 MCP 单文件写入协议的未知字段保留、并发复核、持久化备份和失败回滚。
 *
 * 所有目标与备份均位于临时目录，不读取用户环境变量，也不会连接或执行测试配置中的 MCP command。
 */
class McpSafeConfigurationWriterTest {
    private val parser = McpConfigurationParser()
    private val codec = McpCanonicalCodec()
    private val hasher = FileHasher()

    /**
     * 场景：Cursor 共享配置包含目标 Server、其它 Server 和未知顶层字段。
     * 预期：只读预览使用真实删除渲染器生成完整前后文件，随后执行结果与预览右侧逐字一致；单 Server
     * 移除保留其它内容与共享文件，并产生与删除前 Hash 一致的持久化备份。
     */
    @Test
    fun `removes one cursor server while preserving shared configuration`() {
        val temp = Files.createTempDirectory("mcp-writer-remove-cursor-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".cursor/mcp.json")
            write(
                target,
                """{"version":3,"mcpServers":{"docs":{"command":"docs-mcp"},"keep":{"command":"keep-mcp"}}}""",
            )
            val oldFileHash = hasher.hash(target)
            val oldContent = Files.readString(target)
            val docs = parser.parse(ToolType.CURSOR, target).document.servers.single { it.name == "docs" }
            val writer = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups"))
            val request = McpConfigurationRemovalRequest(
                rootPath = project,
                tool = ToolType.CURSOR,
                targetPath = target,
                serverName = "docs",
                expectedFileHash = oldFileHash,
                expectedServerHash = codec.encode(docs).contentHash,
            )
            val preview = writer.previewRemoval(request)

            val result = writer.remove(request)

            val json = ObjectMapper().readTree(target.toFile())
            assertEquals(oldContent, preview.beforeContent)
            assertEquals(Files.readString(target), preview.afterContent)
            assertEquals(3, json.path("version").asInt())
            assertFalse(json.path("mcpServers").has("docs"))
            assertEquals("keep-mcp", json.path("mcpServers").path("keep").path("command").asText())
            assertTrue(Files.isRegularFile(target))
            assertEquals(oldFileHash, hasher.hash(result.backupPath))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Codex 配置包含目标 Server 子表、其它 Server 和普通顶层设置。
     * 预期：移除目标 table 集后其它 section 保持可解析，且目标 Server 不再出现。
     */
    @Test
    fun `removes codex server tables while preserving other sections`() {
        val temp = Files.createTempDirectory("mcp-writer-remove-codex-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".codex/config.toml")
            write(
                target,
                """
                model = "gpt-test"

                [mcp_servers.docs]
                command = "docs-mcp"
                [mcp_servers.docs.env]
                MODE = "readonly"

                [mcp_servers.keep]
                command = "keep-mcp"
                """.trimIndent(),
            )
            val oldFileHash = hasher.hash(target)
            val docs = parser.parse(ToolType.CODEX, target).document.servers.single { it.name == "docs" }

            McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")).remove(
                McpConfigurationRemovalRequest(
                    rootPath = project,
                    tool = ToolType.CODEX,
                    targetPath = target,
                    serverName = "docs",
                    expectedFileHash = oldFileHash,
                    expectedServerHash = codec.encode(docs).contentHash,
                ),
            )

            val text = Files.readString(target)
            assertTrue(text.contains("model = \"gpt-test\""))
            assertTrue(text.contains("[mcp_servers.keep]"))
            assertFalse(text.contains("mcp_servers.docs"))
            assertEquals(listOf("keep"), parser.parse(ToolType.CODEX, target).document.servers.map { it.name })
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Cursor 文件同时包含顶层设置、其它 Server 和目标 Server 的工具专属未知键。
     * 预期：只更新目标 Server 的已建模字段，三类未知内容全部保留，SecretRef 仍是环境变量占位符，
     * 持久化备份与旧文件 Hash 一致。
     */
    @Test
    fun `updates cursor server while preserving unrelated and unknown json`() {
        val temp = Files.createTempDirectory("mcp-writer-cursor-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".cursor/mcp.json")
            write(
                target,
                """
                {
                  "version": 2,
                  "mcpServers": {
                    "database": {"command":"old-command","targetOnly":{"keep":true}},
                    "unmanaged": {"command":"keep-command","futureFlag":9}
                  }
                }
                """.trimIndent(),
            )
            val desired = parseServer(
                ToolType.CURSOR,
                temp.resolve("desired.json"),
                """{"mcpServers":{"database":{"command":"new-command","args":["--readonly"],"env":{"API_TOKEN":"${'$'}{API_TOKEN}"},"centralOnly":"keep-central"}}}""",
            )
            val oldFileHash = hasher.hash(target)
            val oldServer = parser.parse(ToolType.CURSOR, target).document.servers.single { it.name == "database" }
            val writer = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups"))

            val result = writer.update(
                McpConfigurationWriteRequest(
                    projectRoot = project,
                    tool = ToolType.CURSOR,
                    targetPath = target,
                    server = desired,
                    expectedFileHash = oldFileHash,
                    expectedServerHash = codec.encode(oldServer).contentHash,
                ),
            )

            val json = ObjectMapper().readTree(target.toFile())
            assertEquals(2, json.path("version").asInt())
            assertEquals("keep-command", json.path("mcpServers").path("unmanaged").path("command").asText())
            assertTrue(json.path("mcpServers").path("database").path("targetOnly").path("keep").asBoolean())
            assertEquals("keep-central", json.path("mcpServers").path("database").path("centralOnly").asText())
            assertEquals("${'$'}{env:API_TOKEN}", json.path("mcpServers").path("database").path("env").path("API_TOKEN").asText())
            assertEquals(oldFileHash, hasher.hash(assertNotNull(result.backupPath)))
            val installed = parser.parse(ToolType.CURSOR, target).document.servers.single { it.name == "database" }
            assertEquals(codec.encode(installed).contentHash, result.installedServerHash)
            assertFalse(Files.readString(target).contains("source-secret"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Cursor/Claude 目标文件已存在但内容为空或仅空白（用户级 `mcp.json` 常见占位）。
     * 预期：按空对象根局部新增 Server，生成旧空白文件备份，写后可解析且不出现“根节点必须是对象”。
     */
    @Test
    fun `creates json server into blank existing cursor and claude files`() {
        listOf(
            ToolType.CURSOR to "",
            ToolType.CLAUDE to " \r\n\t ",
        ).forEach { (tool, blankContent) ->
            val temp = Files.createTempDirectory("mcp-writer-blank-${tool.name.lowercase()}")
            try {
                val project = Files.createDirectories(temp.resolve("project"))
                val target = if (tool == ToolType.CURSOR) {
                    project.resolve(".cursor/mcp.json")
                } else {
                    project.resolve(".mcp.json")
                }
                Files.createDirectories(target.parent)
                write(target, blankContent)
                val oldFileHash = hasher.hash(target)
                val desired = parseServer(
                    tool,
                    temp.resolve("desired.json"),
                    """{"mcpServers":{"docs":{"command":"docs-mcp"}}}""",
                )

                val result = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")).update(
                    McpConfigurationWriteRequest(
                        projectRoot = project,
                        tool = tool,
                        targetPath = target,
                        server = desired,
                        expectedFileHash = oldFileHash,
                        expectedServerHash = null,
                    ),
                )

                val installed = parser.parse(tool, target).document.servers.single { it.name == "docs" }
                assertEquals("docs-mcp", installed.command)
                assertEquals(oldFileHash, hasher.hash(assertNotNull(result.backupPath)))
                assertEquals(codec.encode(installed).contentHash, result.installedServerHash)
                assertTrue(ObjectMapper().readTree(target.toFile()).isObject)
            } finally {
                temp.toFile().deleteRecursively()
            }
        }
    }

    /**
     * 场景：中央 Server 来自 Codex，因宿主覆盖语义显式保存 enabled=true、required=false，随后分别
     * 部署到 Cursor 与 Claude 的新 JSON 配置。
     * 预期：两个目标都省略非官方开关字段，写后完整 Hash 按目标投影校验，同时语义指纹仍与中央一致。
     */
    @Test
    fun `omits codex default switches from cursor and claude json without semantic drift`() {
        val temp = Files.createTempDirectory("mcp-writer-json-default-switches-test")
        try {
            val desired = parseServer(
                ToolType.CODEX,
                temp.resolve("source.toml"),
                "[mcp_servers.docs]\ncommand = \"docs-mcp\"\nenabled = true\nrequired = false\n",
            )
            val fingerprint = McpSemanticFingerprint(codec)

            listOf(ToolType.CURSOR, ToolType.CLAUDE).forEach { tool ->
                val project = Files.createDirectories(temp.resolve(tool.name.lowercase()))
                val target = if (tool == ToolType.CURSOR) project.resolve(".cursor/mcp.json") else project.resolve(".mcp.json")
                val result = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups-$tool")).update(
                    McpConfigurationWriteRequest(project, tool, target, desired, null, null),
                )

                val jsonServer = ObjectMapper().readTree(target.toFile()).path("mcpServers").path("docs")
                val installed = parser.parse(tool, target).document.servers.single()
                assertFalse(jsonServer.has("enabled"), "$tool 不应接收 Codex enabled 字段")
                assertFalse(jsonServer.has("required"), "$tool 不应接收 Codex required 字段")
                assertEquals(null, installed.enabled)
                assertEquals(null, installed.required)
                assertTrue(fingerprint.equivalent(desired, installed), "$tool 省略默认开关后应保持语义等价")
                assertEquals(codec.encode(installed).contentHash, result.installedServerHash)
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：中央 Server 显式要求停用或强制初始化，而 Cursor/Claude JSON 没有无损字段可承载该语义。
     * 预期：writer 在创建目标、备份或 staging 前拒绝操作，避免静默丢失行为开关。
     */
    @Test
    fun `rejects non-default codex switches for cursor and claude json`() {
        val temp = Files.createTempDirectory("mcp-writer-json-incompatible-switches-test")
        try {
            val base = parseServer(
                ToolType.CURSOR,
                temp.resolve("source.json"),
                """{"mcpServers":{"docs":{"command":"docs-mcp"}}}""",
            )
            listOf(ToolType.CURSOR, ToolType.CLAUDE).forEach { tool ->
                listOf(base.copy(enabled = false), base.copy(required = true)).forEachIndexed { index, incompatible ->
                    val project = Files.createDirectories(temp.resolve("${tool.name.lowercase()}-$index"))
                    val target = if (tool == ToolType.CURSOR) project.resolve(".cursor/mcp.json") else project.resolve(".mcp.json")
                    val error = assertFailsWith<IllegalArgumentException> {
                        McpSafeConfigurationWriter(backupRoot = temp.resolve("backups-$tool-$index")).update(
                            McpConfigurationWriteRequest(project, tool, target, incompatible, null, null),
                        )
                    }
                    assertTrue(error.message.orEmpty().contains(if (index == 0) "enabled=false" else "required=true"))
                    assertFalse(Files.exists(target))
                }
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：中央 MCP 从 Cursor JSON 导入，环境变量以 `environment SecretRef` 表示，随后首次部署到 Codex。
     * 预期：writer 使用 Codex `env_vars` 转发同名变量，并显式写入 `enabled = true`，避免用户级同名
     * Server 的停用设置继续生效；Codex 读回模型的语义校验必须通过，目标文件也不得出现密钥明文。
     */
    @Test
    fun `projects cursor environment secret ref to codex env vars before semantic validation`() {
        val temp = Files.createTempDirectory("mcp-writer-cross-tool-secret-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".codex/config.toml")
            val desired = parseServer(
                ToolType.CURSOR,
                temp.resolve("central-cursor.json"),
                """{"mcpServers":{"flux-db-router":{"command":"node","args":["router.js"],"env":{"FLUX_MCP_TOKEN":"${'$'}{env:FLUX_MCP_TOKEN}"}}}}""",
            )

            val result = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")).update(
                McpConfigurationWriteRequest(project, ToolType.CODEX, target, desired, null, null),
            )

            val installed = parser.parse(ToolType.CODEX, target).document.servers.single()
            val text = Files.readString(target)
            assertTrue(text.contains("env_vars = [\"FLUX_MCP_TOKEN\"]"))
            assertTrue(text.contains("enabled = true"))
            assertTrue(installed.environment.isEmpty())
            assertEquals(listOf("FLUX_MCP_TOKEN"), installed.forwardedEnvironmentVariables)
            assertEquals(true, installed.enabled)
            assertEquals(codec.encode(installed).contentHash, result.installedServerHash)
            assertFalse(text.contains("actual-flux-token"))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：中央远程 MCP 的认证 Header 使用 SecretRef，随后部署到 Codex 项目配置。
     * 预期：writer 使用 Codex 原生 `env_http_headers` 保存 Header 到来源环境变量的映射，不把 SecretRef
     * 写成 `http_headers` 占位符；写后解析语义校验通过且文件中不包含任何真实 Token。
     */
    @Test
    fun `projects header secret ref to codex environment http headers`() {
        val temp = Files.createTempDirectory("mcp-writer-codex-header-secret-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".codex/config.toml")
            val desired = parseServer(
                ToolType.CLAUDE,
                temp.resolve("central-remote.json"),
                """{"mcpServers":{"flux-db":{"type":"http","url":"https://example.invalid/mcp","headers":{"X-Auth-token":"${'$'}{WMSDEV_MCP_AUTH_TOKEN}"}}}}""",
            )

            val result = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")).update(
                McpConfigurationWriteRequest(project, ToolType.CODEX, target, desired, null, null),
            )

            val installed = parser.parse(ToolType.CODEX, target).document.servers.single()
            val text = Files.readString(target)
            // 连字符不是 TOML bare key 的合法字符，writer 必须给 Header 名加引号；语义仍由下方解析断言确认。
            assertTrue(text.contains("env_http_headers = { \"X-Auth-token\" = \"WMSDEV_MCP_AUTH_TOKEN\" }"))
            assertFalse(text.lineSequence().any { it.trimStart().startsWith("http_headers =") })
            assertFalse(text.contains("actual-token"))
            assertTrue(installed.headers.isEmpty())
            assertEquals("WMSDEV_MCP_AUTH_TOKEN", installed.environmentHeaders["X-Auth-token"])
            assertEquals(codec.encode(installed).contentHash, result.installedServerHash)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：中央 Server 从 Codex bearer_token_env_var 导入，随后部署到 Cursor 或 Claude 项目。
     * 预期：JSON writer 生成各工具占位符形式的标准 Authorization Bearer Header，不输出非标准
     * bearerTokenEnvVar 字段；目标再次解析后仍保持统一 bearerToken 语义。
     */
    @Test
    fun `projects bearer token to cursor and claude authorization headers`() {
        val temp = Files.createTempDirectory("mcp-writer-cross-tool-bearer-test")
        try {
            val desired = parseServer(
                ToolType.CODEX,
                temp.resolve("central.toml"),
                """
                [mcp_servers.docs]
                url = "https://example.invalid/mcp"
                bearer_token_env_var = "DOCS_TOKEN"
                """.trimIndent(),
            )
            val targets = listOf(
                Triple(ToolType.CURSOR, ".cursor/mcp.json", "Bearer ${'$'}{env:DOCS_TOKEN}"),
                Triple(ToolType.CLAUDE, ".mcp.json", "Bearer ${'$'}{DOCS_TOKEN}"),
            )

            targets.forEach { (tool, relativeTarget, expectedAuthorization) ->
                val project = Files.createDirectories(temp.resolve("project-${tool.name.lowercase()}"))
                val target = project.resolve(relativeTarget)

                McpSafeConfigurationWriter(backupRoot = temp.resolve("backups-${tool.name.lowercase()}")).update(
                    McpConfigurationWriteRequest(project, tool, target, desired, null, null),
                )

                val json = ObjectMapper().readTree(target.toFile()).path("mcpServers").path("docs")
                assertEquals(expectedAuthorization, json.path("headers").path("Authorization").asText())
                assertFalse(json.has("bearerTokenEnvVar"))
                val installed = parser.parse(tool, target).document.servers.single()
                assertEquals("DOCS_TOKEN", installed.bearerToken?.sourceKey)
                assertFalse(installed.headers.keys.any { it.equals("Authorization", ignoreCase = true) })
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：中央 Codex MCP 明确声明 `enabled = false`，而不是省略启用状态。
     * 预期：默认启用规则只处理空值，writer 仍原样写入 false，避免改变已明确保存的中央制品语义。
     */
    @Test
    fun `preserves explicitly disabled codex server`() {
        val temp = Files.createTempDirectory("mcp-writer-codex-disabled-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".codex/config.toml")
            val desired = parseServer(
                ToolType.CODEX,
                temp.resolve("central-disabled.toml"),
                """
                [mcp_servers.docs]
                command = "docs-mcp"
                enabled = false
                """.trimIndent(),
            )

            McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")).update(
                McpConfigurationWriteRequest(project, ToolType.CODEX, target, desired, null, null),
            )

            val installed = parser.parse(ToolType.CODEX, target).document.servers.single()
            assertTrue(Files.readString(target).contains("enabled = false"))
            assertEquals(false, installed.enabled)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：中央 SecretRef 要求把来源 `SOURCE_TOKEN` 写成目标环境变量 `TARGET_TOKEN`。
     * 预期：Codex `env_vars` 无法表达变量别名，writer 必须在创建目录、备份或 staging 前明确拒绝，
     * 不能静默把 Server 实际收到的变量名改成 `SOURCE_TOKEN`。
     */
    @Test
    fun `rejects codex environment secret aliases before writing`() {
        val temp = Files.createTempDirectory("mcp-writer-codex-secret-alias-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".codex/config.toml")
            val desired = parseServer(
                ToolType.CURSOR,
                temp.resolve("central-alias.json"),
                """{"mcpServers":{"aliased":{"command":"tool","env":{"TARGET_TOKEN":"${'$'}{env:SOURCE_TOKEN}"}}}}""",
            )

            val error = assertFailsWith<IllegalArgumentException> {
                McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")).update(
                    McpConfigurationWriteRequest(project, ToolType.CODEX, target, desired, null, null),
                )
            }

            assertTrue(error.message.orEmpty().contains("不支持把 SOURCE_TOKEN 重命名为 TARGET_TOKEN"))
            assertFalse(Files.exists(target))
            assertFalse(Files.exists(temp.resolve("backups")))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Codex config.toml 包含普通顶层设置、另一个 MCP Server、目标 Server 的未知字段和注释。
     * 预期：目标 Server table 被规范化替换，其未知字段与中央未知字段合并；其它 table 和顶层设置保留。
     */
    @Test
    fun `updates codex table while preserving other toml sections`() {
        val temp = Files.createTempDirectory("mcp-writer-codex-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".codex/config.toml")
            write(
                target,
                """
                model = "gpt-example"

                [mcp_servers.database]
                command = "old-command"
                target_only = "keep-target"

                [mcp_servers.other]
                command = "keep-command"
                future_flag = 7

                [projects."D:/example"]
                trust_level = "trusted"
                """.trimIndent(),
            )
            val desired = parseServer(
                ToolType.CODEX,
                temp.resolve("desired.toml"),
                """
                [mcp_servers.database]
                command = "new-command"
                args = ["--readonly"]
                env = { API_TOKEN = "${'$'}{env:API_TOKEN}" }
                central_only = "keep-central"
                """.trimIndent(),
            )
            val oldHash = hasher.hash(target)
            val oldServer = parser.parse(ToolType.CODEX, target).document.servers.single { it.name == "database" }
            val result = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")).update(
                McpConfigurationWriteRequest(
                    project,
                    ToolType.CODEX,
                    target,
                    desired,
                    oldHash,
                    codec.encode(oldServer).contentHash,
                ),
            )

            val text = Files.readString(target)
            val parsed = parser.parse(ToolType.CODEX, target).document
            val installed = parsed.servers.single { it.name == "database" }
            assertTrue(text.contains("model = \"gpt-example\""))
            assertTrue(text.contains("[projects.\"D:/example\"]"))
            assertEquals("keep-command", parsed.servers.single { it.name == "other" }.command)
            assertTrue(installed.unknownFields.containsKey("target_only"))
            assertTrue(installed.unknownFields.containsKey("central_only"))
            // Codex 目标投影会把中央空 enabled 转为显式 true，因此基线 Hash 应以实际部署语义计算。
            assertEquals(
                codec.encode(desired.copy(enabled = true, unknownFields = installed.unknownFields)).contentHash,
                result.installedServerHash,
            )
            assertEquals(oldHash, hasher.hash(assertNotNull(result.backupPath)))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：Claude 项目 `.mcp.json` 包含顶层设置、其它 Server 和目标专属未知字段。
     * 预期：仅局部更新目标 Server，显式写入 stdio type，SecretRef 使用官方 `${VAR}` 占位符，
     * 顶层/其它 Server/未知字段保持不变，文件中不出现测试密钥明文。
     */
    @Test
    fun `updates claude project server with native placeholder and preserves unknown json`() {
        val temp = Files.createTempDirectory("mcp-writer-claude-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".mcp.json")
            write(
                target,
                """
                {
                  "projectSetting": "keep",
                  "mcpServers": {
                    "docs": {"type":"stdio","command":"old-command","targetOnly":{"keep":true}},
                    "other": {"type":"http","url":"https://example.invalid/mcp"}
                  }
                }
                """.trimIndent(),
            )
            val desired = parseServer(
                ToolType.CLAUDE,
                temp.resolve("desired.json"),
                """{"mcpServers":{"docs":{"type":"stdio","command":"new-command","args":["--safe"],"env":{"DOCS_TOKEN":"${'$'}{DOCS_TOKEN}"},"centralOnly":7}}}""",
            )
            val oldHash = hasher.hash(target)
            val oldServer = parser.parse(ToolType.CLAUDE, target).document.servers.single { it.name == "docs" }

            val result = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")).update(
                McpConfigurationWriteRequest(
                    project,
                    ToolType.CLAUDE,
                    target,
                    desired,
                    oldHash,
                    codec.encode(oldServer).contentHash,
                ),
            )

            val json = ObjectMapper().readTree(target.toFile())
            val docs = json.path("mcpServers").path("docs")
            assertEquals("keep", json.path("projectSetting").asText())
            assertEquals("https://example.invalid/mcp", json.path("mcpServers").path("other").path("url").asText())
            assertTrue(docs.path("targetOnly").path("keep").asBoolean())
            assertEquals(7, docs.path("centralOnly").asInt())
            assertEquals("stdio", docs.path("type").asText())
            assertEquals("${'$'}{DOCS_TOKEN}", docs.path("env").path("DOCS_TOKEN").asText())
            assertFalse(Files.readString(target).contains("actual-docs-secret"))
            assertEquals(oldHash, hasher.hash(assertNotNull(result.backupPath)))
            val installed = parser.parse(ToolType.CLAUDE, target).document.servers.single { it.name == "docs" }
            assertEquals(codec.encode(installed).contentHash, result.installedServerHash)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：中央 Server 使用 Claude Code 保留名称 `workspace`。
     * 预期：writer 在创建备份或 staging 前拒绝写入，原 `.mcp.json` 保持原样。
     */
    @Test
    fun `rejects claude reserved workspace server name before writing`() {
        val temp = Files.createTempDirectory("mcp-writer-claude-reserved-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".mcp.json")
            val original = """{"mcpServers":{}}"""
            write(target, original)
            val desired = parseServer(
                ToolType.CLAUDE,
                temp.resolve("desired.json"),
                """{"mcpServers":{"workspace":{"type":"stdio","command":"reserved"}}}""",
            )

            assertFailsWith<IllegalArgumentException> {
                McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")).update(
                    McpConfigurationWriteRequest(project, ToolType.CLAUDE, target, desired, hasher.hash(target), null),
                )
            }
            assertEquals(original, Files.readString(target))
            assertFalse(Files.exists(temp.resolve("backups")))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：中央库分别包含 Claude HTTP 与兼容旧 SSE 远程 Server，并声明认证 Header SecretRef。
     * 预期：新建 `.mcp.json` 时保留准确 transport/url，Header 只写 `${VAR}`，写后统一模型 Hash
     * 与目标解析结果一致；两个分支都不需要读取真实 Token。
     */
    @Test
    fun `creates claude http and sse servers with secret header placeholders`() {
        val temp = Files.createTempDirectory("mcp-writer-claude-remote-test")
        try {
            listOf("http", "sse").forEach { transport ->
                val project = Files.createDirectories(temp.resolve("project-$transport"))
                val target = project.resolve(".mcp.json")
                val desired = parseServer(
                    ToolType.CLAUDE,
                    temp.resolve("desired-$transport.json"),
                    """{"mcpServers":{"remote":{"type":"$transport","url":"https://example.invalid/$transport","headers":{"Authorization":"${'$'}{REMOTE_TOKEN}"}}}}""",
                )

                val result = McpSafeConfigurationWriter(backupRoot = temp.resolve("backups-$transport")).update(
                    McpConfigurationWriteRequest(project, ToolType.CLAUDE, target, desired, null, null),
                )

                val json = ObjectMapper().readTree(target.toFile()).path("mcpServers").path("remote")
                assertEquals(transport, json.path("type").asText())
                assertEquals("https://example.invalid/$transport", json.path("url").asText())
                assertEquals("${'$'}{REMOTE_TOKEN}", json.path("headers").path("Authorization").asText())
                val installed = parser.parse(ToolType.CLAUDE, target).document.servers.single()
                assertEquals(codec.encode(installed).contentHash, result.installedServerHash)
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：用户预览后修改了共享配置文件中的其它 Server。
     * 预期：整文件 Hash 复核在备份和 staging 之前阻断旧请求，目标文件保持用户最新内容。
     */
    @Test
    fun `rejects stale shared file before writing`() {
        val temp = Files.createTempDirectory("mcp-writer-stale-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".cursor/mcp.json")
            write(target, """{"mcpServers":{"database":{"command":"old"}}}""")
            val previewHash = hasher.hash(target)
            val oldServer = parser.parse(ToolType.CURSOR, target).document.servers.single()
            val desired = oldServer.copy(command = "new")
            val changed = """{"mcpServers":{"database":{"command":"old"},"other":{"command":"user-change"}}}"""
            Files.writeString(target, changed)

            assertFailsWith<StaleMcpConfigurationException> {
                McpSafeConfigurationWriter(backupRoot = temp.resolve("backups")).update(
                    McpConfigurationWriteRequest(
                        project,
                        ToolType.CURSOR,
                        target,
                        desired,
                        previewHash,
                        codec.encode(oldServer).contentHash,
                    ),
                )
            }
            assertEquals(changed, Files.readString(target))
            assertFalse(Files.exists(temp.resolve("backups")))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /**
     * 场景：新配置已原子安装后注入异常。
     * 预期：写入器删除失败版本、从 rollback 原子恢复旧文件并验证旧 Hash，同时保留持久化备份。
     */
    @Test
    fun `restores old file when post-install validation fails`() {
        val temp = Files.createTempDirectory("mcp-writer-rollback-test")
        try {
            val project = Files.createDirectories(temp.resolve("project"))
            val target = project.resolve(".cursor/mcp.json")
            val original = """{"top":"keep","mcpServers":{"database":{"command":"old"}}}"""
            write(target, original)
            val oldHash = hasher.hash(target)
            val oldServer = parser.parse(ToolType.CURSOR, target).document.servers.single()
            val writer = McpSafeConfigurationWriter(
                backupRoot = temp.resolve("backups"),
                faultInjector = McpWriteFaultInjector { throw IllegalStateException("injected-after-install") },
            )

            val error = assertFailsWith<IllegalStateException> {
                writer.update(
                    McpConfigurationWriteRequest(
                        project,
                        ToolType.CURSOR,
                        target,
                        oldServer.copy(command = "new"),
                        oldHash,
                        codec.encode(oldServer).contentHash,
                    ),
                )
            }
            assertTrue(error.message.orEmpty().contains("injected-after-install"))
            assertEquals(original, Files.readString(target))
            assertEquals(oldHash, hasher.hash(target))
            val backupFiles = Files.walk(temp.resolve("backups")).use { stream -> stream.filter(Files::isRegularFile).toList() }
            assertEquals(1, backupFiles.size)
            assertEquals(oldHash, hasher.hash(backupFiles.single()))
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    /** 将工具配置写入临时文件并返回唯一 Server；用于构造已经过 SecretRef 保护的中央输入。 */
    private fun parseServer(tool: ToolType, path: Path, content: String): McpServerDefinition {
        write(path, content)
        return parser.parse(tool, path).document.servers.single()
    }

    /** 创建父目录并写入 UTF-8 测试文本。 */
    private fun write(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }
}
