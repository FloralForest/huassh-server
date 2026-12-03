package cn.bugstack.ai.domain.agent.service.chat;

/** 页面只接收白名单阶段和状态，不携带模型正文、工具参数或认证信息。 */
public record ChatProgress(int id, String stage, String status) {
}
