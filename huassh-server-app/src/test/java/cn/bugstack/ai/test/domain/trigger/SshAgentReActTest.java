package cn.bugstack.ai.test.domain.trigger;

import cn.bugstack.ai.api.dto.ChatRequestDTO;
import cn.bugstack.ai.api.dto.ReActResultDTO;
import cn.bugstack.ai.cases.IAIAgentReActServiceCase;
import cn.bugstack.ai.domain.agent.service.IChatService;
import cn.bugstack.ai.domain.agent.service.armory.matter.tools.SshExecuteAdkTool;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.entity.TerminalSessionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.AuthTypeEnum;
import cn.bugstack.ai.domain.ssh.service.ISshConnectionService;
import cn.bugstack.ai.domain.ssh.service.ISshTerminalService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.context.junit4.SpringRunner;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

import javax.annotation.Resource;
import java.io.Console;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SSH Agent ReAct 真实链路测试
 * <p>
 * 与 SshAgentMvpTest 类连接 SSH 服务器，但测试 ReAct 执行模型。
 * <p>
 * ReAct 模式：AI 思考 → 调用工具（executeCommand）→ 分析结果 → 继续思考 → ...
 * 直至给出最终回答。
 * <p>
 * 与 MVP、手动 SSH 测试一样读取 SSH_TEST_HOST、SSH_TEST_PORT、SSH_TEST_USER，密码运行时输入。
 * 测试创建的连接记录真实入库，不回滚、不删除。
 */
@Slf4j
@RunWith(SpringRunner.class)
@SpringBootTest
public class SshAgentReActTest {

    private static final String AGENT_ID = "100000";
    private static final String USER_ID = "react-hua";
    // =================================================================

    @Resource
    private ISshConnectionService sshConnectionService;

    @Resource
    private ISshTerminalService sshTerminalService;

    @Resource
    private IChatService chatService;

    @Resource
    private IAIAgentReActServiceCase reactServiceCase;

    /** 连接ID（createConnection 后自动生成） */
    private String connectionId;
    /** 终端会话ID（openTerminal 后自动生成） */
    private String terminalSessionId;
    /** 对话会话ID（createSession 后自动生成） */
    private String chatSessionId;
    private Scanner consoleInput;

    /**
     * 初始化：创建连接 → 建立SSH → 打开终端 → 创建对话会话 → 绑定ThreadLocal
     */
    @Before
    public void init() {
        // 不另建凭据文件；与已有测试共用环境变量和控制台输入方式。
        String sshHost = requiredEnv("SSH_TEST_HOST");
        String sshUser = requiredEnv("SSH_TEST_USER");
        int sshPort = Integer.parseInt(System.getenv().getOrDefault("SSH_TEST_PORT", "22").trim());
        assertTrue("SSH_TEST_PORT 必须在 1～65535 之间", sshPort > 0 && sshPort <= 65535);
        String password = readPassword();
        assertTrue("SSH 密码不能为空", password != null && !password.isBlank());
        log.info("========== ReAct Test 初始化开始 ==========");

        // 1. 创建 SSH 连接记录
        SshConnectionEntity connEntity = SshConnectionEntity.builder()
                .connectionName("ReAct测试连接")
                .host(sshHost)
                .port(sshPort)
                .username(sshUser)
                .authType(AuthTypeEnum.PASSWORD)
                .password(password)
                .userId(USER_ID)
                .build();

        SshConnectionConfigEntity configEntity = SshConnectionConfigEntity.builder()
                .connectTimeout(15)
                .keepaliveInterval(30)
                .build();

        sshConnectionService.createConnection(connEntity, configEntity);
        connectionId = connEntity.getConnectionId();
        log.info("1. 连接记录创建成功 connectionId={}", connectionId);

        // 2. 建立 SSH 连接
        boolean connected = sshConnectionService.connect(USER_ID, connectionId);
        if (!connected) {
            throw new RuntimeException("SSH 连接失败/port/账号/密码");
        }
        log.info("2. SSH 连接成功 host={}:{}", sshHost, sshPort);

        // 3. 打开终端会话
        TerminalSessionEntity terminal = sshTerminalService.openTerminal(connectionId, 120, 24);
        terminalSessionId = terminal.getSessionId();
        log.info("3. 终端打开 terminalSessionId={}", terminalSessionId);

        // 4. 创建 AI 对话会话（ADK Runner 需要 sessionId 管理对话状态）
        chatSessionId = chatService.createSession(AGENT_ID, USER_ID);
        log.info("4. AI 对话会话已创建 chatSessionId={}", chatSessionId);

        // 5. 绑定终端会话到 ThreadLocal（核心！executeCommand 工具从这里取 terminalSessionId）
        SshExecuteAdkTool.setCurrentTerminalSession(terminalSessionId);
        log.info("5. ThreadLocal 已绑定终端会话");

        log.info("========== ReAct Test 初始化完成，可以开始对话了 ==========\n");
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("请设置 " + name);
        return value.trim();
    }

    private String readPassword() {
        Console console = System.console();
        if (console != null) {
            char[] password = console.readPassword("请输入云服务器密码: ");
            return password == null ? null : new String(password);
        }
        System.out.print("请输入云服务器密码: ");
        return consoleInput().nextLine();
    }

    private Scanner consoleInput() {
        // IDEA 没有 Console 时复用同一个 Scanner，不关闭 JVM 共用的 System.in。
        if (consoleInput == null) consoleInput = new Scanner(System.in, StandardCharsets.UTF_8);
        return consoleInput;
    }

    /**
     * 交互式 ReAct 对话：在控制台输入自然语言，AI Agent 通过 ReAct 模式执行命令并返回结果
     * <p>
     * 使用同步 chat() 方法，等待 ReAct 循环完成后返回最终结果。
     * <p>
     * 运行后在控制台输入：
     * - "查看服务器系统信息"
     * - "检查 docker 是否安装"
     * - "查看磁盘和内存使用情况"
     * - "exit" 退出
     */
    @Test
    public void test_ai_shell() {
        Scanner scanner = consoleInput();

        while (true) {
            System.out.print("\n你 > ");
            if (!scanner.hasNextLine()) break;
            String input = scanner.nextLine().trim();

            if ("exit".equalsIgnoreCase(input) || "quit".equalsIgnoreCase(input)) {
                System.out.println("再见！");
                break;
            }

            if (input.isEmpty()) {
                continue;
            }

            try {
                // 每次对话前重新绑定 ThreadLocal（防止异步线程丢失）
                SshExecuteAdkTool.setCurrentTerminalSession(terminalSessionId);

                // 构建 ReAct 请求
                ChatRequestDTO requestDTO = new ChatRequestDTO();
                requestDTO.setAgentId(AGENT_ID);
                requestDTO.setUserId(USER_ID);
                requestDTO.setSessionId(chatSessionId);
                requestDTO.setMessage(input);
                requestDTO.setTerminalSessionId(terminalSessionId);

                System.out.print("\nAI > ");
                // 同步调用，等待 ReAct 循环完成
                String result = reactServiceCase.chat(requestDTO);
                System.out.println(result);

            } catch (Exception e) {
                log.error("对话异常", e);
                System.out.println("出错: " + e.getMessage());
            }
        }

    }

    /**
     * 单次 ReAct 对话测试：不交互，直接执行一条指令看结果
     * <p>
     * 使用同步 chat() 方法。
     */
    @Test
    public void test_singleChat() {
        SshExecuteAdkTool.setCurrentTerminalSession(terminalSessionId);

        String message = "查看服务器系统信息，包括操作系统版本、CPU、内存";
        log.info("发送消息: {}", message);

        ChatRequestDTO requestDTO = new ChatRequestDTO();
        requestDTO.setAgentId(AGENT_ID);
        requestDTO.setUserId(USER_ID);
        requestDTO.setSessionId(chatSessionId);
        requestDTO.setMessage(message);
        requestDTO.setTerminalSessionId(terminalSessionId);

        System.out.print("\nAI > ");
        String result = reactServiceCase.chat(requestDTO);
        System.out.println(result);
        assertTrue("ReAct 没有返回最终回复", result != null && !result.isBlank());
        assertFalse("ReAct 执行失败：" + result, result.startsWith("Error:"));
    }

    /**
     * 流式 ReAct 对话测试：通过 SSE 接收逐步输出
     * <p>
     * 使用 MVC 接收 chatStream() 响应，完成后打印并校验文本、工具及最终结果事件。
     */
    @Test
    public void test_streamChat() throws Exception {
        SshExecuteAdkTool.setCurrentTerminalSession(terminalSessionId);

        String message = "检查 docker 是否安装，如果没有安装请帮我安装";
        log.info("发送消息: {}", message);

        ChatRequestDTO requestDTO = new ChatRequestDTO();
        requestDTO.setAgentId(AGENT_ID);
        requestDTO.setUserId(USER_ID);
        requestDTO.setSessionId(chatSessionId);
        requestDTO.setMessage(message);
        requestDTO.setTerminalSessionId(terminalSessionId);

        String body = receiveStream(reactServiceCase, requestDTO, TimeUnit.MINUTES.toMillis(3));
        ObjectMapper mapper = new ObjectMapper();
        ReActResultDTO result = null;
        for (String line : body.split("\\R")) {
            if (line.isBlank()) continue;
            var event = mapper.readTree(line);
            System.out.println("ReAct > " + line);
            assertNotEquals("ReAct 返回错误事件", "error", event.path("event").asText());
            if ("done".equals(event.path("event").asText())) {
                // 2-3 的 done.content 是序列化后的 ReActResultDTO，不是普通回复文本。
                result = mapper.readValue(event.path("content").asText(), ReActResultDTO.class);
            }
        }
        assertNotNull("未收到 ReAct 完成事件", result);
        assertNull("ReAct 最终结果包含错误", result.getError());
        assertNotEquals("ReAct 异常结束", "error", result.getStopReason());
        log.info("流式对话结束，步数={}，工具调用={}，停止原因={}",
                result.getTotalSteps(), result.getTotalToolCalls(), result.getStopReason());
    }

    static String receiveStream(IAIAgentReActServiceCase service, ChatRequestDTO dto, long timeoutMs) throws Exception {
        // Emitter 必须由 MVC 安装响应处理器；仅直接调用并等待 onCompletion 无法消费响应。
        // standalone MVC 不加载 Boot 的 UTF-8 转换器，需显式设置，避免中文变成问号。
        var mvc = MockMvcBuilders.standaloneSetup(new StreamController(service))
                .setMessageConverters(new StringHttpMessageConverter(StandardCharsets.UTF_8),
                        new MappingJackson2HttpMessageConverter()).build();
        var pending = mvc.perform(post("/test/react-stream").contentType(MediaType.APPLICATION_JSON)
                        .content(new ObjectMapper().writeValueAsBytes(dto)))
                .andExpect(request().asyncStarted()).andReturn();
        pending.getAsyncResult(timeoutMs);
        return mvc.perform(asyncDispatch(pending)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    // 仅供本测试的 MockMvc 使用，不参与 Spring Boot 组件扫描，也不新增生产接口。
    @TestComponent
    @RestController
    public static class StreamController {
        private final IAIAgentReActServiceCase service;

        public StreamController(IAIAgentReActServiceCase service) {
            this.service = service;
        }

        @PostMapping(value = "/test/react-stream", produces = "application/x-ndjson;charset=UTF-8")
        public ResponseBodyEmitter stream(@RequestBody ChatRequestDTO dto) {
            return service.chatStream(dto);
        }
    }

    /**
     * 直接测试 SSH 命令执行（不经过 AI，验证 SSH 链路是否通）
     */
    @Test
    public void test_directCommand() {
        log.info("直接执行 SSH 命令测试（不经过 AI）");

        String[] commands = {
                "whoami",
                "hostname",
                "uname -a",
                "df -h",
                "free -m"
        };

        for (String cmd : commands) {
            System.out.println("\n--- 执行: " + cmd + " ---");
            String output = sshTerminalService.executeCommand(terminalSessionId, cmd);
            System.out.println(output);
        }
    }

}
