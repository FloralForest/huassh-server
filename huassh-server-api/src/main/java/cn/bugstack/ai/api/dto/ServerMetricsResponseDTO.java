package cn.bugstack.ai.api.dto;

import java.util.List;

/** 仅返回绘图所需的系统指标；缺失的可选指标使用 null，不伪装成零。 */
public record ServerMetricsResponseDTO(long sampledAt, String hostname, String system, int cpuCores,
                                      Double cpuUsage, Memory memory, Memory swap, Disk disk,
                                      List<Double> loadAverage, double uptimeSeconds, List<Network> networks) {
    public record Memory(long totalBytes, long usedBytes) { }
    public record Disk(long totalBytes, long usedBytes, long availableBytes, double usagePercent) { }
    public record Network(String name, long receivedBytes, long transmittedBytes) { }
}
