package cn.bugstack.ai.trigger.http;

import cn.bugstack.ai.types.security.Access;

import cn.bugstack.ai.api.IAgentService;
import cn.bugstack.ai.api.dto.*;
import cn.bugstack.ai.api.response.Response;
import cn.bugstack.ai.domain.agent.model.valobj.AiAgentConfigTableVO;
import cn.bugstack.ai.domain.agent.service.event.AgentEventPublisher;
import cn.bugstack.ai.domain.agent.service.IChatService;
import cn.bugstack.ai.domain.agent.service.armory.matter.tools.SshExecuteAdkTool;
import cn.bugstack.ai.domain.agent.service.armory.matter.tools.SshSessionContextRegistry;
import cn.bugstack.ai.types.enums.ResponseCode;
import cn.bugstack.ai.types.exception.AppException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.adk.events.Event;
import com.google.adk.events.EventActions;
import com.google.genai.types.Content;
import com.google.genai.types.FunctionCall;
import com.google.genai.types.FunctionResponse;
import io.reactivex.rxjava3.core.Flowable;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import javax.annotation.Resource;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Slf4j
@RestController
@RequestMapping("/api/v1/")
public class AgentServiceController implements IAgentService {

    @Resource
    private IChatService chatService;

    @Resource
    private SshExecuteAdkTool sshExecuteAdkTool;

    /**
     * ReAct UI 实时可视化事件发布器。
     * <p>
     * ADK 原始事件只能沿当前 Runner 返回，而子 Agent、批量派发和 SSH 工具可能在独立 Runner/线程中执行。
     * 这里通过发布器把这些“嵌套事件”重新挂回当前 SSE 流，前端即可看到完整的工具调用与子 Agent 执行过程。
     */
    @Resource
    private AgentEventPublisher agentEventPublisher;

    @RequestMapping(value = "query_ai_agent_config_list", method = RequestMethod.GET)
    @Override
    public Response<List<AiAgentConfigResponseDTO>> queryAiAgentConfigList() {
        try {
            log.info("查询智能体配置列表");

            List<AiAgentConfigTableVO.Agent> agentConfigs = chatService.queryAiAgentConfigList();

            List<AiAgentConfigResponseDTO> responseDTOS = agentConfigs.stream().map(agentConfig -> {
                AiAgentConfigResponseDTO responseDTO = new AiAgentConfigResponseDTO();
                responseDTO.setAgentId(agentConfig.getAgentId());
                responseDTO.setAgentName(agentConfig.getAgentName());
                responseDTO.setAgentDesc(agentConfig.getAgentDesc());
                responseDTO.setRequiresTerminal(chatService.requiresTerminal(agentConfig.getAgentId()));
                return responseDTO;
            }).collect(Collectors.toList());

            return Response.<List<AiAgentConfigResponseDTO>>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(responseDTOS)
                    .build();

        } catch (AppException e) {
            log.error("查询智能体配置列表异常", e);
            return Response.<List<AiAgentConfigResponseDTO>>builder()
                    .code(e.getCode())
                    .info(e.getInfo())
                    .build();
        } catch (Exception e) {
            log.error("查询智能体配置列表失败", e);
            return Response.<List<AiAgentConfigResponseDTO>>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(ResponseCode.UN_ERROR.getInfo())
                    .build();
        }
    }

    @RequestMapping(value = "create_session", method = RequestMethod.POST)
    @Override
    public Response<CreateSessionResponseDTO> createSession(@RequestBody CreateSessionRequestDTO requestDTO) {
        requestDTO.setUserId(Access.chatUser(requestDTO.getUserId()));
        try {
            log.info("创建会话 agentId:{} userId:{}", requestDTO.getAgentId(), requestDTO.getUserId());
            String sessionId = requestDTO.isNewSession()
                    ? chatService.createSession(requestDTO.getAgentId(), requestDTO.getUserId(), true)
                    : chatService.createSession(requestDTO.getAgentId(), requestDTO.getUserId());

            CreateSessionResponseDTO responseDTO = new CreateSessionResponseDTO();
            responseDTO.setSessionId(sessionId);

            return Response.<CreateSessionResponseDTO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(responseDTO)
                    .build();
        } catch (AppException e) {
            log.error("查询智能体配置列表异常", e);
            return Response.<CreateSessionResponseDTO>builder()
                    .code(e.getCode())
                    .info(e.getInfo())
                    .build();
        } catch (Exception e) {
            log.error("创建会话失败 agentId:{} userId:{}", requestDTO.getAgentId(), requestDTO.getUserId(), e);
            return Response.<CreateSessionResponseDTO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(ResponseCode.UN_ERROR.getInfo())
                    .build();
        }
    }

    // 创建是写操作，不保留绕过 POST/CSRF 的旧 GET 路由。
    public Response<CreateSessionResponseDTO> createSession(@RequestParam("agentId") String agentId, @RequestParam("userId") String userId) {
        CreateSessionRequestDTO requestDTO = new CreateSessionRequestDTO();
        requestDTO.setAgentId(agentId);
        requestDTO.setUserId(userId);
        return createSession(requestDTO);
    }

    @RequestMapping(value = "chat", method = RequestMethod.POST)
    @Override
    public Response<ChatResponseDTO> chat(@RequestBody ChatRequestDTO requestDTO) {
        requestDTO.setUserId(Access.chatUser(requestDTO.getUserId()));
        try {
            log.info("智能体对话 agentId:{} userId:{}", requestDTO.getAgentId(), requestDTO.getUserId());
            String sessionId = requestDTO.getSessionId();
            if (sessionId == null || sessionId.isEmpty()) {
                sessionId = chatService.createSession(requestDTO.getAgentId(), requestDTO.getUserId());
            }

            chatService.requireSession(requestDTO.getAgentId(), requestDTO.getUserId(), sessionId);
            List<String> messages = chatService.handleMessage(requestDTO.getAgentId(), requestDTO.getUserId(), sessionId, requestDTO.getMessage());

            ChatResponseDTO responseDTO = new ChatResponseDTO();
            responseDTO.setContent(String.join("\n", messages));

            return Response.<ChatResponseDTO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(responseDTO)
                    .build();
        } catch (AppException e) {
            log.error("智能体对话异常", e);
            return Response.<ChatResponseDTO>builder()
                    .code(e.getCode())
                    .info(e.getInfo())
                    .build();
        } catch (Exception e) {
            log.error("智能体对话败 agentId:{} userId:{}", requestDTO.getAgentId(), requestDTO.getUserId(), e);
            return Response.<ChatResponseDTO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(ResponseCode.UN_ERROR.getInfo())
                    .build();
        }
    }

    /**
     * AI 流式事件接口；你现在看到的 trigger 层接口里的逻辑比较多，而后续 case 的加入，在架构设计上，就是来分摊 trigger 层对于逻辑编排的压力的。让 trigger 的 http 处理更为简洁，只是入参、出参的处理，以及异常的封装。
     */
    @RequestMapping(value = "chat_stream", method = RequestMethod.POST, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Override
    public ResponseBodyEmitter chatStream(@RequestBody ChatRequestDTO requestDTO) {
        var actor = Access.require();
        requestDTO.setUserId(Access.chatUser(requestDTO.getUserId()));
        try {
            log.info("MVP 流式对话 agentId:{} userId:{} sessionId:{} terminalSessionId:{} message:{}",
                    requestDTO.getAgentId(), requestDTO.getUserId(), requestDTO.getSessionId(),
                    requestDTO.getTerminalSessionId(), requestDTO.getMessage());

            String sessionId = requestDTO.getSessionId();
            if (sessionId == null || sessionId.isEmpty()) {
                sessionId = chatService.createSession(requestDTO.getAgentId(), requestDTO.getUserId());
            }

            SseEmitter emitter = createSseEmitter(10 * 60 * 1000L);

            // 问答即使被篡改请求附带终端，也必须在进入异步线程和监听器注册前去掉。
            String terminalSessionId = chatService.resolveTerminal(requestDTO.getAgentId(), requestDTO.getTerminalSessionId());

            String finalSessionId = sessionId;
            // 验证必须早于 bind/register，防止别人用你的 sessionId 替换事件监听器。
            chatService.requireSession(requestDTO.getAgentId(), requestDTO.getUserId(), finalSessionId);
            chatService.bindTerminalSession(finalSessionId, terminalSessionId);
            new Thread(() -> Access.run(actor, () -> {
                ObjectMapper objectMapper = new ObjectMapper();
                java.util.concurrent.atomic.AtomicBoolean streaming = new java.util.concurrent.atomic.AtomicBoolean(true);
                Thread heartbeatThread = new Thread(() -> {
                    try {
                        while (streaming.get()) {
                            Thread.sleep(15000);
                            try {
                                synchronized (emitter) {
                                    emitter.send(SseEmitter.event().comment("heartbeat"));
                                }
                            } catch (Exception e) {
                                break;
                            }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }, "sse-heartbeat-" + finalSessionId);
                heartbeatThread.setDaemon(true);
                heartbeatThread.start();

                // 维护三类清理集合：父 invocation、业务 session 和 SSH terminal，避免请求结束后残留监听器。
                Set<String> registeredInvocationIds = ConcurrentHashMap.newKeySet();
                Set<String> registeredSessionIds = ConcurrentHashMap.newKeySet();
                Set<String> registeredTerminalIds = ConcurrentHashMap.newKeySet();
                try {
                    Flowable<Event> events = chatService.handleMessageStream(
                            requestDTO.getAgentId(),
                            requestDTO.getUserId(),
                            finalSessionId,
                            requestDTO.getMessage(),
                            terminalSessionId
                    );

                    StringBuilder textAccumulator = new StringBuilder();
                    AtomicInteger stepCounter = new AtomicInteger(0);
                    AtomicInteger toolCounter = new AtomicInteger(0);
                    Set<String> emittedToolCalls = new LinkedHashSet<>();
                    Set<String> emittedToolResults = new LinkedHashSet<>();
                    Set<String> emittedStateKeys = new LinkedHashSet<>();
                    // 工具响应可能不携带 callId，按 invocation + 工具名排队以便与前面的调用事件配对。
                    Map<String, Deque<String>> pendingToolCalls = new HashMap<>();
                    // 父子事件可能由不同线程同时到达；统一使用同一把锁，保证 SSE 顺序和去重集合的一致性。
                    Object streamLock = new Object();
                    String[] stopReason = {"completed"};

                    // 使用 AtomicReference 让消费者能够递归登记更深层的子 Agent invocation。
                    AtomicReference<Consumer<AgentEventPublisher.PublishedEvent>> nestedEventConsumerRef = new AtomicReference<>();
                    Consumer<AgentEventPublisher.PublishedEvent> nestedEventConsumer = publishedEvent -> {
                        synchronized (streamLock) {
                            try {
                                Access.lease(actor.lease());
                                Event nestedEvent = publishedEvent.event();
                                registerInvocationListener(
                                        nestedEvent,
                                        agentEventPublisher,
                                        registeredInvocationIds,
                                        nestedEventConsumerRef.get());
                                processToolEvents(
                                        emitter,
                                        objectMapper,
                                        nestedEvent,
                                        true,
                                        toolCounter,
                                        emittedToolCalls,
                                        emittedToolResults,
                                        emittedStateKeys,
                                        pendingToolCalls);
                            } catch (Exception exception) {
                                log.warn("嵌套 Agent 工具事件发送异常: {}", exception.getMessage());
                            }
                        }
                    };
                    nestedEventConsumerRef.set(nestedEventConsumer);
                    agentEventPublisher.registerSession(finalSessionId, nestedEventConsumer);
                    registeredSessionIds.add(finalSessionId);
                    if (terminalSessionId != null && !terminalSessionId.isBlank()) {
                        agentEventPublisher.registerTerminal(terminalSessionId, nestedEventConsumer);
                        registeredTerminalIds.add(terminalSessionId);
                    }

                    Map<String, Object> readyEvent = createBaseEvent("status", null);
                    readyEvent.put("stage", "thinking");
                    readyEvent.put("content", "已连接 WaLiSSH 智能体，正在分析请求...");
                    readyEvent.put("sessionId", finalSessionId);
                    sendJsonEvent(emitter, objectMapper, readyEvent);

                    events.blockingForEach(event -> {
                        synchronized (streamLock) {
                            try {
                                registerInvocationListener(
                                        event,
                                        agentEventPublisher,
                                        registeredInvocationIds,
                                        nestedEventConsumerRef.get());
                                processToolEvents(
                                        emitter,
                                        objectMapper,
                                        event,
                                        false,
                                        toolCounter,
                                        emittedToolCalls,
                                        emittedToolResults,
                                        emittedStateKeys,
                                        pendingToolCalls);

                                EventActions actions = event.actions();
                                if (actions != null && actions.endOfAgent()) {
                                    stopReason[0] = "finish";
                                }

                                if (event.finishReason().isPresent()) {
                                    stopReason[0] = event.finishReason().get().toString().toLowerCase();
                                }

                                String eventText = extractTextContent(event);
                                if (!eventText.isBlank()) {
                                    String textDelta = appendTextDelta(textAccumulator, eventText);
                                    if (!textDelta.isBlank()) {
                                        Map<String, Object> textEvent = createBaseEvent("text", event);
                                        textEvent.put("stage", "responding");
                                        textEvent.put("content", textDelta);
                                        sendJsonEvent(emitter, objectMapper, textEvent);
                                    }
                                }

                                if (event.turnComplete().orElse(false)) {
                                    int currentStep = stepCounter.incrementAndGet();
                                    boolean shouldContinue = !event.finalResponse() && (actions == null || !actions.endOfAgent());

                                    Map<String, Object> roundEndEvent = createBaseEvent("round_end", event);
                                    roundEndEvent.put("stage", shouldContinue ? "thinking" : "responding");
                                    roundEndEvent.put("content", shouldContinue
                                            ? "第 " + currentStep + " 步完成，继续分析中..."
                                            : "执行步骤完成，正在整理最终答案...");

                                    Map<String, Object> stepInfo = new LinkedHashMap<>();
                                    stepInfo.put("currentStep", currentStep);
                                    stepInfo.put("maxSteps", 0);
                                    stepInfo.put("shouldContinue", shouldContinue);
                                    stepInfo.put("totalToolCalls", Math.max(toolCounter.get(), emittedToolCalls.size()));

                                    roundEndEvent.put("stepInfo", stepInfo);
                                    sendJsonEvent(emitter, objectMapper, roundEndEvent);
                                }

                            } catch (Exception ex) {
                                log.warn("SSE 发送异常: {}", ex.getMessage());
                            }
                        }
                    });

                    if (stepCounter.get() == 0 && (!textAccumulator.isEmpty() || !emittedToolCalls.isEmpty() || !emittedToolResults.isEmpty())) {
                        int currentStep = stepCounter.incrementAndGet();

                        Map<String, Object> roundEndEvent = createBaseEvent("round_end", null);
                        roundEndEvent.put("stage", "responding");
                        roundEndEvent.put("content", "执行步骤完成，正在整理最终答案...");

                        Map<String, Object> stepInfo = new LinkedHashMap<>();
                        stepInfo.put("currentStep", currentStep);
                        stepInfo.put("maxSteps", 0);
                        stepInfo.put("shouldContinue", false);
                        stepInfo.put("totalToolCalls", Math.max(toolCounter.get(), emittedToolCalls.size()));

                        roundEndEvent.put("stepInfo", stepInfo);
                        sendJsonEvent(emitter, objectMapper, roundEndEvent);
                    }

                    Map<String, Object> doneEvent = createBaseEvent("done", null);
                    doneEvent.put("stage", "completed");
                    doneEvent.put("content", textAccumulator.toString());
                    doneEvent.put("fullText", textAccumulator.toString());
                    doneEvent.put("totalSteps", stepCounter.get());
                    doneEvent.put("totalToolCalls", Math.max(toolCounter.get(), emittedToolCalls.size()));
                    doneEvent.put("stopReason", stopReason[0]);
                    sendJsonEvent(emitter, objectMapper, doneEvent);

                    emitter.complete();
                    log.info("MVP 流式对话完成 sessionId={}", finalSessionId);

                } catch (Exception e) {
                    log.error("MVP 流式对话异常", e);
                    try {
                        Map<String, Object> errorEvent = createBaseEvent("error", null);
                        errorEvent.put("stage", "error");
                        errorEvent.put("content", e.getMessage());
                        errorEvent.put("stopReason", "error");
                        sendJsonEvent(emitter, objectMapper, errorEvent);
                    } catch (Exception ignored) {
                    }
                    emitter.completeWithError(e);
                } finally {
                    registeredInvocationIds.forEach(agentEventPublisher::unregister);
                    registeredSessionIds.forEach(agentEventPublisher::unregisterSession);
                    registeredTerminalIds.forEach(agentEventPublisher::unregisterTerminal);
                    streaming.set(false);
                    heartbeatThread.interrupt();
                    SshExecuteAdkTool.clearCurrentTerminalSession();
                }
            }), "mvp-stream-" + sessionId).start();

            return emitter;

        } catch (Exception e) {
            log.error("MVP 流式对话初始化失败", e);
            SseEmitter emitter = createSseEmitter(30_000L);
            emitter.completeWithError(e);
            return emitter;
        }
    }

    /**
     * 将结构化事件序列化为 SSE/Emitter 两种输出格式，并串行化写入。
     * <p>
     * 嵌套 Agent 和心跳线程都可能写同一个 emitter；同步块避免事件字节交叉或响应已提交时产生竞态。
     */
    private void sendJsonEvent(ResponseBodyEmitter emitter, ObjectMapper objectMapper, Map<String, Object> payload) throws Exception {
        String body = objectMapper.writeValueAsString(payload);
        String eventName = String.valueOf(payload.getOrDefault("event", "message"));

        synchronized (emitter) {
            if (emitter instanceof SseEmitter sseEmitter) {
                sseEmitter.send(SseEmitter.event()
                        .name(eventName)
                        .data(body, MediaType.APPLICATION_JSON));
                return;
            }

            emitter.send(body + "\n");
        }
    }

    /**
     * 首次观察到 invocation 时登记监听器，使该 invocation 后续产生的子事件回流到当前 SSE 请求。
     * registeredInvocationIds 用于去重，防止同一 invocation 在多个事件中重复注册。
     */
    private void registerInvocationListener(
            Event event,
            AgentEventPublisher publisher,
            Set<String> registeredInvocationIds,
            Consumer<AgentEventPublisher.PublishedEvent> listener) {
        if (event == null || listener == null) {
            return;
        }

        String invocationId = event.invocationId();
        if (invocationId == null || invocationId.isBlank() || !registeredInvocationIds.add(invocationId)) {
            return;
        }
        publisher.register(invocationId, listener);
    }

    /**
     * 解析一个 ADK 事件中的工具调用、工具响应和 stateDelta，并转换为前端可消费的 SSE 事件。
     * <p>
     * nested=true 时为子 Agent 事件增加来源标识和展示前缀；各集合负责处理 ADK 重复投递的事件。
     */
    private void processToolEvents(
            ResponseBodyEmitter emitter,
            ObjectMapper objectMapper,
            Event event,
            boolean nested,
            AtomicInteger toolCounter,
            Set<String> emittedToolCalls,
            Set<String> emittedToolResults,
            Set<String> emittedStateKeys,
            Map<String, Deque<String>> pendingToolCalls) throws Exception {
        if (event == null) {
            return;
        }

        String scope = event.invocationId();
        if (scope == null || scope.isBlank()) {
            scope = nested ? "nested" : "root";
        }
        String displayPrefix = nested ? "nested_" + shortInvocationId(scope) + "_" : "";

        for (FunctionCall functionCall : event.functionCalls()) {
            String toolName = functionCall.name().orElse("unknown_tool");
            String rawToolCallId = functionCall.id().orElse(null);
            if (rawToolCallId == null || rawToolCallId.isBlank()) {
                rawToolCallId = "call_" + toolCounter.incrementAndGet();
            }
            String toolCallId = displayPrefix + rawToolCallId;
            if (!emittedToolCalls.add(toolCallId)) {
                continue;
            }

            pendingToolCalls.computeIfAbsent(scope + "|" + toolName, ignored -> new ArrayDeque<>())
                    .addLast(toolCallId);

            Map<String, Object> toolCallEvent = createBaseEvent("tool_call", event);
            decorateNestedEvent(toolCallEvent, event, nested);
            toolCallEvent.put("stage", "tool_running");
            toolCallEvent.put("toolCallId", toolCallId);
            toolCallEvent.put("toolName", toolName);
            toolCallEvent.put("toolArgs", stringifyValue(functionCall.args().orElse(Map.of()), objectMapper));
            toolCallEvent.put("status", "running");
            toolCallEvent.put("content", "正在执行工具：" + toolName);
            toolCallEvent.put("totalToolCalls", Math.max(toolCounter.get(), emittedToolCalls.size()));
            sendJsonEvent(emitter, objectMapper, toolCallEvent);
        }

        for (FunctionResponse functionResponse : event.functionResponses()) {
            String toolName = functionResponse.name().orElse("unknown_tool");
            String rawToolCallId = functionResponse.id().orElse(null);
            if (rawToolCallId != null && rawToolCallId.isBlank()) {
                rawToolCallId = null;
            }
            String queueKey = scope + "|" + toolName;
            Deque<String> toolCallIds = pendingToolCalls.get(queueKey);
            String toolCallId = rawToolCallId == null
                    ? (toolCallIds == null || toolCallIds.isEmpty()
                    ? displayPrefix + "result_" + toolCounter.incrementAndGet()
                    : toolCallIds.removeFirst())
                    : displayPrefix + rawToolCallId;
            String dedupeKey = toolCallId + ":" + toolName;
            if (!emittedToolResults.add(dedupeKey)) {
                continue;
            }

            boolean error = isToolResponseError(functionResponse);
            Map<String, Object> toolResultEvent = createBaseEvent("tool_result", event);
            decorateNestedEvent(toolResultEvent, event, nested);
            toolResultEvent.put("stage", error ? "error" : "thinking");
            toolResultEvent.put("toolCallId", toolCallId);
            toolResultEvent.put("toolName", toolName);
            toolResultEvent.put("content", extractToolResponseContent(functionResponse, objectMapper));
            toolResultEvent.put("status", error ? "error" : "success");
            toolResultEvent.put("totalToolCalls", Math.max(toolCounter.get(), emittedToolCalls.size()));
            sendJsonEvent(emitter, objectMapper, toolResultEvent);
        }

        EventActions actions = event.actions();
        if (actions != null && !actions.stateDelta().isEmpty() && event.functionResponses().isEmpty()) {
            for (Map.Entry<String, Object> entry : actions.stateDelta().entrySet()) {
                // 内部授权和路由状态不是对话内容，不能通过 SSE 暴露给页面。
                if (Set.of("accessLease", "terminalSessionId").contains(entry.getKey())) continue;
                String stateKey = scope + "|" + entry.getKey();
                if ("REMOVED".equals(entry.getValue()) || !emittedStateKeys.add(stateKey)) {
                    continue;
                }

                String resultContent = extractStateDeltaContent(entry.getValue(), objectMapper);
                Map<String, Object> stateEvent = createBaseEvent("status", event);
                decorateNestedEvent(stateEvent, event, nested);
                stateEvent.put("stage", "thinking");
                stateEvent.put("content", resultContent);
                stateEvent.put("stateKey", entry.getKey());
                sendJsonEvent(emitter, objectMapper, stateEvent);
            }
        }
    }

    /**
     * 为嵌套 Agent 事件增加前端展示所需的来源元数据，根 Agent 事件保持原有结构。
     */
    private void decorateNestedEvent(Map<String, Object> payload, Event event, boolean nested) {
        if (!nested) {
            return;
        }
        payload.put("nested", true);
        if (event.author() != null && !event.author().isBlank()) {
            payload.put("sourceAgent", event.author());
        }
    }

    /**
     * 截短 invocationId，仅用于嵌套事件的展示前缀，避免把完整内部标识暴露给 UI。
     */
    private String shortInvocationId(String invocationId) {
        return invocationId.length() <= 8 ? invocationId : invocationId.substring(0, 8);
    }

    private SseEmitter createSseEmitter(long timeout) {
        return new SseEmitter(timeout) {
            @Override
            protected void extendResponse(ServerHttpResponse outputMessage) {
                super.extendResponse(outputMessage);
                outputMessage.getHeaders().set("Cache-Control", "no-cache, no-transform");
                outputMessage.getHeaders().set("X-Accel-Buffering", "no");
                outputMessage.getHeaders().set("Connection", "keep-alive");
            }
        };
    }

    private Map<String, Object> createBaseEvent(String eventName, Event event) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", eventName);
        payload.put("timestamp", System.currentTimeMillis());
        if (event == null) {
            return payload;
        }

        if (event.author() != null && !event.author().isBlank()) {
            payload.put("author", event.author());
        }
        event.branch().ifPresent(branch -> payload.put("branch", branch));
        event.modelVersion().ifPresent(modelVersion -> payload.put("modelVersion", modelVersion));
        event.partial().ifPresent(partial -> payload.put("partial", partial));
        return payload;
    }

    private String extractTextContent(Event event) {
        return event.content()
                .flatMap(Content::parts)
                .stream()
                .flatMap(List::stream)
                .flatMap(part -> part.text().stream())
                .collect(Collectors.joining());
    }

    /**
     * 将 ADK 逐步返回的累计文本转换为增量文本，避免前端重复追加已展示内容。
     */
    private String appendTextDelta(StringBuilder textAccumulator, String eventText) {
        String currentText = textAccumulator.toString();
        if (eventText.equals(currentText)) {
            return "";
        }
        if (eventText.startsWith(currentText)) {
            String textDelta = eventText.substring(currentText.length());
            textAccumulator.append(textDelta);
            return textDelta;
        }
        textAccumulator.append(eventText);
        return eventText;
    }

    private boolean isToolResponseError(FunctionResponse functionResponse) {
        return functionResponse.response()
                .map(response -> (response.containsKey("error") && response.get("error") != null)
                        || Boolean.FALSE.equals(response.get("success")))
                .orElse(false);
    }

    private String extractToolResponseContent(FunctionResponse functionResponse, ObjectMapper objectMapper) {
        Map<String, Object> response = functionResponse.response().orElse(Map.of());
        if (response.isEmpty()) {
            return "";
        }

        Object error = response.get("error");
        if (error != null) {
            return stringifyValue(error, objectMapper);
        }

        Object output = response.containsKey("output") ? response.get("output") : response;
        return stringifyValue(output, objectMapper);
    }

    private String stringifyValue(Object value, ObjectMapper objectMapper) {
        if (value == null) {
            return "";
        }
        if (value instanceof String) {
            return (String) value;
        }

        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }

    private String extractStateDeltaContent(Object stateValue, ObjectMapper objectMapper) {
        if (stateValue instanceof Map<?, ?> stateMap) {
            Object output = stateMap.containsKey("output") ? stateMap.get("output") : stateValue;
            return stringifyValue(output, objectMapper);
        }

        String resultContent = stateValue != null ? stateValue.toString() : "";
        if (resultContent.startsWith("\"") && resultContent.endsWith("\"") && resultContent.length() > 1) {
            return resultContent.substring(1, resultContent.length() - 1);
        }
        return resultContent;
    }

    private boolean isStateDeltaError(Object stateValue, String resultContent) {
        if (stateValue instanceof Map<?, ?> stateMap) {
            if (Boolean.FALSE.equals(stateMap.get("success"))) {
                return true;
            }
            if (stateMap.get("error") != null) {
                return true;
            }
        }

        if (resultContent == null || resultContent.isBlank()) {
            return false;
        }

        String lowerContent = resultContent.toLowerCase();
        return lowerContent.contains("未绑定 ssh 终端会话")
                || lowerContent.contains("终端会话不存在")
                || lowerContent.contains("已关闭")
                || lowerContent.contains("命令执行异常")
                || lowerContent.contains("danger")
                || lowerContent.contains("error")
                || lowerContent.contains("failed");
    }

}
