package cn.bugstack.ai.domain.ssh.service.connection;

import cn.bugstack.ai.domain.ssh.adapter.port.ISshSessionPort;
import cn.bugstack.ai.domain.ssh.adapter.repository.ISshConnectionRepository;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.AuthTypeEnum;
import cn.bugstack.ai.domain.ssh.model.valobj.ConnectionStatusEnum;
import cn.bugstack.ai.domain.ssh.service.ISshConnectionDomainService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * SSH连接领域服务实现
 */
@Slf4j
@Service
@Profile("dev")
public class SshConnectionService implements ISshConnectionDomainService {

    private final ISshConnectionRepository repository;
    private final ISshSessionPort sshSessionService;

    public SshConnectionService(ISshConnectionRepository repository, ISshSessionPort sshSessionService) {
        this.repository = repository;
        this.sshSessionService = sshSessionService;
    }

    @Override
    @Transactional // 主表和高级配置必须一起成功或一起回滚。
    public void createConnection(SshConnectionEntity entity, SshConnectionConfigEntity configEntity) {
        if (entity.getPort() == null) {
            entity.setPort(22);
        }
        entity.validate();
        requireUserId(entity.getUserId());

        // 2. 生成连接ID
        if (entity.getConnectionId() == null || entity.getConnectionId().isBlank()) {
            entity.setConnectionId(UUID.randomUUID().toString().replace("-", ""));
        }

        // 3. 设置默认值
        entity.setStatus(ConnectionStatusEnum.DISCONNECTED);

        // 4. 保存连接
        repository.saveConnection(entity);

        // 5. 保存高级配置
        if (configEntity != null) {
            configEntity.setConnectionId(entity.getConnectionId());
            repository.saveConnectionConfig(entity.getUserId(), configEntity);
        }

        log.info("SSH连接创建成功 connectionId={}", entity.getConnectionId());
    }

    @Override
    @Transactional
    public void updateConnection(SshConnectionEntity entity, SshConnectionConfigEntity configEntity) {
        entity.validate();
        String userId = requireUserId(entity.getUserId());
        if (repository.queryConnectionById(userId, entity.getConnectionId()) == null) {
            throw new IllegalArgumentException("连接不存在");
        }

        // 未提供的凭据由仓储保留，不读取原密码或私钥。
        repository.updateConnection(entity);

        // 5. 更新高级配置
        if (configEntity != null) {
            configEntity.setConnectionId(entity.getConnectionId());
            repository.saveConnectionConfig(userId, configEntity);
        }

        log.info("SSH连接更新成功 connectionId={}", entity.getConnectionId());
    }

    @Override
    public void deleteConnection(String userId, String connectionId) {
        if (connectionId == null || connectionId.isBlank()) {
            throw new IllegalArgumentException("连接ID不能为空");
        }
        if (repository.deleteConnection(requireUserId(userId), connectionId)) {
            // 删除后已经查不到该连接，必须在此释放对应会话。
            sshSessionService.disconnect(connectionId);
            log.info("SSH连接删除成功 connectionId={}", connectionId);
        }
    }

    @Override
    public SshConnectionEntity getConnection(String userId, String connectionId) {
        return repository.queryConnectionById(requireUserId(userId), connectionId);
    }

    @Override
    public List<SshConnectionEntity> getConnectionList(String userId) {
        return repository.queryConnectionListByUserId(requireUserId(userId));
    }

    @Override
    public SshConnectionConfigEntity getConnectionConfig(String userId, String connectionId) {
        return repository.queryConnectionConfigById(requireUserId(userId), connectionId);
    }

    @Override
    public boolean connect(String userId, String connectionId) {
        // 1. 查询连接信息
        SshConnectionEntity entity = repository.queryConnectionForAuth(requireUserId(userId), connectionId);
        if (entity == null) {
            throw new IllegalArgumentException("连接不存在");
        }

        // 2. 建立 SSH 连接
        boolean usePrivateKey = entity.getAuthType() == AuthTypeEnum.PRIVATE_KEY;
        String password = usePrivateKey ? null : entity.getPassword();
        String privateKey = usePrivateKey ? entity.getPrivateKey() : null;
        var config = repository.queryConnectionConfigById(userId, connectionId);
        boolean success = config == null
                ? sshSessionService.connect(connectionId, entity.getHost(), entity.getPort(), entity.getUsername(), password, privateKey)
                : sshSessionService.connect(connectionId, entity.getHost(), entity.getPort(), entity.getUsername(), password, privateKey, config);

        // 3. 更新连接状态
        repository.updateConnectionStatus(userId, connectionId,
                success ? ConnectionStatusEnum.CONNECTED : ConnectionStatusEnum.FAILED);

        return success;
    }

    @Override
    public void disconnect(String userId, String connectionId) {
        // 必须先核对归属，才能操作以 connectionId 标识的 SSH 会话。
        if (getConnection(userId, connectionId) != null) {
            sshSessionService.disconnect(connectionId);
            repository.updateConnectionStatus(userId, connectionId, ConnectionStatusEnum.DISCONNECTED);
        }
    }

    @Override
    public boolean isConnected(String userId, String connectionId) {
        return getConnection(userId, connectionId) != null && sshSessionService.isConnected(connectionId);
    }

    private static String requireUserId(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("用户ID不能为空");
        }
        return userId;
    }

}
