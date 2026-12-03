package cn.bugstack.ai.domain.ssh.model.entity;

import java.util.List;

/** 目录元数据，不包含连接凭据、文件内容或 SFTP 内部对象。 */
public record RemoteDirectoryEntity(String path, String parent, List<Entry> entries, boolean truncated) {
    public record Entry(String name, String kind, Long size) { }
}
