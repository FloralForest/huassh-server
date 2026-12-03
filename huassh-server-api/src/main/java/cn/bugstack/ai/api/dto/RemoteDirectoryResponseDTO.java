package cn.bugstack.ai.api.dto;

import java.util.List;

/** 页面仅接收目录列表所需字段，不返回连接配置、凭据及文件内容。 */
public record RemoteDirectoryResponseDTO(String path, String parent, List<Entry> entries, boolean truncated) {
    public record Entry(String name, String kind, Long size) { }
}
