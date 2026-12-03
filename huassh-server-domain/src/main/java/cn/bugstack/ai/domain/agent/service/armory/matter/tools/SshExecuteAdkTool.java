package cn.bugstack.ai.domain.agent.service.armory.matter.tools;

import cn.bugstack.ai.domain.agent.service.event.AgentEventPublisher;
import cn.bugstack.ai.domain.ssh.service.ISshTerminalService;
import com.google.adk.events.Event;
import com.google.adk.tools.Annotations.Schema;
import com.google.adk.tools.ToolContext;
import com.google.genai.types.Content;
import com.google.genai.types.Part;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import jakarta.annotation.Resource;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * SSH 命令执行 ADK 工具
 * 为智能体提供在 SSH 终端执行命令的能力
 *
 * 使用 ADK 的 @Schema 注解定义参数，支持 FunctionTool.create()
 */
@Slf4j
@Service
public class SshExecuteAdkTool {

    @Resource
    private ISshTerminalService sshTerminalService;

    /**
     * 可选事件发布器；为空或工具在测试中直接构造时，SSH 命令仍可正常执行，只是不回流可视化事件。
     */
    @Resource
    private AgentEventPublisher agentEventPublisher;

    /**
     * 当前线程正在执行的 SSH 终端会话。
     * ADK 工具可能在异步线程中执行，因此每次派发前设置、完成后清理。
     */
    private static final ThreadLocal<String> currentTerminalSession = new ThreadLocal<>();

    /**
     * 当前线程对应的 Agent 名称，用于给 SSH 工具事件标注来源 Agent。
     */
    private static final ThreadLocal<String> currentSourceAgent = new ThreadLocal<>();

    // 危险命令模式（需要用户确认），这些命令，也可以设计成配置来使用
    private static final Pattern DANGEROUS_PATTERN = Pattern.compile(
            "\\b(rm\\s+-rf\\s+/|dd\\s+if=|mkfs\\.|:\\(\\)\\s*\\{|>\\s*/dev/sd|chmod\\s+-R\\s+777\\s+/)\\b",
            Pattern.CASE_INSENSITIVE
    );

    /**
     * 设置当前线程的终端会话 ID（兼容旧接口）
     */
    public static void setCurrentTerminalSession(String terminalSessionId) {
        currentTerminalSession.set(terminalSessionId);
        log.info("[ThreadLocal] 设置终端会话: thread={}, terminalSession={}",
                Thread.currentThread().getName(), terminalSessionId);
    }

    /**
     * 清除当前线程的终端会话 ID
     */
    public static void clearCurrentTerminalSession() {
        currentTerminalSession.remove();
    }

    /**
     * 设置当前线程的来源 Agent，SSH 工具发布事件时用它标识事件属于哪个子 Agent。
     */
    public static void setCurrentSourceAgent(String sourceAgent) {
        currentSourceAgent.set(sourceAgent);
    }

    /**
     * 清除当前线程的来源 Agent，防止线程池复用时把上一个子 Agent 的身份带入下一次调用。
     */
    public static void clearCurrentSourceAgent() {
        currentSourceAgent.remove();
    }

    /**
     * 在 SSH 终端执行命令。
     * <p>
     * 终端会话按“ThreadLocal → ToolContext 初始状态”的顺序解析；
     * toolContext 由 ADK 注入，用于子 Runner 或线程切换后恢复 SSH 上下文。
     * <p>
     * 案例 1：成功执行
     * <pre>
     *   currentTerminalSession = "ssh-session-001"
     *   command = "df -h"
     *
     *   返回：
     *   {
     *     "command": "df -h",
     *     "output": "Filesystem      Size  Used Avail Use% Mounted on\n/dev/sda1        50G   20G   30G  40% /",
     *     "success": true
     *   }
     * </pre>
     * <p>
     * 案例 2：命令不存在
     * <pre>
     *   command = "nonexistent-command"
     *
     *   返回：
     *   {
     *     "command": "nonexistent-command",
     *     "output": "command not found: nonexistent-command",
     *     "success": false,
     *     "suggestion": "命令不存在。可能原因：命令拼写错误..."
     *   }
     * </pre>
     * <p>
     * 案例 3：危险命令被拦截
     * <pre>
     *   command = "rm -rf /"
     *
     *   返回：
     *   {
     *     "command": "rm -rf /",
     *     "output": "⚠️ 危险命令被拦截: rm -rf /\n该命令可能导致系统损坏或数据丢失。",
     *     "success": false
     *   }
     * </pre>
     */
    public Map<String, Object> executeCommand(
            @Schema(name = "command", description = "要执行的 Shell 命令，如: ls -la, apt install docker.io, docker --version")
            String command,
            @Schema(name = "toolContext", optional = true)
            ToolContext toolContext) {

        // 优先从 ThreadLocal 获取；缺失时再从 ADK Session 初始状态恢复。
        String terminalSessionId = currentTerminalSession.get();
        if ((terminalSessionId == null || terminalSessionId.isEmpty()) && toolContext != null) {
            terminalSessionId = toolContext.state().get("terminalSessionId") instanceof String value
                    ? value
                    : null;
        }

        log.info("[executeCommand] thread={}, terminalSessionId={}, command={}",
                Thread.currentThread().getName(), terminalSessionId, command);

        String toolInvocationId = "tool-" + UUID.randomUUID();
        publishToolEvent(terminalSessionId, toolInvocationId, "call", command);

        if (terminalSessionId == null || terminalSessionId.isEmpty()) {
            log.warn("[executeCommand] 终端会话ID为空，无法执行命令");
            Map<String, Object> result = Map.of(
                    "success", false,
                    "output", "未绑定 SSH 终端会话。请先打开 SSH 终端连接。",
                    "command", command
            );
            publishToolEvent(terminalSessionId, toolInvocationId, "response", result);
            return result;
        }

        // 检查会话是否存在
        if (!sshTerminalService.sessionExists(terminalSessionId)) {
            log.warn("[executeCommand] 终端会话不存在: {}", terminalSessionId);
            Map<String, Object> result = Map.of(
                    "success", false,
                    "output", "SSH 终端会话不存在或已关闭: " + terminalSessionId,
                    "command", command
            );
            publishToolEvent(terminalSessionId, toolInvocationId, "response", result);
            return result;
        }

        // 危险命令检测
        if (DANGEROUS_PATTERN.matcher(command).find()) {
            Map<String, Object> result = Map.of(
                    "success", false,
                    "output", "⚠️ 危险命令被拦截: " + command + "\n该命令可能导致系统损坏或数据丢失。如确需执行，请手动在终端操作。",
                    "command", command
            );
            publishToolEvent(terminalSessionId, toolInvocationId, "response", result);
            return result;
        }

        try {
            log.info("SSH 执行命令: session={}, command={}", terminalSessionId, command);

            // 执行命令
            String output = sshTerminalService.executeCommand(terminalSessionId, command);

            log.info("SSH 命令执行完成: outputLength={}, output={}",
                    output.length(), output.length() > 300 ? output.substring(0, 300) + "..." : output);

            // 分析输出，判断是否成功
            boolean success = isExecutionSuccessful(output);

            Map<String, Object> result = new java.util.HashMap<>();
            result.put("command", command);
            result.put("output", output);
            result.put("success", success);

            if (!success) {
                result.put("suggestion", analyzeError(output));
            }

            publishToolEvent(terminalSessionId, toolInvocationId, "response", result);

            return result;

        } catch (IllegalStateException e) {
            // SSH 终端连接断开，给出明确的重连提示让 AI 引导用户重新连接
            log.warn("SSH 终端连接断开: session={}, command={}, reason={}", terminalSessionId, command, e.getMessage());
            Map<String, Object> result = Map.of(
                    "success", false,
                    "output", "SSH 终端连接已断开: " + e.getMessage() + "。请提示用户在终端面板重新连接 SSH，然后重新打开终端会话后再执行命令。",
                    "command", command
            );
            publishToolEvent(terminalSessionId, toolInvocationId, "response", result);
            return result;
        } catch (Exception e) {
            log.error("SSH 命令执行异常: session={}, command={}", terminalSessionId, command, e);
            Map<String, Object> result = Map.of(
                    "success", false,
                    "output", "命令执行异常: " + e.getMessage(),
                    "command", command
            );
            publishToolEvent(terminalSessionId, toolInvocationId, "response", result);
            return result;
        }
    }

    public static String currentValue() {
        return currentTerminalSession.get();
    }

    /**
     * 发布 SSH 工具的合成调用/响应事件。
     * <p>
     * SSH 工具的执行结果不一定会作为父 Runner 的原始 functionResponse 返回，
     * 因此这里构造标准 ADK Event，并按终端会话投递给当前 SSE 监听器。
     */
    private void publishToolEvent(
            String terminalSessionId,
            String toolInvocationId,
            String phase,
            Object payload) {
        if (terminalSessionId == null || terminalSessionId.isBlank()) {
            return;
        }
        String author = currentSourceAgent.get();
        Content content = "call".equals(phase)
                ? Content.fromParts(Part.fromFunctionCall(
                "executeCommand", Map.of("command", payload)))
                : Content.fromParts(Part.fromFunctionResponse(
                "executeCommand", (Map<String, Object>) payload));
        Event event = Event.builder()
                .id(Event.generateEventId())
                .invocationId(toolInvocationId)
                .author(author != null && !author.isBlank() ? author : "executeCommand")
                .content(content)
                .build();
        agentEventPublisher.publishToTerminal(terminalSessionId, event, true);
    }

    /**
     * 判断命令执行是否成功
     */
    private boolean isExecutionSuccessful(String output) {
        if (output == null || output.isEmpty()) {
            return true;
        }

        String lowerOutput = output.toLowerCase();
        String[] errorIndicators = {
                "command not found", "no such file or directory", "permission denied",
                "operation not permitted", "cannot find", "error:", "failed",
                "fatal:", "unable to", "connection refused", "network is unreachable"
        };

        for (String indicator : errorIndicators) {
            if (lowerOutput.contains(indicator)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 分析错误并提供解决建议
     */
    private String analyzeError(String output) {
        if (output == null) return null;

        String lowerOutput = output.toLowerCase();

        if (lowerOutput.contains("command not found")) {
            return "命令不存在。可能原因：命令拼写错误、软件未安装、或命令不在 PATH 中。建议检查命令名称或安装对应软件包。";
        }
        if (lowerOutput.contains("permission denied")) {
            return "权限不足。建议使用 sudo 提升权限，或检查文件/目录权限。";
        }
        if (lowerOutput.contains("no such file or directory")) {
            return "文件或目录不存在。建议检查路径是否正确，或使用绝对路径。";
        }
        if (lowerOutput.contains("connection refused") || lowerOutput.contains("network is unreachable")) {
            return "网络连接问题。建议检查网络连接、确认目标服务是否运行、检查防火墙设置。";
        }
        return "执行失败，请检查命令和输出信息。";
    }

}
