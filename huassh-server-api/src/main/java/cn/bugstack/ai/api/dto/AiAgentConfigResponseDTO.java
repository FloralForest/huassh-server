package cn.bugstack.ai.api.dto;

import lombok.Data;

/**
 * 智能体配置响应对象
 */
@Data
public class AiAgentConfigResponseDTO {

    /**
     * 智能体ID
     */
    private String agentId;

    /**
     * 智能体名称
     */
    private String agentName;

    /**
     * 智能体描述
     */
    private String agentDesc;

    /** 页面只需知道是否依赖终端，不返回模型密钥或完整模块配置。 */
    private boolean requiresTerminal;

}
