package cn.bugstack.ai.api.dto;

import java.util.List;

/** 页面只接收展示字段，原始 /proc 数据和进程启动参数不进入响应。 */
public record ServerDetailsResponseDTO(long sampledAt, double uptimeSeconds, List<Mount> mounts, boolean mountsTruncated,
                                      List<DiskIo> disks, List<Process> cpuProcesses, List<Process> memoryProcesses,
                                      int visibleProcesses, boolean processesTruncated, List<String> warnings) {
    public record Mount(String mountPoint, String fileSystem, ServerMetricsResponseDTO.Disk space, Inodes inodes) { }
    public record Inodes(long total, long used, double usagePercent) { }
    public record DiskIo(String name, long readBytes, long writtenBytes, long readOperations, long writeOperations) { }
    public record Process(long pid, String name, Double cpuPercent, long memoryBytes) { }
}
