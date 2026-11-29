package cn.bugstack.ai.domain.ssh.service;

import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;

import java.util.List;

/**
 * SSH连接领域服务接口
 */
public interface ISshConnectionDomainService {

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

}

