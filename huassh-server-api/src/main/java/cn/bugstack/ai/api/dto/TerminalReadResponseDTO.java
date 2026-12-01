package cn.bugstack.ai.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 终端读取响应（返回 Shell 缓冲输出）
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class TerminalReadResponseDTO {

    /** 终端输出内容 */
    private String output;

    /** Shell 已结束；前端应先显示本次输出，再停止轮询。 */
    private boolean closed;

}
