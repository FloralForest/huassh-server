package cn.bugstack.ai.domain.agent.service.armory.matter.tools;

import com.google.adk.tools.ToolContext;
import cn.bugstack.ai.types.security.Access;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 业务会话与 SSH 终端会话的运行时绑定。
 * <p>
 * ADK 子 Runner 的工具调用可能运行在不同线程，且部分版本不会注入 ToolContext，
 * 因此派发子 Agent 前必须通过显式上下文恢复终端绑定。
 */
public final class SshSessionContextRegistry {

    /** 子 Runner 只接收服务端写入的租约；失效或缺失时拒绝执行，不回退到全局用户。 */
    public static Access.Actor actor(ToolContext context) {
        if (context != null && context.state().get("accessLease") instanceof String lease) return Access.lease(lease);
        return Access.require();
    }

    /** 子任务的记忆按真实账号和父对话派生，不能共用固定的 subagent-user。 */
    public static String childUser(Access.Actor actor, String parentSessionId) {
        if (parentSessionId == null || parentSessionId.isBlank()) throw new SecurityException("缺少父会话");
        return Access.as(actor, () -> Access.chatUser("child:" + parentSessionId));
    }

    /**
     * 按业务会话保存 SSH 终端绑定，供子 Agent 在线程切换后恢复执行环境。
     */
    private static final Map<String, String> SESSION_TERMINALS = new ConcurrentHashMap<>();

    /**
     * 最近一次发起流式请求使用的终端，仅作为无法关联业务会话时的最后兜底。
     */
    private static volatile String activeTerminalSessionId;

    private SshSessionContextRegistry() {
    }

    /**
     * 建立或更新业务会话到 SSH 终端的绑定；空 ID 会被忽略以保护映射有效性。
     */
    public static void bind(String sessionId, String terminalSessionId) {
        if (sessionId != null && !sessionId.isBlank() && terminalSessionId != null && !terminalSessionId.isBlank()) {
            SESSION_TERMINALS.put(sessionId, terminalSessionId);
        }
    }

    /**
     * 查询业务会话绑定的 SSH 终端；不存在时返回空 Optional。
     */
    public static Optional<String> get(String sessionId) {
        return Optional.ofNullable(SESSION_TERMINALS.get(sessionId));
    }

    public static void unbind(String sessionId) { if (sessionId != null) SESSION_TERMINALS.remove(sessionId); }

    /**
     * 仅当当前进程存在唯一业务会话绑定时返回该终端，用于保守兜底。
     */
    public static Optional<String> only() {
        return SESSION_TERMINALS.size() == 1
                ? Optional.ofNullable(SESSION_TERMINALS.values().iterator().next())
                : Optional.empty();
    }

    /**
     * 记录最近一次流式请求使用的 SSH 终端。
     */
    public static void setActive(String terminalSessionId) {
        activeTerminalSessionId = terminalSessionId;
    }

    /**
     * 查询最近一次流式请求使用的 SSH 终端；不存在时返回空 Optional。
     */
    public static Optional<String> active() {
        return Optional.ofNullable(activeTerminalSessionId);
    }

    /**
     * 只从 ToolContext 及其业务会话绑定解析 SSH；没有明确上下文就返回空。
     */
    public static String resolve(ToolContext toolContext) {
        if (toolContext != null) {
            if (toolContext.state().get("terminalSessionId") instanceof String stateValue && !stateValue.isBlank()) {
                return stateValue;
            }
            String boundValue = get(toolContext.sessionId()).orElse(null);
            if (boundValue != null) {
                return boundValue;
            }
        }
        // 没有明确业务上下文就拒绝解析，不能借用其他对话的“最近终端”。
        return null;
    }
}
