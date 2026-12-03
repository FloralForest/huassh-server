package cn.bugstack.ai.test.api;

import cn.bugstack.ai.api.dto.SshConnectionResponseDTO;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.AuthTypeEnum;
import cn.bugstack.ai.domain.ssh.model.valobj.ConnectionStatusEnum;
import cn.bugstack.ai.domain.ssh.service.ISshConnectionService;
import cn.bugstack.ai.trigger.http.SshConnectionController;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** 控制器契约回归：验证参数透传和页面字段，不连接数据库或真实 SSH。 */
public class SshConnectionContractTest {
    private ISshConnectionService service;
    private SshConnectionController controller;

    @Before
    public void setup() throws Exception {
        service = mock(ISshConnectionService.class);
        controller = new SshConnectionController();
        Field field = SshConnectionController.class.getDeclaredField("sshConnectionDomainService");
        field.setAccessible(true);
        field.set(controller, service);
    }

    @Test
    public void detailsIncludeWaliMetadataWithoutCredentials() throws Exception {
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionId("test-id").connectionName("测试连接")
                .host("host.example").port(22).username("tester")
                .authType(AuthTypeEnum.PASSWORD).status(ConnectionStatusEnum.CONNECTED)
                .password("测试密码").privateKey("测试私钥").encrypted(1)
                .userId("default").createdAt(LocalDateTime.of(2026, 12, 4, 8, 30, 0))
                .updatedAt(LocalDateTime.of(2026, 12, 4, 9, 45, 6)).build();
        when(service.getConnection("default", "test-id")).thenReturn(entity);

        SshConnectionResponseDTO dto = controller.getConnection("test-id").getData();
        JsonNode json = new ObjectMapper().valueToTree(dto);

        assertEquals("测试连接", json.get("connectionName").asText());
        assertFalse(json.has("password"));
        assertFalse(json.has("privateKey"));
        assertEquals(1, json.get("encrypted").asInt());
        assertEquals("default", json.get("userId").asText());
        assertEquals("2026-12-04 08:30:00", json.get("createdAt").asText());
        assertEquals("2026-12-04 09:45:06", json.get("updatedAt").asText());
    }

    @Test
    public void missingMetadataDoesNotBreakMapping() {
        when(service.getConnection("default", "test-id"))
                .thenReturn(SshConnectionEntity.builder().connectionId("test-id").build());

        var response = controller.getConnection("test-id");

        assertEquals("0000", response.getCode());
        assertNull(response.getData().getEncrypted());
        assertNull(response.getData().getUserId());
        assertNull(response.getData().getCreatedAt());
        assertNull(response.getData().getUpdatedAt());
    }

    @Test
    public void existingAdvancedFieldsRemainAvailable() {
        // 增加 wali 字段时，不删除 huaSSH 已有的高级配置字段。
        SshConnectionResponseDTO dto = SshConnectionResponseDTO.builder()
                .connectTimeout(25).keepaliveInterval(30).startupCommand("pwd")
                .compression(true).strictHostKeyCheck(false).build();
        JsonNode json = new ObjectMapper().valueToTree(dto);

        assertEquals(25, json.get("connectTimeout").asInt());
        assertEquals(30, json.get("keepaliveInterval").asInt());
        assertEquals("pwd", json.get("startupCommand").asText());
        assertTrue(json.get("compression").asBoolean());
        assertFalse(json.get("strictHostKeyCheck").asBoolean());
    }

    @Test
    public void connectAndDisconnectPassDefaultOwner() {
        when(service.connect("default", "test-id")).thenReturn(true);

        assertEquals("0000", controller.connect("test-id").getCode());
        assertEquals("0000", controller.disconnect("test-id").getCode());

        verify(service).connect("default", "test-id");
        verify(service).disconnect("default", "test-id");
    }

    @Test
    public void deletePassesDefaultOwner() {
        controller.deleteConnection("test-id");

        verify(service).deleteConnection("default", "test-id");
    }

    @Test
    public void statusCheckUsesScopedProbe() {
        when(service.checkAndRefreshStatus("default", "test-id")).thenReturn(ConnectionStatusEnum.DISCONNECTED);

        assertEquals(Integer.valueOf(0), controller.checkConnection("test-id").getData());

        verify(service).checkAndRefreshStatus("default", "test-id");
        verify(service, never()).checkAndRefreshStatus("test-id");
    }

    @Test
    public void listUsesRequestedOwnerForLiveStatus() {
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionId("test-id").connectionName("测试连接")
                .status(ConnectionStatusEnum.CONNECTED).build();
        when(service.getConnectionList("测试用户")).thenReturn(List.of(entity));

        assertEquals(Integer.valueOf(0), controller.getConnectionList("测试用户").getData().get(0).getStatus());

        verify(service).isConnected("测试用户", "test-id");
    }
}
