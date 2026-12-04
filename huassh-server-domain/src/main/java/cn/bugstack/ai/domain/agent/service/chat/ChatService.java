package cn.bugstack.ai.domain.agent.service.chat;

import cn.bugstack.ai.types.security.Access;

import cn.bugstack.ai.domain.agent.adapter.repository.IChatHistoryRepository;
import cn.bugstack.ai.domain.agent.model.entity.ChatCommandEntity;
import cn.bugstack.ai.domain.agent.model.entity.ChatMessageEntity;
import cn.bugstack.ai.domain.agent.model.entity.ChatSessionEntity;
import cn.bugstack.ai.domain.agent.model.valobj.AiAgentConfigTableVO;
import cn.bugstack.ai.domain.agent.model.valobj.AiAgentRegisterVO;
import cn.bugstack.ai.domain.agent.model.valobj.properties.AiAgentAutoConfigProperties;
import cn.bugstack.ai.domain.agent.model.valobj.dynamic.AgentExecutionContext;
import cn.bugstack.ai.domain.agent.service.IChatService;
import cn.bugstack.ai.domain.ssh.service.ISshTerminalService;
import cn.bugstack.ai.domain.agent.service.armory.factory.DefaultArmoryFactory;
import cn.bugstack.ai.domain.agent.service.armory.matter.tools.SshSessionContextRegistry;
import cn.bugstack.ai.domain.agent.service.armory.matter.tools.SshExecuteAdkTool;
import cn.bugstack.ai.types.enums.ResponseCode;
import cn.bugstack.ai.types.exception.AppException;
import com.google.adk.agents.RunConfig;
import com.google.adk.agents.LlmAgent;
import com.google.adk.events.Event;
import com.google.adk.runner.Runner;
import com.google.adk.runner.InMemoryRunner;
import com.google.adk.sessions.Session;
import com.google.genai.types.Content;
import com.google.genai.types.Part;
import io.reactivex.rxjava3.core.Flowable;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Slf4j
@Service
public class ChatService implements IChatService {

    private static final RunConfig STREAM_RUN_CONFIG = RunConfig.builder()
            .streamingMode(RunConfig.StreamingMode.SSE)
            .autoCreateSession(true)
            .build();

    private static final RunConfig WORKFLOW_RUN_CONFIG = RunConfig.builder().autoCreateSession(true).build();

    @Resource
    private DefaultArmoryFactory defaultArmoryFactory;

    @Resource
    private AiAgentAutoConfigProperties aiAgentAutoConfigProperties;

    @Resource
    private IChatHistoryRepository chatHistoryRepository;

    @Resource private ChatHistoryService chatHistoryService;
    @Resource private ISshTerminalService sshTerminalService;

    private final Map<String, String> userSessions = new ConcurrentHashMap<>();
    private record ProgressSession(String agentId, String userId, String sessionId) {}
    private final Set<ProgressSession> progressRuns = ConcurrentHashMap.newKeySet();
    /**
     * 业务会话到 SSH 终端会话的本地缓存。
     * <p>同时写入 {@link SshSessionContextRegistry}，用于子 Agent 在线程池中恢复终端上下文。</p>
     */
    private final Map<String, String> sessionTerminalContext = new ConcurrentHashMap<>();

    @Override
    public List<AiAgentConfigTableVO.Agent> queryAiAgentConfigList() {
        Map<String, AiAgentConfigTableVO> tables = aiAgentAutoConfigProperties.getTables();

        List<AiAgentConfigTableVO.Agent> agentList = new ArrayList<>();
        if (null != tables) {
            for (AiAgentConfigTableVO vo : tables.values()) {
                if (null != vo.getAgent()) {
                    agentList.add(vo.getAgent());
                }
            }
        }

        // 配置 Map 的迭代顺序不保证默认选择：现有 SSH 入口优先，独立绘图入口置后。
        agentList.sort(Comparator.comparingInt(agent -> "100000".equals(agent.getAgentId()) ? 0
                : "100004".equals(agent.getAgentId()) ? 2 : 1));
        return agentList;
    }

    @Override
    public String createSession(String agentId, String userId) {
        return createSession(agentId, userId, false);
    }

    @Override public boolean requiresTerminal(String agentId) {
        var tables = aiAgentAutoConfigProperties.getTables();
        if (tables != null) for (var table : tables.values()) {
            if (table.getAgent() != null && agentId.equals(table.getAgent().getAgentId())) return table.getModule().isSshToolsEnabled();
        }
        throw new IllegalArgumentException("智能体配置不存在。");
    }

    @Override public void requireSession(String agentId, String userId, String sessionId) {
        ChatHistoryService.id(agentId); ChatHistoryService.id(userId); ChatHistoryService.id(sessionId);
        var registered = defaultArmoryFactory.getAiAgentRegisterVO(agentId);
        if (registered == null) throw new SecurityException("会话不存在或无权访问");
        var runner = registered.getRunner();
        if (!(runner instanceof InMemoryRunner)) { chatHistoryService.requireOwner(agentId, userId, sessionId); return; }
        // 绘图 Runner 的 sessionService 同样按后端派生的账号范围查找，不能只凭 sessionId 继续会话。
        if (runner.sessionService().getSession(registered.getAppName(), userId, sessionId, Optional.empty()).blockingGet() == null)
            throw new SecurityException("会话不存在或无权访问");
    }

    @Override public String resolveTerminal(String agentId, String terminalSessionId) {
        if (!requiresTerminal(agentId)) return null;
        if (terminalSessionId == null || terminalSessionId.isBlank() || !sshTerminalService.sessionExists(terminalSessionId))
            throw new IllegalArgumentException("SSH 运维智能体需要当前有效的服务端终端，请先连接服务器。");
        return terminalSessionId;
    }

    @Override
    public String createSession(String agentId, String userId, boolean newSession) {
        ChatHistoryService.id(agentId); ChatHistoryService.id(userId);
        AiAgentRegisterVO aiAgentRegisterVO = defaultArmoryFactory.getAiAgentRegisterVO(agentId);

        if (null == aiAgentRegisterVO) {
            throw new AppException(ResponseCode.E0001.getCode());
        }

        String appName = aiAgentRegisterVO.getAppName();
        Runner runner = aiAgentRegisterVO.getRunner();
        String sessionKey = agentId + ":" + userId;

        // 绘图的新建对话必须真正隔离旧 XML；SSH 仍复用原来的默认会话。
        if (runner instanceof InMemoryRunner) {
            return runner.sessionService().createSession(appName, userId).blockingGet().id();
        }

        if (newSession) {
            Session created = runner.sessionService().createSession(appName, userId).blockingGet();
            try {
                // 工作台明确请求持久会话时，落库失败必须报错，不能返回一个刷新即丢的编号。
                chatHistoryRepository.saveSession(ChatSessionEntity.builder().id(created.id()).agentId(agentId).userId(userId)
                        .title("新会话").messageCount(0).build());
                return created.id();
            } catch (RuntimeException failure) {
                runner.sessionService().deleteSession(appName, userId, created.id()).blockingAwait();
                throw new IllegalStateException("聊天会话保存失败，请检查数据库服务。", failure);
            }
        }

        return userSessions.computeIfAbsent(sessionKey, key -> {
            Session session = runner.sessionService().createSession(appName, userId)
                    .blockingGet();

            // 会话元数据落库（2-8 新增）：try-catch 旁路写入，DB 写入失败不影响 ADK Session 创建。
            // 旁路原则：如果 DB 异常（如表不存在），只是 DB 里没有这条记录，不影响 Agent 正常运行。
            try {
                chatHistoryRepository.saveSession(ChatSessionEntity.builder()
                        .id(session.id())
                        .agentId(agentId)
                        .userId(userId)
                        .title("新会话")
                        .messageCount(0)
                        .build());
            } catch (Exception e) {
                log.error("保存会话元数据失败 sessionId={}", session.id(), e);
            }

            return session.id();
        });
    }

    /** 建立/更新业务会话与 SSH 终端会话的绑定关系（供后续消息流式处理时回填） */
    public void bindTerminalSession(String sessionId, String terminalSessionId) {
        if (sessionId != null && !sessionId.isBlank() && terminalSessionId != null && !terminalSessionId.isBlank()) {
            sessionTerminalContext.put(sessionId, terminalSessionId);
            SshSessionContextRegistry.bind(sessionId, terminalSessionId);
        }
    }

    /** 查询业务会话绑定的 SSH 终端会话 ID，未绑定时返回 Optional.empty() */
    public Optional<String> getTerminalSession(String sessionId) {
        return Optional.ofNullable(sessionTerminalContext.get(sessionId));
    }

    @Override
    public List<String> handleMessage(String agentId, String userId, String message) {

        AiAgentRegisterVO aiAgentRegisterVO = defaultArmoryFactory.getAiAgentRegisterVO(agentId);

        if (null == aiAgentRegisterVO) {
            throw new AppException(ResponseCode.E0001.getCode());
        }

        String sessionId = createSession(agentId, userId);

        return handleMessage(agentId, userId, sessionId, message);
    }

    @Override
    public List<String> handleMessage(String agentId, String userId, String sessionId, String message) {
        requireSession(agentId, userId, sessionId);

        AiAgentRegisterVO aiAgentRegisterVO = defaultArmoryFactory.getAiAgentRegisterVO(agentId);

        if (null == aiAgentRegisterVO) {
            throw new AppException(ResponseCode.E0001.getCode());
        }

        Runner runner = aiAgentRegisterVO.getRunner();

        Content userMsg = Content.fromParts(Part.fromText(message));
        var actor = attachLogin(runner, aiAgentRegisterVO.getAppName(), userId, sessionId);
        Flowable<Event> events = runner.runAsync(userId, sessionId, userMsg).doOnNext(event -> Access.lease(actor.lease()));

        return collectOutputs(aiAgentRegisterVO, events);
    }

    @Override
    public List<String> handleMessageWithProgress(String agentId, String userId, String sessionId, String message,
                                                  Runnable onAccepted, Consumer<ChatProgress> onProgress) {
        requireSession(agentId, userId, sessionId);
        requireProgressText(agentId, "agentId", 128);
        requireProgressText(userId, "userId", 128);
        requireProgressText(sessionId, "sessionId", 128);
        requireProgressText(message, "message", 4000);
        AiAgentRegisterVO registered;
        try {
            registered = defaultArmoryFactory.getAiAgentRegisterVO(agentId);
        } catch (NoSuchBeanDefinitionException ignored) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "智能体不存在");
        }
        if (registered == null) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "智能体不存在");
        }
        Session session = registered.getRunner().sessionService()
                .getSession(registered.getAppName(), userId, sessionId, Optional.empty()).blockingGet();
        if (session == null) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "会话不存在或已失效，请新建对话");
        }
        var actor = Access.require();
        session.state().put("accessLease", actor.lease());
        String author = registered.getResponseAgentName();
        if (author == null || author.isBlank()) {
            if (!(registered.getRunner().agent() instanceof LlmAgent)) {
                throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "进度接口要求工作流指定最终答复智能体");
            }
            author = registered.getRunner().agent().name();
        }
        ProgressSession key = new ProgressSession(agentId, userId, sessionId);
        if (!progressRuns.add(key)) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), "该会话正在处理请求");
        }
        try (ChatProgressObserver observer = new ChatProgressObserver(onProgress)) {
            onAccepted.run();
            Content userMsg = Content.fromParts(Part.fromText(message));
            String finalAuthor = author;
            // 只在 Runner 之后过滤；内部节点仍完整执行并更新状态，不能向页面发送其正文。
            return collectDisplayText(registered.getRunner().runAsync(userId, sessionId, userMsg, observer.config())
                    .doOnNext(event -> Access.lease(actor.lease()))
                    .filter(event -> finalAuthor.equals(event.author()) && event.finalResponse()));
        } finally {
            progressRuns.remove(key);
        }
    }

    private void requireProgressText(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), field + "不能为空");
        }
        if (value.length() > maxLength) {
            throw new AppException(ResponseCode.ILLEGAL_PARAMETER.getCode(), field + "超出长度限制");
        }
    }

    /** JSON 和旧 SSE 入口也要给异步工具提供真实登录租约，不能依赖 HTTP 线程。 */
    private Access.Actor attachLogin(Runner runner, String appName, String userId, String sessionId) {
        var actor = Access.require();
        var session = runner.sessionService().getSession(appName, userId, sessionId, Optional.empty()).blockingGet();
        if (session == null) throw new SecurityException("会话不存在或无权访问");
        session.state().put("accessLease", actor.lease());
        return actor;
    }

    private Flowable<Event> responseEvents(AiAgentRegisterVO registered, Flowable<Event> events) {
        String author = registered.getResponseAgentName();
        return author == null || author.isBlank() ? events
                : events.filter(event -> author.equals(event.author()) && event.finalResponse());
    }

    private RunConfig streamRunConfig(AiAgentRegisterVO registered) {
        // 绘图的状态键必须写入完整 JSON/XML，进度由 NDJSON 提供；不改变 SSH 的逐字 SSE。
        return registered.getResponseAgentName() == null || registered.getResponseAgentName().isBlank()
                ? STREAM_RUN_CONFIG : WORKFLOW_RUN_CONFIG;
    }

    private List<String> collectOutputs(AiAgentRegisterVO registered, Flowable<Event> events) {
        if (registered.getResponseAgentName() != null && !registered.getResponseAgentName().isBlank()) {
            return collectDisplayText(responseEvents(registered, events));
        }
        // 无新配置的现有 SSH/普通聊天保留原始事件返回行为。
        List<String> outputs = new ArrayList<>();
        events.blockingForEach(event -> outputs.add(event.stringifyContent()));
        return outputs;
    }

    private List<String> collectDisplayText(Flowable<Event> events) {
        List<String> outputs = new ArrayList<>();
        events.blockingForEach(event -> {
            if ("user".equals(event.author()) || event.partial().orElse(false)) return;
            event.content().ifPresent(content -> {
                String text = content.parts().orElse(List.of()).stream()
                        .filter(part -> !part.thought().orElse(false))
                        .map(part -> part.text().orElse(""))
                        .collect(Collectors.joining());
                if (!text.isBlank()) outputs.add(text);
            });
        });
        return outputs;
    }

    /**
     * 带执行上下文的消息处理：先把上下文中的 SSH 终端会话写入 ThreadLocal，
     * 使本轮对话（含子 Agent 派发）内的 SSH 工具复用该终端，再走标准消息处理。
     */
    public List<String> handleMessage(String agentId, String userId, String sessionId, String message,
                                      AgentExecutionContext context) {
        if (context != null && context.getTerminalSessionId() != null) {
            SshExecuteAdkTool.setCurrentTerminalSession(context.getTerminalSessionId());
        }
        return handleMessage(agentId, userId, sessionId, message);
    }

    @Override
    public Flowable<Event> handleMessageStream(String agentId, String userId, String sessionId, String message) {
        requireSession(agentId, userId, sessionId);
        AiAgentRegisterVO aiAgentRegisterVO = defaultArmoryFactory.getAiAgentRegisterVO(agentId);

        if (null == aiAgentRegisterVO) {
            throw new AppException(ResponseCode.E0001.getCode());
        }

        Runner runner = aiAgentRegisterVO.getRunner();

        Content userMsg = Content.fromParts(Part.fromText(message));
        var actor = attachLogin(runner, aiAgentRegisterVO.getAppName(), userId, sessionId);
        return responseEvents(aiAgentRegisterVO, runner.runAsync(userId, sessionId, userMsg, streamRunConfig(aiAgentRegisterVO)))
                .doOnNext(event -> Access.lease(actor.lease()));
    }

    @Override
    public Flowable<Event> handleMessageStream(String agentId, String userId, String sessionId, String message, String terminalSessionId) {
        AiAgentRegisterVO aiAgentRegisterVO = defaultArmoryFactory.getAiAgentRegisterVO(agentId);

        if (null == aiAgentRegisterVO) {
            throw new AppException(ResponseCode.E0001.getCode());
        }

        Runner runner = aiAgentRegisterVO.getRunner();
        String effectiveTerminal = resolveTerminal(agentId, terminalSessionId);
        var actor = Access.require();
        return chatHistoryService.archive(agentId, userId, sessionId, message, () -> {
            Session runtime = chatHistoryService.prepare(runner, agentId, userId, sessionId);
            runtime.state().put("accessLease", actor.lease());
            SshExecuteAdkTool.clearCurrentTerminalSession();
            runtime.state().remove("terminalSessionId");
            if (effectiveTerminal != null) {
                bindTerminalSession(sessionId, effectiveTerminal);
                runtime.state().put("terminalSessionId", effectiveTerminal);
                SshExecuteAdkTool.setCurrentTerminalSession(effectiveTerminal);
            } else {
                sessionTerminalContext.remove(sessionId);
                SshSessionContextRegistry.unbind(sessionId);
            }
        }, () -> responseEvents(aiAgentRegisterVO, runner.runAsync(userId, sessionId,
                    Content.fromParts(Part.fromText(message)), streamRunConfig(aiAgentRegisterVO)))
                    .doOnNext(event -> Access.lease(actor.lease()))
                    .doFinally(SshExecuteAdkTool::clearCurrentTerminalSession));
    }

    /**
     * 查询用户会话列表（2-8 新增）。
     * <p>
     * 为前端历史记录功能提供后端支撑，默认返回最多 20 条。
     *
     * @param agentId 智能体 ID
     * @param userId  用户 ID
     * @param limit   最大返回条数，≤0 时默认 20
     * @return 会话列表
     */
    @Override
    public List<ChatSessionEntity> querySessionList(String agentId, String userId, int limit) {
        return chatHistoryRepository.querySessionList(agentId, userId, limit > 0 ? limit : 20);
    }

    /**
     * 查询会话消息列表（2-8 新增）。
     * <p>
     * 为前端历史消息展示提供后端支撑，默认返回最多 100 条。
     *
     * @param sessionId 会话 ID
     * @param limit     最大返回条数，≤0 时默认 100
     * @return 消息列表（时间正序）
     */
    @Override
    public List<ChatMessageEntity> queryMessageList(String sessionId, int limit) {
        return chatHistoryRepository.queryMessageList(sessionId, limit > 0 ? limit : 100);
    }

    @Override
    public List<String> handleMessage(ChatCommandEntity chatCommandEntity) {
        AiAgentRegisterVO aiAgentRegisterVO = defaultArmoryFactory.getAiAgentRegisterVO(chatCommandEntity.getAgentId());

        if (null == aiAgentRegisterVO) {
            throw new AppException(ResponseCode.E0001.getCode());
        }

        List<Part> parts = new ArrayList<>();

        List<ChatCommandEntity.Content.Text> texts = chatCommandEntity.getTexts();
        if (null != texts && !texts.isEmpty()) {
            for (ChatCommandEntity.Content.Text text : texts) {
                parts.add(Part.fromText(text.getMessage()));
            }
        }

        List<ChatCommandEntity.Content.File> files = chatCommandEntity.getFiles();
        if (null != files && !files.isEmpty()) {
            for (ChatCommandEntity.Content.File file : files) {
                parts.add(Part.fromUri(file.getFileUri(), file.getMimeType()));
            }
        }

        List<ChatCommandEntity.Content.InlineData> inlineDatas = chatCommandEntity.getInlineDatas();
        if (null != inlineDatas && !inlineDatas.isEmpty()) {
            for (ChatCommandEntity.Content.InlineData inlineData : inlineDatas) {
                parts.add(Part.fromBytes(inlineData.getBytes(), inlineData.getMimeType()));
            }
        }

        Content content = Content.builder().role("user").parts(parts).build();

        // 获取运行体
        Runner runner = aiAgentRegisterVO.getRunner();

        Flowable<Event> events = runner.runAsync(chatCommandEntity.getUserId(), chatCommandEntity.getSessionId(), content);

        return collectOutputs(aiAgentRegisterVO, events);
    }

}
