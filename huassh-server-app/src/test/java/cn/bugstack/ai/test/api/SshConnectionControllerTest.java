package cn.bugstack.ai.test.api;

import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.AuthTypeEnum;
import cn.bugstack.ai.domain.ssh.model.valobj.ConnectionStatusEnum;
import cn.bugstack.ai.domain.ssh.service.ISshConnectionService;
import cn.bugstack.ai.trigger.http.SshConnectionController;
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

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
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
@ContextConfiguration(classes = SshConnectionControllerTest.WebConfig.class)
public class SshConnectionControllerTest {
    private static final String BASE = "/api/v1/ssh";
    @Autowired
    private ISshConnectionService service;
    @Autowired
    private WebApplicationContext context;
    private MockMvc mvc;

    @TestConfiguration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import(SshConnectionController.class)
    static class WebConfig {
        @Bean
        ISshConnectionService connectionService() {
            return mock(ISshConnectionService.class);
        }
    }

    @Before
    public void setup() {
        // 验证真实 HTTP 路由、跨域及序列化，不写 MySQL、不发起真实 SSH。
        reset(service);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    public void listAndDetail() throws Exception {
        var entity = SshConnectionEntity.builder().connectionId("test-id").connectionName("测试连接")
                .host("host.example").port(22).username("tester").authType(AuthTypeEnum.PASSWORD)
                .status(ConnectionStatusEnum.CONNECTED).password("fixture-password").userId("default").encrypted(1).build();
        when(service.getConnectionList("default")).thenReturn(List.of(entity));
        when(service.getConnection("default", "test-id")).thenReturn(entity);
        when(service.getConnectionConfig("default", "test-id")).thenReturn(SshConnectionConfigEntity.builder()
                .connectTimeout(25).knownHosts("fixture-host-key").build());
        mvc.perform(get(BASE + "/connection_list"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data[0].status").value(0))
                .andExpect(jsonPath("$.data[0].password").doesNotExist())
                // 元数据与 wali 对齐，认证凭据仍不返回。
                .andExpect(jsonPath("$.data[0].encrypted").value(1))
                .andExpect(jsonPath("$.data[0].userId").value("default"));
        mvc.perform(get(BASE + "/get_connection").param("connectionId", "test-id"))
                .andExpect(jsonPath("$.data.connectTimeout").value(25))
                .andExpect(jsonPath("$.data.knownHosts").doesNotExist())
                .andExpect(jsonPath("$.data.privateKey").doesNotExist());
    }

    @Test
    public void ownerAndOrigin() throws Exception {
        mvc.perform(get(BASE + "/connection_list").param("userId", "another-user"))
                .andExpect(jsonPath("$.code").value("0002"));
        mvc.perform(get(BASE + "/connection_list").with(request -> {
            request.setRemoteAddr("192.0.2.40");
            return request;
        })).andExpect(status().isForbidden());
        mvc.perform(options(BASE + "/create_connection").header("Origin", "http://localhost:1420")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "Content-Type"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:1420"));
        mvc.perform(options(BASE + "/create_connection").header("Origin", "https://example.org")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    public void connectFailure() throws Exception {
        when(service.connect("default", "test-id")).thenReturn(false);
        mvc.perform(post(BASE + "/connect").param("connectionId", "test-id"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("0001"))
                .andExpect(jsonPath("$.info").value("连接失败，请检查主机、端口、认证信息及主机密钥。"));
        verify(service).connect("default", "test-id");
    }

    @Test
    public void createFailureDoesNotExposeDetails() throws Exception {
        doThrow(new IllegalStateException("internal sensitive details")).when(service).createConnection(any(), any());
        mvc.perform(post(BASE + "/create_connection").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"connectionName\":\"测试连接\",\"host\":\"host.example\",\"username\":\"tester\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("0001"))
                .andExpect(jsonPath("$.info").value("创建连接失败，请检查服务日志及 SSH 加密密钥配置。"));
    }
}
