package cn.bugstack.ai.api.dto;

import lombok.Data;

@Data
public class CreateSessionRequestDTO {

    private String agentId;

    private String userId;

    /** 新工作台显式创建独立、可恢复的会话；旧调用不改变默认行为。 */
    private boolean newSession;

}
