package cn.bugstack.ai.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * SSH连接响应DTO
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class SshConnectionResponseDTO {

    /** 连接ID */
    private String connectionId;

    /** 连接名称 */
    private String connectionName;

    /** 主机地址 */
    private String host;

    /** 端口号 */
    private Integer port;

    /** 用户名 */
    private String username;

    /** 认证类型: 1-密码, 2-私钥 */
    private Integer authType;

    /** 连接状态: 0-未连接, 1-已连接, 2-连接中, 3-连接失败 */
    private Integer status;

    // 仅在连接详情中返回编辑表单所需的高级配置。
    private Integer connectTimeout;
    private Integer keepaliveInterval;
    private String startupCommand;
    private Boolean compression;
    private Boolean strictHostKeyCheck;

}

