package cn.bugstack.ai.domain.ssh.model.entity;

import java.util.List;

/** 单次只读快照；不携带连接凭据，也不保存到数据库。 */
public record ServerMetricsEntity(long sampledAt, String hostname, String system, int cpuCores,
                                  Double cpuUsage, Memory memory, Memory swap, Disk disk,
                                  List<Double> loadAverage, double uptimeSeconds, List<Network> networks) {
    public record Memory(long totalBytes, long usedBytes) { }
    public record Disk(long totalBytes, long usedBytes, long availableBytes, double usagePercent) { }
    public record Network(String name, long receivedBytes, long transmittedBytes) { }
}
