package cn.bugstack.ai.test.api;

import cn.bugstack.ai.domain.ssh.model.entity.RemoteDirectoryEntity;
import cn.bugstack.ai.domain.ssh.service.file.SshFileService;
import cn.bugstack.ai.trigger.http.SshFileController;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringRunner;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@RunWith(SpringRunner.class)
@WebAppConfiguration
@ActiveProfiles("dev")
@ContextConfiguration(classes = SshFileControllerTest.WebConfig.class)
public class SshFileControllerTest {
    @Autowired
    private SshFileService service;
    @Autowired
    private WebApplicationContext context;
    private MockMvc mvc;

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class WebConfig {
        @Bean
        SshFileService service() { return mock(SshFileService.class); }
        @Bean
        SshFileController controller(SshFileService service) { return new SshFileController(service); }
    }

    @Before
    public void setup() {
        reset(service);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    public void usesDefaultOwnerAndExposesOnlyDirectoryFields() throws Exception {
        when(service.list("default", "ssh-1", ".")).thenReturn(new RemoteDirectoryEntity("/root", "/",
                List.of(new RemoteDirectoryEntity.Entry("中文.txt", "file", 4L)), false));
        mvc.perform(get("/api/v1/ssh/files").param("connectionId", "ssh-1").param("userId", "other"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data.length()").value(4))
                .andExpect(jsonPath("$.data.entries[0].length()").value(3))
                .andExpect(jsonPath("$.data.path").value("/root"))
                .andExpect(jsonPath("$.data.entries[0].name").value("中文.txt"))
                .andExpect(jsonPath("$.data.entries[0].size").value(4));
        verify(service).list("default", "ssh-1", ".");
    }

    @Test
    public void rejectsRemoteAddressAndRebindingHostBeforeService() throws Exception {
        mvc.perform(get("/api/v1/ssh/files").param("connectionId", "ssh-1").with(request -> {
            request.setRemoteAddr("192.0.2.1"); return request;
        })).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/ssh/files").param("connectionId", "ssh-1").with(request -> {
            request.setServerName("example.org"); return request;
        })).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    public void rejectsNonLocalOriginAndNonReadMethods() throws Exception {
        mvc.perform(options("/api/v1/ssh/files").header("Origin", "http://localhost:1420")
                .header("Access-Control-Request-Method", "GET")).andExpect(status().isOk());
        mvc.perform(options("/api/v1/ssh/files").header("Origin", "https://example.org")
                .header("Access-Control-Request-Method", "GET")).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/ssh/files").param("connectionId", "ssh-1")).andExpect(status().isMethodNotAllowed());
        verifyNoInteractions(service);
    }

    @Test
    public void returnsReadableErrorsWithoutInternalExceptionDetails() throws Exception {
        when(service.list("default", "ssh-1", "/private")).thenThrow(new IllegalArgumentException("没有权限读取该目录。"));
        mvc.perform(get("/api/v1/ssh/files").param("connectionId", "ssh-1").param("path", "/private"))
                .andExpect(jsonPath("$.code").value("0002"))
                .andExpect(jsonPath("$.info").value("没有权限读取该目录。"));
        when(service.list("default", "ssh-1", ".")).thenThrow(new RuntimeException("internal-sensitive-value"));
        mvc.perform(get("/api/v1/ssh/files").param("connectionId", "ssh-1"))
                .andExpect(jsonPath("$.code").value("0001"))
                .andExpect(jsonPath("$.info").value("读取目录失败，请检查服务日志。"));
    }
}
