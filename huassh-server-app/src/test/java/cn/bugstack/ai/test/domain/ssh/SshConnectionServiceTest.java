package cn.bugstack.ai.test.domain.ssh;

import cn.bugstack.ai.domain.ssh.adapter.port.ISshSessionPort;
import cn.bugstack.ai.domain.ssh.adapter.repository.ISshConnectionRepository;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.AuthTypeEnum;
import cn.bugstack.ai.domain.ssh.model.valobj.ConnectionStatusEnum;
import cn.bugstack.ai.domain.ssh.service.connection.SshConnectionService;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** 连接服务契约回归：只模拟仓储和会话端口，不写数据库、不连接真实 SSH。 */
public class SshConnectionServiceTest {
    private static final String USER = "测试用户";
    private static final String CONNECTION = "test-connection";
    private ISshConnectionRepository repository;
    private ISshSessionPort sessions;
    private SshConnectionService service;

    @Before
    public void setup() {
        repository = mock(ISshConnectionRepository.class);
        sessions = mock(ISshSessionPort.class);
        service = new SshConnectionService(repository, sessions);
    }

    @Test
    public void createPassesOwnerToConfig() {
        SshConnectionEntity entity = connection();
        entity.setPort(null);
        SshConnectionConfigEntity config = new SshConnectionConfigEntity();

        service.createConnection(entity, config);

        assertEquals(Integer.valueOf(22), entity.getPort());
        assertEquals(CONNECTION, config.getConnectionId());
        assertEquals(ConnectionStatusEnum.DISCONNECTED, entity.getStatus());
        verify(repository).saveConnection(entity);
        verify(repository).saveConnectionConfig(USER, config);
    }

    @Test
    public void updateDoesNotLoadStoredCredentials() {
        SshConnectionEntity entity = connection();
        SshConnectionConfigEntity config = new SshConnectionConfigEntity();
        when(repository.queryConnectionById(USER, CONNECTION)).thenReturn(connection());

        service.updateConnection(entity, config);

        assertNull(entity.getPassword());
        assertNull(entity.getPrivateKey());
        verify(repository).updateConnection(entity);
        verify(repository).saveConnectionConfig(USER, config);
        verify(repository, never()).queryConnectionForAuth(anyString(), anyString());
    }

    @Test
    public void queriesKeepUserScope() {
        SshConnectionEntity entity = connection();
        when(repository.queryConnectionById(USER, CONNECTION)).thenReturn(entity);

        assertSame(entity, service.getConnection(USER, CONNECTION));
        service.getConnectionConfig(USER, CONNECTION);
        service.getConnectionList(USER);

        verify(repository).queryConnectionConfigById(USER, CONNECTION);
        verify(repository).queryConnectionListByUserId(USER);
    }

    @Test
    public void connectReadsAuthAndOnlyWritesStatus() {
        SshConnectionEntity entity = connection();
        entity.setPassword("测试密码");
        entity.setPrivateKey("不应使用的私钥");
        when(repository.queryConnectionForAuth(USER, CONNECTION)).thenReturn(entity);
        when(sessions.connect(CONNECTION, "host.example", 22, "tester", "测试密码", null)).thenReturn(true);

        assertTrue(service.connect(USER, CONNECTION));

        verify(repository).updateConnectionStatus(USER, CONNECTION, ConnectionStatusEnum.CONNECTED);
        verify(repository, never()).updateConnection(any());
        verify(repository, never()).queryConnectionById(anyString(), anyString());
    }

    @Test
    public void privateKeyAuthDoesNotPassPassword() {
        SshConnectionEntity entity = connection();
        entity.setAuthType(AuthTypeEnum.PRIVATE_KEY);
        entity.setPassword("不应使用的密码");
        entity.setPrivateKey("测试私钥");
        when(repository.queryConnectionForAuth(USER, CONNECTION)).thenReturn(entity);

        assertFalse(service.connect(USER, CONNECTION));

        verify(sessions).connect(CONNECTION, "host.example", 22, "tester", null, "测试私钥");
        verify(repository).updateConnectionStatus(USER, CONNECTION, ConnectionStatusEnum.FAILED);
    }

    @Test
    public void monitorUsesConnectedOwner() {
        SshConnectionEntity entity = connection();
        entity.setStatus(ConnectionStatusEnum.CONNECTED);
        when(repository.queryConnectionForAuth(USER, CONNECTION)).thenReturn(entity);
        when(sessions.connect(CONNECTION, "host.example", 22, "tester", null, null)).thenReturn(true);
        assertTrue(service.connect(USER, CONNECTION));
        when(repository.queryConnectionById(USER, CONNECTION)).thenReturn(entity);

        assertEquals(ConnectionStatusEnum.DISCONNECTED, service.checkAndRefreshStatus(CONNECTION));

        verify(repository).queryConnectionById(USER, CONNECTION);
        verify(repository).updateConnectionStatus(USER, CONNECTION, ConnectionStatusEnum.DISCONNECTED);
        verify(sessions).disconnect(CONNECTION);
        verify(repository, never()).updateConnection(any());
    }

    @Test
    public void refreshLiveConnectionDoesNotWrite() {
        SshConnectionEntity entity = connection();
        entity.setStatus(ConnectionStatusEnum.CONNECTED);
        when(repository.queryConnectionById(USER, CONNECTION)).thenReturn(entity);
        when(sessions.isConnected(CONNECTION)).thenReturn(true);

        assertEquals(ConnectionStatusEnum.CONNECTED, service.checkAndRefreshStatus(USER, CONNECTION));

        verify(repository, never()).updateConnectionStatus(anyString(), anyString(), any());
        verify(sessions, never()).disconnect(anyString());
    }

    @Test
    public void otherUserCannotRefreshOrDisconnectSession() {
        assertEquals(ConnectionStatusEnum.DISCONNECTED, service.checkAndRefreshStatus("其他用户", CONNECTION));
        service.disconnect("其他用户", CONNECTION);
        assertFalse(service.isConnected("其他用户", CONNECTION));

        verifyNoInteractions(sessions);
        verify(repository, never()).updateConnectionStatus(anyString(), anyString(), any());
    }

    @Test
    public void monitorWithoutOwnerDoesNotGuessDatabaseUser() {
        when(sessions.isConnected(CONNECTION)).thenReturn(true);

        assertEquals(ConnectionStatusEnum.CONNECTED, service.checkAndRefreshStatus(CONNECTION));

        verifyNoInteractions(repository);
    }

    @Test
    public void deletingOwnedConnectionClosesSession() {
        when(repository.deleteConnection(USER, CONNECTION)).thenReturn(true);

        service.deleteConnection(USER, CONNECTION);

        verify(sessions).disconnect(CONNECTION);
    }

    @Test
    public void deletingOtherUsersConnectionDoesNotCloseSession() {
        service.deleteConnection("其他用户", CONNECTION);

        verifyNoInteractions(sessions);
    }

    @Test(expected = IllegalArgumentException.class)
    public void missingUserIsRejected() {
        service.getConnection(null, CONNECTION);
    }

    private SshConnectionEntity connection() {
        return SshConnectionEntity.builder()
                .connectionId(CONNECTION).connectionName("测试连接")
                .host("host.example").port(22).username("tester")
                .authType(AuthTypeEnum.PASSWORD).userId(USER).build();
    }
}
