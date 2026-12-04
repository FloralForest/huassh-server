package cn.bugstack.ai.domain.agent.service.armory.matter.tools;

import cn.bugstack.ai.types.security.Access;
import com.google.adk.models.LlmRequest;
import com.google.adk.sessions.Session;
import com.google.adk.sessions.State;
import com.google.adk.tools.BaseTool;
import com.google.adk.tools.ToolContext;
import com.google.genai.types.FunctionDeclaration;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** 为 Spring AI 的 null ToolContext 适配缺陷补齐每次请求独立的 ADK 上下文，不使用全局身份。 */
public final class SessionBoundAdkTool extends BaseTool {
    private final BaseTool delegate;
    private final ToolContext boundContext;

    public SessionBoundAdkTool(BaseTool delegate) { this(delegate, null); }
    private SessionBoundAdkTool(BaseTool delegate, ToolContext boundContext) {
        super(delegate.name(), delegate.description(), delegate.longRunning());
        this.delegate = delegate;
        this.boundContext = boundContext;
    }

    @Override public Optional<FunctionDeclaration> declaration() { return delegate.declaration(); }

    @Override public Completable processLlmRequest(LlmRequest.Builder request, ToolContext context) {
        return Completable.defer(() -> {
            // 共享的工具模板不保存会话；只替换当前请求中的工具实例，闭包随 Prompt 跨线程传递。
            var bound = new SessionBoundAdkTool(delegate, snapshot(context));
            return bound.registerRequest(request);
        });
    }

    private Completable registerRequest(LlmRequest.Builder request) {
        return super.processLlmRequest(request, boundContext);
    }

    private static ToolContext snapshot(ToolContext context) {
        if (context == null || !(context.state().get("accessLease") instanceof String lease))
            throw new IllegalStateException("缺少工具执行上下文，不是 SSH 未登录");
        var actor = Access.lease(lease);
        if (!context.userId().startsWith(actor.id() + ":")) throw new SecurityException("工具上下文不属于当前账号");
        // 固定本次身份和终端绑定，防止后续请求更换 Session.state 时影响已排队的旧调用。
        var original = context.invocationContext();
        var session = Session.builder(original.session().sessionKey()).state(new State(new HashMap<>(context.state()))).build();
        return ToolContext.builder(original.toBuilder().session(session).build()).build();
    }

    @Override public Single<Map<String, Object>> runAsync(Map<String, Object> args, ToolContext context) {
        return Single.defer(() -> {
            ToolContext effective = boundContext != null ? boundContext : snapshot(context);
            var actor = Access.lease((String) effective.state().get("accessLease"));
            // 旧直接执行代码可读本线程身份；后续异步代码必须继续使用显式 ToolContext。
            return Access.as(actor, () -> delegate.runAsync(args, effective))
                    .doOnSuccess(result -> Access.lease(actor.lease()));
        }).onErrorResumeNext(error -> {
            if (error instanceof SecurityException)
                return Single.just(Map.of("success", false, "errorCode", "application_login_expired",
                        "error", "本轮应用登录或工具权限已失效，请重新登录工作台；不是 SSH 认证失败。"));
            if (boundContext == null && context == null)
                return Single.just(Map.of("success", false, "errorCode", "execution_context_missing",
                        "error", "服务端工具调用上下文缺失，不是 SSH 未登录，请检查服务端调用链。"));
            return Single.error(error);
        });
    }
}
