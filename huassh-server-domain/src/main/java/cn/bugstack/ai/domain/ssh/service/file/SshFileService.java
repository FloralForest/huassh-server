package cn.bugstack.ai.domain.ssh.service.file;

import cn.bugstack.ai.domain.ssh.adapter.port.ISftpDirectoryPort;
import cn.bugstack.ai.domain.ssh.adapter.repository.ISshConnectionRepository;
import cn.bugstack.ai.domain.ssh.model.entity.RemoteDirectoryEntity;
import org.springframework.stereotype.Service;

@Service
public class SshFileService {
    private final ISshConnectionRepository repository;
    private final ISftpDirectoryPort directoryPort;

    public SshFileService(ISshConnectionRepository repository, ISftpDirectoryPort directoryPort) {
        this.repository = repository;
        this.directoryPort = directoryPort;
    }

    public RemoteDirectoryEntity list(String userId, String connectionId, String path) {
        if (userId == null || userId.isBlank() || connectionId == null || connectionId.isBlank()
                || connectionId.length() > 128 || connectionId.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("请选择有效的 SSH 连接。");
        }
        String target = path == null || path.isEmpty() ? "." : path;
        if (target.length() > 4096 || target.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("目录路径无效。");
        }
        // 先核对归属，再访问仅按 connectionId 索引的会话；普通元数据查询不读取密码和私钥。
        if (repository.queryConnectionById(userId, connectionId) == null) {
            throw new IllegalArgumentException("连接不存在或不属于当前用户。");
        }
        return directoryPort.list(connectionId, target);
    }
}
