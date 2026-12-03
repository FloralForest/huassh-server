package cn.bugstack.ai.domain.ssh.adapter.port;

import cn.bugstack.ai.domain.ssh.model.entity.RemoteDirectoryEntity;

public interface ISftpDirectoryPort {
    /** 复用 SSH 连接、独立读取 SFTP 目录，不使用交互 Shell。 */
    RemoteDirectoryEntity list(String connectionId, String path);
}
