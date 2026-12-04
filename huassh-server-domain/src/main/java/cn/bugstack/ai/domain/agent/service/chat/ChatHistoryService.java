package cn.bugstack.ai.domain.agent.service.chat;

import cn.bugstack.ai.domain.agent.adapter.repository.IChatHistoryRepository;
import cn.bugstack.ai.domain.agent.model.entity.ChatMessageEntity;
import cn.bugstack.ai.domain.agent.model.entity.ChatSessionEntity;
import com.google.adk.events.Event;
import com.google.adk.runner.Runner;
import com.google.adk.sessions.Session;
import com.google.genai.types.Content;
import com.google.genai.types.Part;
import io.reactivex.rxjava3.core.Flowable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** ADK 工作台的持久正文归档；运行期上下文仍使用现有轻量 Session。 */
@Service
public class ChatHistoryService {
    private final IChatHistoryRepository repository;
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    public ChatHistoryService(IChatHistoryRepository repository) { this.repository = repository; }
    public record Page(List<ChatMessageEntity> messages, boolean hasMore, String nextBeforeId) { }

    public static void id(String value) {
        if (value == null || value.isBlank() || value.length() > 64 || value.chars().anyMatch(c -> Character.isISOControl(c)))
            throw new IllegalArgumentException("聊天身份或会话编号无效。");
    }
    public ChatSessionEntity requireOwner(String agentId, String userId, String sessionId) {
        id(agentId); id(userId); id(sessionId);
        ChatSessionEntity session;
        try { session = repository.findSession(agentId, userId, sessionId); }
        catch (RuntimeException failure) { throw new IllegalStateException("读取聊天会话失败，请检查数据库服务。", failure); }
        if (session == null) throw new IllegalArgumentException("会话不存在或不属于当前聊天身份。");
        return session;
    }
    public List<ChatSessionEntity> sessions(String agentId, String userId, int limit) {
        id(agentId); id(userId);
        return repository.querySessionList(agentId, userId, Math.max(1, Math.min(limit, 100)));
    }
    public Page messages(String agentId, String userId, String sessionId, Long beforeId, int limit) {
        requireOwner(agentId, userId, sessionId);
        if (beforeId != null && beforeId <= 0) throw new IllegalArgumentException("历史消息游标无效。");
        int size = Math.max(1, Math.min(limit, 100));
        var rows = new ArrayList<>(repository.queryDisplayMessages(sessionId, beforeId, size + 1));
        boolean more = rows.size() > size;
        if (more) rows.remove(0);
        return new Page(List.copyOf(rows), more, more ? rows.get(0).getId().toString() : null);
    }

    public Session prepare(Runner runner, String agentId, String userId, String sessionId) {
        requireOwner(agentId, userId, sessionId);
        var runtime = runner.sessionService().getSession(runner.appName(), userId, sessionId, Optional.empty()).blockingGet();
        if (runtime != null) return runtime;
        // 重启后只恢复双方正文；绝不重放工具调用、命令或旧 terminalSessionId。
        List<ChatMessageEntity> rows;
        try { rows = repository.queryDisplayMessages(sessionId, null, 100); }
        catch (RuntimeException failure) { throw new IllegalStateException("恢复聊天历史失败，请检查数据库服务。", failure); }
        runtime = runner.sessionService().createSession(runner.appName(), userId, new ConcurrentHashMap<>(), sessionId).blockingGet();
        String role = null;
        StringBuilder text = new StringBuilder();
        try {
            for (var row : rows) {
                if (!row.getRole().equals(role) && !text.isEmpty()) {
                    replay(runner, runtime, role, text.toString()); text.setLength(0);
                }
                role = row.getRole(); text.append(row.getContent() == null ? "" : row.getContent());
            }
            if (!text.isEmpty()) replay(runner, runtime, role, text.toString());
            return runner.sessionService().getSession(runner.appName(), userId, sessionId, Optional.empty()).blockingGet();
        } catch (RuntimeException failure) {
            // 恢复失败不能留下空/半截内存快照，让下一次重试误以为上下文已经完整。
            runner.sessionService().deleteSession(runner.appName(), userId, sessionId).blockingAwait();
            throw failure;
        }
    }
    private void replay(Runner runner, Session session, String role, String text) {
        var event = Event.builder().author("user".equals(role) ? "user" : runner.agent().name())
                .content(Content.builder().role("user".equals(role) ? "user" : "model").parts(List.of(Part.fromText(text))).build()).build();
        runner.sessionService().appendEvent(session, event).blockingGet();
    }

    public Flowable<Event> archive(String agentId, String userId, String sessionId, String message, Runnable prepare, Supplier<Flowable<Event>> source) {
        return Flowable.defer(() -> {
            requireOwner(agentId, userId, sessionId);
            if (message == null || message.isBlank() || message.length() > 4000) throw new IllegalArgumentException("聊天内容无效。");
            if (!running.add(sessionId)) throw new IllegalStateException("该会话仍在回复，请稍后重试。");
            try {
                // 冷启动恢复必须早于本轮 user 落库，否则同一个问题会被回放两次。
                prepare.run();
                save(sessionId, "user", message);
                try { repository.updateSessionTitle(sessionId, message.replaceAll("[\\r\\n\\t]", " ").substring(0, Math.min(64, message.length()))); }
                catch (RuntimeException failure) { throw new IllegalStateException("聊天标题保存失败，请检查数据库服务。", failure); }
                StringBuilder reply = new StringBuilder();
                return source.get().doOnNext(event -> {
                    var content = event.content().orElse(null);
                    if (content == null || "user".equals(content.role().orElse(""))) return;
                    String text = content.parts().orElse(List.of()).stream()
                            .filter(part -> part.functionCall().isEmpty() && part.functionResponse().isEmpty())
                            .map(part -> part.text().orElse("")).collect(java.util.stream.Collectors.joining());
                    if (text.isBlank() || reply.toString().equals(text)) return;
                    if (text.startsWith(reply.toString())) { reply.setLength(0); reply.append(text); }
                    else reply.append(text);
                    if (reply.length() > 250000) throw new IllegalStateException("智能体回复超出归档长度限制。");
                }).doOnComplete(() -> { if (!reply.isEmpty()) save(sessionId, "assistant", reply.toString()); })
                        .doFinally(() -> running.remove(sessionId));
            } catch (RuntimeException exception) { running.remove(sessionId); throw exception; }
        });
    }
    private void save(String sessionId, String role, String text) {
        var parts = new ArrayList<ChatMessageEntity>();
        // 现有 MySQL TEXT 按字节限长；按码点拆段，避免中文/emoji 超长或切断代理对。
        for (int offset = 0; offset < text.length();) {
            int end = text.offsetByCodePoints(offset, Math.min(12000, text.codePointCount(offset, text.length())));
            String part = text.substring(offset, end);
            parts.add(ChatMessageEntity.builder().sessionId(sessionId).role(role).content(part)
                    .priority("MEDIUM").tokenCount(Math.max(1, part.length() / 2)).build());
            offset = end;
        }
        try {
            if (parts.size() == 1) repository.saveMessage(parts.get(0));
            else if (!parts.isEmpty()) repository.saveMessages(parts);
        } catch (RuntimeException failure) { throw new IllegalStateException("聊天内容保存失败，请检查数据库服务。", failure); }
    }
}
