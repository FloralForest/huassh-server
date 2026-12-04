package cn.bugstack.ai.domain.ssh.adapter.port;

import cn.bugstack.ai.domain.ssh.model.entity.ServerMetricsEntity;
import cn.bugstack.ai.domain.ssh.model.entity.ServerDetailsEntity;

public interface IServerMetricsPort {
    /** 独立 exec 通道执行固定只读采集，不借用交互终端或 AI 工具。 */
    ServerMetricsEntity collect(String connectionId);

    /** 磁盘、IO 和进程排行独立低频采集，不能挤占基础指标的采样槽。 */
    ServerDetailsEntity collectDetails(String connectionId);
}
