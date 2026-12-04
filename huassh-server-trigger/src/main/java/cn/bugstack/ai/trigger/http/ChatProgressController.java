package cn.bugstack.ai.trigger.http;

import cn.bugstack.ai.types.security.Access;

import cn.bugstack.ai.api.dto.ChatRequestDTO;
import cn.bugstack.ai.domain.agent.service.IChatService;
import cn.bugstack.ai.types.exception.AppException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@RestController
@RequestMapping("/api/v1")
public class ChatProgressController {
    private static final MediaType NDJSON = new MediaType("application", "x-ndjson", StandardCharsets.UTF_8);
    private final IChatService chatService;
    private final ThreadPoolExecutor executor;
    private final ObjectMapper objectMapper;

    public ChatProgressController(IChatService chatService,
                                  @Qualifier("threadPoolExecutor") ThreadPoolExecutor executor,
                                  ObjectMapper objectMapper) {
        this.chatService = chatService;
        this.executor = executor;
        this.objectMapper = objectMapper;
    }

    @PostMapping(value = "/chat_progress", produces = "application/x-ndjson")
    public ResponseEntity<ResponseBodyEmitter> chatProgress(@RequestBody ChatRequestDTO request) {
        var actor = Access.require();
        request.setUserId(Access.chatUser(request.getUserId()));
        chatService.requireSession(request.getAgentId(), request.getUserId(), request.getSessionId());
        // 独立接口，不改变旧 chat JSON 或 chat_stream SSE 的格式和超时。
        ResponseBodyEmitter emitter = new ResponseBodyEmitter(16 * 60_000L);
        AtomicBoolean closed = new AtomicBoolean();
        Thread requestThread = Thread.currentThread();
        FutureTask<Void> task = new FutureTask<>(() -> {
            // 业务池仍用原策略；CallerRuns 饱和时不能让 MVC 线程等待整轮绘图。
            if (Thread.currentThread() == requestThread) fail(emitter, closed);
            else Access.run(actor, () -> run(request, emitter, closed));
            return null;
        });
        Runnable cancel = () -> {
            if (closed.compareAndSet(false, true)) task.cancel(true);
        };
        emitter.onTimeout(() -> { cancel.run(); emitter.complete(); });
        emitter.onError(error -> cancel.run());
        emitter.onCompletion(cancel);
        try {
            if (executor.isShutdown()
                    || executor.getRejectedExecutionHandler() instanceof ThreadPoolExecutor.DiscardPolicy
                    || executor.getRejectedExecutionHandler() instanceof ThreadPoolExecutor.DiscardOldestPolicy) {
                throw new RejectedExecutionException();
            }
            executor.execute(task);
            // CallerRunsPolicy 在 shutdown 竞争时会静默丢弃；此接口明确收尾。
            if (executor.isShutdown() && !task.isDone()) {
                task.cancel(true);
                fail(emitter, closed);
            }
        } catch (RejectedExecutionException ignored) {
            fail(emitter, closed);
        }
        return ResponseEntity.ok().contentType(NDJSON)
                .header("Cache-Control", "no-store")
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    private void fail(ResponseBodyEmitter emitter, AtomicBoolean closed) {
        if (closed.get()) return;
        try {
            send(emitter, closed, Map.of("kind", "error", "code", "execution_failed"));
        } finally {
            if (closed.compareAndSet(false, true)) emitter.complete();
        }
    }

    private void run(ChatRequestDTO request, ResponseBodyEmitter emitter, AtomicBoolean closed) {
        try {
            List<String> messages = chatService.handleMessageWithProgress(
                    request.getAgentId(), request.getUserId(), request.getSessionId(), request.getMessage(),
                    () -> send(emitter, closed, Map.of("kind", "accepted")),
                    stage -> send(emitter, closed, Map.of("kind", "stage", "id", stage.id(),
                            "stage", stage.stage(), "status", stage.status())));
            if (messages.isEmpty()) {
                send(emitter, closed, Map.of("kind", "error", "code", "empty_reply"));
            } else {
                send(emitter, closed, Map.of("kind", "result", "content", String.join("\n", messages)));
            }
        } catch (UncheckedIOException ignored) {
            // 浏览器取消只停止本地等待，不承诺远端模型一定立即终止。
        } catch (RuntimeException error) {
            if (!closed.get()) {
                boolean expired = error instanceof AppException app
                        && "会话不存在或已失效，请新建对话".equals(app.getInfo());
                if (!expired) log.warn("绘图进度请求失败，异常类型：{}", error.getClass().getSimpleName());
                try {
                    // 只返回稳定错误码，不能回传上游 URL、模型 Key 或 MCP 认证信息。
                    send(emitter, closed, Map.of("kind", "error", "code",
                            expired ? "session_expired" : "execution_failed"));
                } catch (UncheckedIOException ignored) {
                    // 已断开的浏览器无需再次写入。
                }
            }
        } finally {
            if (closed.compareAndSet(false, true)) emitter.complete();
        }
    }

    private void send(ResponseBodyEmitter emitter, AtomicBoolean closed, Map<String, Object> payload) {
        Access.require(); // 租约在退出/过期后失效，不再把后台结果交给旧页面。
        if (closed.get()) throw new UncheckedIOException(new IOException("Progress connection closed"));
        try {
            synchronized (emitter) {
                emitter.send(objectMapper.writeValueAsString(payload) + "\n", NDJSON);
            }
        } catch (IOException | IllegalStateException error) {
            throw new UncheckedIOException(new IOException("Cannot send progress", error));
        }
    }
}
