package cn.bugstack.ai.domain.ssh.service.monitor;

import cn.bugstack.ai.domain.ssh.adapter.port.IServerMetricsPort;
import cn.bugstack.ai.domain.ssh.adapter.repository.ISshConnectionRepository;
import cn.bugstack.ai.domain.ssh.model.entity.ServerMetricsEntity;
import cn.bugstack.ai.domain.ssh.model.entity.ServerDetailsEntity;
import org.springframework.stereotype.Service;

@Service
public class ServerMetricsService {
    private final ISshConnectionRepository repository;
    private final IServerMetricsPort port;

    public ServerMetricsService(ISshConnectionRepository repository, IServerMetricsPort port) {
        this.repository = repository;
        this.port = port;
    }

    public ServerMetricsEntity collect(String userId, String connectionId) {
        requireOwner(userId, connectionId);
        return port.collect(connectionId);
    }

    public ServerDetailsEntity collectDetails(String userId, String connectionId) {
        requireOwner(userId, connectionId);
        return port.collectDetails(connectionId);
    }

    private void requireOwner(String userId, String connectionId) {
        if (userId == null || userId.isBlank() || connectionId == null || connectionId.isBlank()
                || connectionId.length() > 128 || connectionId.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("请选择有效的 SSH 连接。");
        }
        // 归属校验必须早于访问仅按 connectionId 索引的内存 Session；不读取密码或私钥。
        if (repository.queryConnectionById(userId, connectionId) == null) {
            throw new IllegalArgumentException("连接不存在或不属于当前用户。");
        }
    }
}
