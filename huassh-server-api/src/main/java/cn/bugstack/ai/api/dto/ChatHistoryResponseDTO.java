package cn.bugstack.ai.api.dto;

import java.util.List;

/** 历史展示白名单，不序列化连接、工具参数、提示词、token 或完整会话实体。 */
public final class ChatHistoryResponseDTO {
    private ChatHistoryResponseDTO() { }
    public record Session(String sessionId, String title, long updatedAt, int messageCount) { }
    public record Message(String id, String role, String content, long createdAt) { }
    public record Page(List<Message> messages, boolean hasMore, String nextBeforeId) { }
}
