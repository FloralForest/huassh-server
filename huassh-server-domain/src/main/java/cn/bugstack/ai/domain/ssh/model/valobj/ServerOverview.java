package cn.bugstack.ai.domain.ssh.model.valobj;

/** 管理员只读服务器摘要，不含认证凭据或 SSH 高级配置。 */
public record ServerOverview(String connectionId, String connectionName, String host, Integer port,
                             String username, int status, String ownerId, String ownerName) { }
