package cn.bugstack.ai.domain.ssh.model.entity;

import java.util.List;

/** 低频诊断快照，不携带完整进程命令、环境变量或连接凭据。 */
public record ServerDetailsEntity(long sampledAt, double uptimeSeconds, List<Mount> mounts, boolean mountsTruncated,
                                  List<DiskIo> disks, List<Process> cpuProcesses, List<Process> memoryProcesses,
                                  int visibleProcesses, boolean processesTruncated, List<String> warnings) {
    public record Mount(String mountPoint, String fileSystem, ServerMetricsEntity.Disk space, Inodes inodes) { }
    public record Inodes(long total, long used, double usagePercent) { }
    public record DiskIo(String name, long readBytes, long writtenBytes, long readOperations, long writeOperations) { }
    public record Process(long pid, String name, Double cpuPercent, long memoryBytes) { }
}
