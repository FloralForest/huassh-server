package cn.bugstack.ai.domain.ssh.adapter.repository;

import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.ConnectionStatusEnum;
import cn.bugstack.ai.domain.ssh.model.valobj.ServerOverview;

import java.util.List;

/**
 * SSH连接仓储接口（领域层定义，基础设施层实现）
 */
public interface ISshConnectionRepository {

    /**
     * 保存SSH连接配置
     */
    void saveConnection(SshConnectionEntity entity);

    /**
     * 更新SSH连接配置
     */
    void updateConnection(SshConnectionEntity entity);

    void updateConnectionStatus(String userId, String connectionId, ConnectionStatusEnum status);

    /**
     * 逻辑删除用户自己的连接，返回是否实际删除。
     */
    boolean deleteConnection(String userId, String connectionId);

    /**
     * 查询连接详情，不返回密码和私钥。
     */
    SshConnectionEntity queryConnectionById(String userId, String connectionId);

    /** 仅建立 SSH 会话时读取认证凭据。 */
    SshConnectionEntity queryConnectionForAuth(String userId, String connectionId);

    /**
     * 查询用户的所有连接
     */
    List<SshConnectionEntity> queryConnectionListByUserId(String userId);

    /** 仅供管理员只读概览；普通连接详情、执行和写操作仍须校验资源归属。 */
    List<ServerOverview> queryServerOverview();

    /**
     * 保存/更新高级配置
     */
    void saveConnectionConfig(String userId, SshConnectionConfigEntity entity);

    /**
     * 根据连接ID查询高级配置
     */
    SshConnectionConfigEntity queryConnectionConfigById(String userId, String connectionId);

}

