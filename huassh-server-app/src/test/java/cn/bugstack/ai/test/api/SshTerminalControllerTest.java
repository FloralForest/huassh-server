package cn.bugstack.ai.test.api;

import cn.bugstack.ai.domain.ssh.model.entity.TerminalSessionEntity;
import cn.bugstack.ai.domain.ssh.service.ISshTerminalService;
import cn.bugstack.ai.trigger.http.SshTerminalController;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringRunner;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@RunWith(SpringRunner.class)
@WebAppConfiguration
@ActiveProfiles("dev")
@ContextConfiguration(classes = SshTerminalControllerTest.WebConfig.class)
public class SshTerminalControllerTest {
    private static final String BASE = "/api/v1/ssh/terminal";
    private static final TerminalSessionEntity SESSION = TerminalSessionEntity.builder()
            .sessionId("shell-1").connectionId("ssh-1").build();

    @Autowired
    private ISshTerminalService service;
    @Autowired
    private WebApplicationContext context;
    private MockMvc mvc;

    @TestConfiguration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import(SshTerminalController.class)
    static class WebConfig {
        @Bean
        ISshTerminalService terminalService() {
            return mock(ISshTerminalService.class);
        }
    }

    @Before
    public void setup() {
        reset(service);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    public void openWriteResizeClose() throws Exception {
        when(service.openTerminal("ssh-1", 96, 26)).thenReturn(SESSION);
        when(service.readTerminal("shell-1")).thenReturn("登录成功\r\n");
        mvc.perform(post(BASE + "/open").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"connectionId\":\"ssh-1\",\"cols\":96,\"rows\":26}"))
                .andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data.sessionId").value("shell-1"))
                .andExpect(jsonPath("$.data.connectionId").value("ssh-1"))
                .andExpect(jsonPath("$.data.initialOutput").value("登录成功\r\n"));
        mvc.perform(post(BASE + "/write").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"shell-1\",\"input\":\"中文\\u0003\\r\"}"))
                .andExpect(jsonPath("$.code").value("0000"));
        verify(service).writeTerminal("shell-1", "中文\u0003\r");
        mvc.perform(post(BASE + "/resize").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"shell-1\",\"cols\":100,\"rows\":32}"))
                .andExpect(jsonPath("$.code").value("0000"));
        verify(service).resizeTerminal("shell-1", 100, 32);
        mvc.perform(post(BASE + "/close").param("sessionId", "shell-1"))
                .andExpect(jsonPath("$.code").value("0000"));
        verify(service).closeTerminal("shell-1");
    }

    @Test
    public void readFinalOutput() throws Exception {
        when(service.getTerminalSession("shell-1")).thenReturn(SESSION, SESSION, null);
        when(service.sessionExists("shell-1")).thenReturn(true, false);
        // 模拟 EOF 发生在第一次读缓冲区和判断是否关闭之间。
        when(service.readTerminal("shell-1")).thenReturn("首段", "末段", "尾部");
        mvc.perform(get(BASE + "/read").param("sessionId", "shell-1"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.output").value("首段"))
                .andExpect(jsonPath("$.data.closed").value(false));
        mvc.perform(get(BASE + "/read").param("sessionId", "shell-1"))
                .andExpect(jsonPath("$.data.output").value("末段尾部"))
                .andExpect(jsonPath("$.data.closed").value(true));
        mvc.perform(get(BASE + "/read").param("sessionId", "shell-1"))
                .andExpect(jsonPath("$.data.output").value(""))
                .andExpect(jsonPath("$.data.closed").value(true));
        verify(service).closeTerminal("shell-1");
    }

    @Test
    public void rejectExternalAccess() throws Exception {
        mvc.perform(post(BASE + "/close").param("sessionId", "shell-1").with(request -> {
                    request.setRemoteAddr("192.0.2.10");
                    return request;
                })).andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/read").param("sessionId", "shell-1").with(request -> {
                    request.setServerName("external.example");
                    return request;
                })).andExpect(status().isForbidden());
        mvc.perform(options(BASE + "/write").header("Origin", "https://example.org")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
        mvc.perform(options(BASE + "/write").header("Origin", "http://localhost:1420")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:1420"));
        verifyNoInteractions(service);
    }

    @Test
    public void rejectInvalidInput() throws Exception {
        mvc.perform(post(BASE + "/open").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"connectionId\":\"ssh-1\",\"cols\":0,\"rows\":25}"))
                .andExpect(jsonPath("$.code").value("0002"));
        mvc.perform(post(BASE + "/resize").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"shell-1\",\"cols\":90}"))
                .andExpect(jsonPath("$.code").value("0002"));
        mvc.perform(post(BASE + "/write").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"shell-1\"}"))
                .andExpect(jsonPath("$.code").value("0002"));
        verifyNoInteractions(service);
    }
}
