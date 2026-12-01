package cn.bugstack.ai.test.domain.trigger;

import cn.bugstack.ai.domain.agent.service.IChatService;
import cn.bugstack.ai.domain.agent.service.armory.matter.tools.SshExecuteAdkTool;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.entity.TerminalSessionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.AuthTypeEnum;
import cn.bugstack.ai.domain.ssh.service.ISshConnectionService;
import cn.bugstack.ai.domain.ssh.service.ISshTerminalService;
import com.google.adk.events.Event;
import io.reactivex.rxjava3.core.Flowable;
import lombok.extern.slf4j.Slf4j;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit4.SpringRunner;

import javax.annotation.Resource;
import java.io.Console;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

/**
 * SSH Agent MVP 测试
 * <p>
 * 最小可用版本：启动后自动连接服务器，在控制台输入自然语言指令，
 * AI Agent 自动调用 executeCommand 工具执行 SSH 命令，并返回分析结果。
 * <p>
 * 使用与 SshSessionPortManualTest 相同的环境变量，密码运行时输入。
 */
@Slf4j
@RunWith(SpringRunner.class)
@SpringBootTest
public class SshAgentMvpTest {

    // Agent 配置（对应 ssh-agent.yml 中的 agent-id）
    private static final String AGENT_ID = "100000";
    private static final String USER_ID = "mvp-hua";
    // =================================================================

    @Resource
    private ISshConnectionService sshConnectionService;

    @Resource
    private ISshTerminalService sshTerminalService;

    @Resource
    private IChatService chatService;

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
        // 与手动 SSH 测试共用现有配置，密码不写在源码里。
        String sshHost = requiredEnv("SSH_TEST_HOST");
        String sshUser = requiredEnv("SSH_TEST_USER");
        int sshPort = Integer.parseInt(System.getenv().getOrDefault("SSH_TEST_PORT", "22").trim());
        String password = readPassword();
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("SSH 密码不能为空");
        }

        log.info("========== MVP 初始化开始 ==========");

        // 1. 创建 SSH 连接记录
        SshConnectionEntity connEntity = SshConnectionEntity.builder()
                .connectionName("MVP测试连接")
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

        // 2. 用创建连接时的用户 ID 建立 SSH 连接。
        boolean connected = sshConnectionService.connect(USER_ID, connectionId);
        if (!connected) {
            throw new RuntimeException("SSH 连接失败，请检查 host/port/账号/密码");
        }
        log.info("2. SSH 连接成功 host={}:{}", sshHost, sshPort);

        // 3. 打开终端会话
        TerminalSessionEntity terminal = sshTerminalService.openTerminal(connectionId, 120, 24);
        terminalSessionId = terminal.getSessionId();
        log.info("3. 终端会话已打开 terminalSessionId={}", terminalSessionId);

        // 4. 创建 AI 对话会话
        chatSessionId = chatService.createSession(AGENT_ID, USER_ID);
        log.info("4. AI 对话会话已创建 chatSessionId={}", chatSessionId);

        // 5. 绑定终端会话到 ThreadLocal（核心！executeCommand 工具从这里取 terminalSessionId）
        SshExecuteAdkTool.setCurrentTerminalSession(terminalSessionId);
        log.info("5. ThreadLocal 已绑定终端会话");

        log.info("========== MVP 初始化完成，可以开始对话了 ==========\n");
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("请设置 " + name);
        }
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
        // IDEA 下没有 Console 时，密码和后续对话共用一个输入流读取器。
        if (consoleInput == null) {
            consoleInput = new Scanner(System.in, StandardCharsets.UTF_8);
        }
        return consoleInput;
    }

    /**
     * 交互式对话：在控制台输入自然语言，AI Agent 执行命令并返回结果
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

                System.out.print("AI > ");
                Flowable<Event> events = chatService.handleMessageStream(
                        AGENT_ID, USER_ID, chatSessionId, input, terminalSessionId);

                StringBuilder fullContent = new StringBuilder();
                events.blockingForEach(event -> {
                    String text = event.stringifyContent();
                    if (!text.isEmpty()) {
                        System.out.print(text);
                        fullContent.append(text);
                    }
                });
                System.out.println(); // 换行

            } catch (Exception e) {
                log.error("对话异常", e);
                System.out.println("出错: " + e.getMessage());
            }
        }

    }

    /**
     * 单次对话测试：不交互，直接执行一条指令看结果
     */
    @Test
    public void test_singleChat() {
        SshExecuteAdkTool.setCurrentTerminalSession(terminalSessionId);

        String message = "查看服务器系统信息，包括操作系统版本、CPU、内存";
        log.info("发送消息: {}", message);

        Flowable<Event> events = chatService.handleMessageStream(
                AGENT_ID, USER_ID, chatSessionId, message, terminalSessionId);

        System.out.print("\nAI > ");
        events.blockingForEach(event -> {
            String text = event.stringifyContent();
            if (!text.isEmpty()) {
                System.out.print(text);
            }
        });
        System.out.println();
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
