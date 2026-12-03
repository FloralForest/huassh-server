package cn.bugstack.ai.domain.ssh.service;

import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.ConnectionStatusEnum;

import java.util.List;

/**
 * SSH连接领域服务接口
 */
public interface ISshConnectionService {

    /**
     * 创建SSH连接
     */
    void createConnection(SshConnectionEntity entity, SshConnectionConfigEntity configEntity);

    /**
     * 更新SSH连接
     */
    void updateConnection(SshConnectionEntity entity, SshConnectionConfigEntity configEntity);

    /**
     * 删除SSH连接
     */
    void deleteConnection(String userId, String connectionId);

    /**
     * 查询单个连接
     */
    SshConnectionEntity getConnection(String userId, String connectionId);

    /**
     * 查询用户的所有连接
     */
    List<SshConnectionEntity> getConnectionList(String userId);

    /**
     * 获取连接的高级配置
     */
    SshConnectionConfigEntity getConnectionConfig(String userId, String connectionId);

    /**
     * 建立SSH连接
     * @param userId 所属用户
     * @param connectionId 连接ID
     * @return 是否连接成功
     */
    boolean connect(String userId, String connectionId);

    /**
     * 断开SSH连接
     * @param userId 所属用户
     * @param connectionId 连接ID
     */
    void disconnect(String userId, String connectionId);

    /**
     * 检查连接是否活跃
     * @param userId 所属用户
     * @param connectionId 连接ID
     * @return 是否已连接
     */
    boolean isConnected(String userId, String connectionId);

    /**
     * 探活并纠正数据库中记录的连接状态。
     * <p>
     * 当 SSH Session 实际已断开但 DB 仍标记为 CONNECTED 时，将其纠正为 DISCONNECTED，
     * 并清理基础设施层残留的 Session 引用与终端会话。供连接监测器与前端主动查询使用。
     *
     * @param connectionId 连接ID，由监测器根据已建立连接的归属执行探活
     * @return 纠正后的最新连接状态
     */
    ConnectionStatusEnum checkAndRefreshStatus(String connectionId);

    /** 按用户归属探活，供 HTTP 接口主动检查连接状态。 */
    ConnectionStatusEnum checkAndRefreshStatus(String userId, String connectionId);

}
