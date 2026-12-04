package cn.bugstack.ai.domain.ssh.service.connection;

import cn.bugstack.ai.domain.ssh.adapter.port.ISshSessionPort;
import cn.bugstack.ai.domain.ssh.adapter.repository.ISshConnectionRepository;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.AuthTypeEnum;
import cn.bugstack.ai.domain.ssh.model.valobj.ConnectionStatusEnum;
import cn.bugstack.ai.domain.ssh.service.ISshConnectionService;
import cn.bugstack.ai.types.security.Access;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SSH连接领域服务实现
 */
@Slf4j
@Service
public class SshConnectionService implements ISshConnectionService {

    private final ISshConnectionRepository repository;
    private final ISshSessionPort sshSessionService;

    /** 记录经本服务建立的连接归属，供仅持有 connectionId 的定时监测器查询。 */
    private final Map<String, String> connectionOwners = new ConcurrentHashMap<>();
    private final Map<String, String> connectionLeases = new ConcurrentHashMap<>();

    /** 只回收本次登录持有的连接，其他账号或其他登录不会被全局断开。 */
    public void closeLogin(String lease) {
        connectionLeases.forEach((id, value) -> {
            if (lease.equals(value) && connectionLeases.remove(id, value)) {
                sshSessionService.disconnect(id);
                String owner = connectionOwners.remove(id);
                if (owner != null) repository.updateConnectionStatus(owner, id, ConnectionStatusEnum.DISCONNECTED);
            }
        });
    }

    public SshConnectionService(ISshConnectionRepository repository, ISshSessionPort sshSessionService) {
        this.repository = repository;
        this.sshSessionService = sshSessionService;
    }

    @Override
    public void createConnection(SshConnectionEntity entity, SshConnectionConfigEntity configEntity) {
        // 端口缺省值必须在实体校验之前补齐。
        if (entity.getPort() == null) {
            entity.setPort(22);
        }
        // 1. 校验必填字段
        entity.validate();

        // 2. 生成连接ID
        if (entity.getConnectionId() == null || entity.getConnectionId().isBlank()) {
            entity.setConnectionId(UUID.randomUUID().toString().replace("-", ""));
        }

        // 3. 设置默认值
        entity.setStatus(ConnectionStatusEnum.DISCONNECTED);
        if (entity.getEncrypted() == null) {
            entity.setEncrypted(1);
        }
        if (entity.getUserId() == null || entity.getUserId().isBlank()) {
            throw new SecurityException("缺少认证用户");
        }

        // 4. 保存连接
        repository.saveConnection(entity);

        // 5. 保存高级配置
        if (configEntity != null) {
            configEntity.setConnectionId(entity.getConnectionId());
            configEntity.withDefaults();
            repository.saveConnectionConfig(entity.getUserId(), configEntity);
        }

        log.info("SSH连接创建成功 connectionId={}", entity.getConnectionId());
    }

    @Override
    public void updateConnection(SshConnectionEntity entity, SshConnectionConfigEntity configEntity) {
        // 1. 校验必填字段
        entity.validate();

        if (entity.getUserId() == null || entity.getUserId().isBlank()) {
            throw new SecurityException("缺少认证用户");
        }

        // 2. 检查连接是否存在，并获取原有数据
        SshConnectionEntity existing = repository.queryConnectionById(entity.getUserId(), entity.getConnectionId());
        if (existing == null) {
            throw new IllegalArgumentException("连接不存在");
        }

        // 普通详情不读取凭据；未传密码或私钥时，由仓储保留原值。

        // 4. 更新连接
        repository.updateConnection(entity);

        // 5. 更新高级配置
        if (configEntity != null) {
            configEntity.setConnectionId(entity.getConnectionId());
            repository.saveConnectionConfig(entity.getUserId(), configEntity);
        }

        log.info("SSH连接更新成功 connectionId={}", entity.getConnectionId());
    }

    @Override
    public void deleteConnection(String userId, String connectionId) {
        if (connectionId == null || connectionId.isBlank()) {
            throw new IllegalArgumentException("连接ID不能为空");
        }
        if (repository.deleteConnection(requireUserId(userId), connectionId)) {
            sshSessionService.disconnect(connectionId);
            connectionOwners.remove(connectionId, userId);
            connectionLeases.remove(connectionId);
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
        // 只有建立连接时才读取认证凭据，普通详情查询不会返回密码或私钥。
        SshConnectionEntity entity = repository.queryConnectionForAuth(requireUserId(userId), connectionId);
        if (entity == null) {
            throw new IllegalArgumentException("连接不存在");
        }

        // 2. 建立 SSH 连接
        boolean success = sshSessionService.connect(
                connectionId,
                entity.getHost(),
                entity.getPort(),
                entity.getUsername(),
                entity.getAuthType() == AuthTypeEnum.PRIVATE_KEY ? null : entity.getPassword(),
                entity.getAuthType() == AuthTypeEnum.PRIVATE_KEY ? entity.getPrivateKey() : null
        );

        // 3. 更新连接状态
        repository.updateConnectionStatus(userId, connectionId,
                success ? ConnectionStatusEnum.CONNECTED : ConnectionStatusEnum.FAILED);
        if (success) {
            connectionOwners.put(connectionId, userId);
            connectionLeases.put(connectionId, Access.require().lease());
        } else {
            connectionOwners.remove(connectionId, userId);
            connectionLeases.remove(connectionId);
        }

        return success;
    }

    @Override
    public void disconnect(String userId, String connectionId) {
        // 先核对归属，再操作只按 connectionId 标识的底层会话。
        if (getConnection(userId, connectionId) != null) {
            sshSessionService.disconnect(connectionId);
            repository.updateConnectionStatus(userId, connectionId, ConnectionStatusEnum.DISCONNECTED);
            connectionOwners.remove(connectionId, userId);
            connectionLeases.remove(connectionId);
        }
    }

    @Override
    public boolean isConnected(String userId, String connectionId) {
        return getConnection(userId, connectionId) != null && sshSessionService.isConnected(connectionId);
    }

    @Override
    public ConnectionStatusEnum checkAndRefreshStatus(String connectionId) {
        String userId = connectionOwners.get(connectionId);
        if (userId == null) {
            // 手工测试可能直接创建底层会话；没有归属时只探活，不猜测用户更新数据库。
            if (sshSessionService.isConnected(connectionId)) {
                return ConnectionStatusEnum.CONNECTED;
            }
            sshSessionService.disconnect(connectionId);
            return ConnectionStatusEnum.DISCONNECTED;
        }
        return checkAndRefreshStatus(userId, connectionId);
    }

    @Override
    public ConnectionStatusEnum checkAndRefreshStatus(String userId, String connectionId) {
        SshConnectionEntity entity = repository.queryConnectionById(requireUserId(userId), connectionId);
        if (entity == null) {
            return ConnectionStatusEnum.DISCONNECTED;
        }

        boolean actuallyConnected = sshSessionService.isConnected(connectionId);

        // 实际已断开：纠正 DB 状态并清理残留 Session 引用
        if (!actuallyConnected && entity.getStatus() == ConnectionStatusEnum.CONNECTED) {
            log.warn("SSH连接已断开（监测发现），纠正状态 connectionId={}", connectionId);
            sshSessionService.disconnect(connectionId); // 清理 sessions map 中的残留引用
            entity.setStatus(ConnectionStatusEnum.DISCONNECTED);
            // 探活只更新状态，不改写连接配置或认证凭据。
            repository.updateConnectionStatus(userId, connectionId, ConnectionStatusEnum.DISCONNECTED);
            connectionOwners.remove(connectionId, userId);
            connectionLeases.remove(connectionId);
        }

        return entity.getStatus();
    }

    private static String requireUserId(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("用户ID不能为空");
        }
        return userId;
    }

}
