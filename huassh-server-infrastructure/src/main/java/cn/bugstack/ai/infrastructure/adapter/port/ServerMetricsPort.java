package cn.bugstack.ai.infrastructure.adapter.port;

import cn.bugstack.ai.domain.ssh.adapter.port.IServerMetricsPort;
import cn.bugstack.ai.domain.ssh.model.entity.ServerMetricsEntity;
import cn.bugstack.ai.domain.ssh.model.entity.ServerDetailsEntity;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.JSchException;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class ServerMetricsPort implements IServerMetricsPort {
    private static final int OUTPUT_LIMIT = 65536;
    private static final long MAX_SAFE_INTEGER = 9007199254740991L;
    // 固定命令不接受任何页面参数；不用 sudo，不安装 agent，不触碰当前 Shell。
    private static final String COMMAND = """
            LC_ALL=C; export LC_ALL
            [ "$(uname -s)" = Linux ] || exit 42
            printf '__HUASSH_HOST__\\n'; hostname
            printf '__HUASSH_SYSTEM__\\n'; uname -sr
            printf '__HUASSH_CORES__\\n'; grep -c '^cpu[0-9]' /proc/stat
            printf '__HUASSH_CPU0__\\n'; head -n 1 /proc/stat
            sleep 0.2
            printf '__HUASSH_CPU1__\\n'; head -n 1 /proc/stat
            printf '__HUASSH_MEM__\\n'; cat /proc/meminfo
            printf '__HUASSH_LOAD__\\n'; cat /proc/loadavg
            printf '__HUASSH_UPTIME__\\n'; cat /proc/uptime
            printf '__HUASSH_NET__\\n'; cat /proc/net/dev 2>/dev/null
            printf '__HUASSH_DISK__\\n'; df -Pk / 2>/dev/null
            exit 0
            """;
    private final SshSessionPort sessions;
    private final long timeoutMs;
    private final Semaphore capacity = new Semaphore(4);
    private record CollectionKey(String connectionId, String kind) { }
    private final Set<CollectionKey> collecting = ConcurrentHashMap.newKeySet();
    private final Set<ChannelExec> activeChannels = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "ssh-metrics-deadline");
        thread.setDaemon(true);
        return thread;
    });

    public ServerMetricsPort(SshSessionPort sessions, @Value("${ssh.metrics.read-timeout-ms:10000}") long timeoutMs) {
        this.sessions = sessions;
        this.timeoutMs = Math.max(100, Math.min(timeoutMs, 60000));
    }

    @Override
    public ServerMetricsEntity collect(String connectionId) {
        return parse(execute(connectionId, "basic", COMMAND, OUTPUT_LIMIT), System.currentTimeMillis());
    }

    @Override
    public ServerDetailsEntity collectDetails(String connectionId) {
        return LinuxServerDetails.parse(execute(connectionId, "details", LinuxServerDetails.COMMAND, 524288), System.currentTimeMillis());
    }

    private String execute(String connectionId, String kind, String command, int limit) {
        var session = sessions.getSession(connectionId);
        if (session == null || !session.isConnected()) throw new IllegalStateException("SSH 连接已断开，请先连接服务器。");
        // 两类采集各自串行，低频诊断不阻塞快速指标；总并发仍受同一个上限保护。
        var key = new CollectionKey(connectionId, kind);
        if (!collecting.add(key)) throw new IllegalStateException("该服务器正在采样，请稍后刷新。");
        if (!capacity.tryAcquire()) {
            collecting.remove(key);
            throw new IllegalStateException("服务器监控繁忙，请稍后刷新。");
        }
        ChannelExec channel = null;
        ScheduledFuture<?> deadline = null;
        AtomicBoolean timedOut = new AtomicBoolean();
        try {
            channel = (ChannelExec) session.openChannel("exec");
            activeChannels.add(channel);
            channel.setPty(false);
            channel.setCommand(command);
            channel.setInputStream(null);
            channel.setErrStream(OutputStream.nullOutputStream());
            var input = channel.getInputStream();
            ChannelExec current = channel;
            // deadline 只关闭本次通道；绝不能改变共享 Session 的超时或断开终端连接。
            deadline = deadlines.schedule(() -> { timedOut.set(true); current.disconnect(); }, timeoutMs, TimeUnit.MILLISECONDS);
            channel.connect((int) Math.min(timeoutMs, 5000));
            byte[] output = input.readNBytes(limit + 1);
            if (output.length > limit) throw new IllegalStateException("监控响应过大，已停止本次采样。");
            while (!channel.isClosed() && !timedOut.get()) Thread.sleep(10);
            if (timedOut.get()) throw new IllegalStateException("服务器采样超时，请稍后刷新。");
            if (channel.getExitStatus() == 42) throw new IllegalStateException("当前仅支持 Linux 服务器资源监控。");
            if (channel.getExitStatus() != 0) throw new IllegalStateException("无法读取系统指标，请确认 SSH 用户的读取权限。");
            return new String(output, StandardCharsets.UTF_8);
        } catch (IOException | JSchException exception) {
            throw new IllegalStateException(timedOut.get() ? "服务器采样超时，请稍后刷新。" : "监控通道读取失败，请检查 SSH 连接。", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("本次采样已中断。", exception);
        } finally {
            if (deadline != null) deadline.cancel(false);
            if (channel != null) { channel.disconnect(); activeChannels.remove(channel); }
            capacity.release();
            collecting.remove(key);
        }
    }

    public static ServerMetricsEntity parse(String output, long sampledAt) {
        try {
            if (output.length() > OUTPUT_LIMIT) throw new IllegalArgumentException();
            Map<String, StringBuilder> sections = new HashMap<>();
            StringBuilder current = null;
            for (String line : output.split("\\r?\\n")) {
                if (line.matches("__HUASSH_[A-Z0-9]+__")) {
                    if (sections.containsKey(line)) throw new IllegalArgumentException();
                    current = new StringBuilder();
                    sections.put(line, current);
                } else if (current != null) current.append(line).append('\n');
            }
            String hostname = section(sections, "HOST"), system = section(sections, "SYSTEM");
            if (hostname.length() > 253 || system.length() > 160 || !system.startsWith("Linux ")) throw new IllegalArgumentException();
            int cores = Math.toIntExact(counter(section(sections, "CORES")));
            if (cores < 1 || cores > 65536) throw new IllegalArgumentException();
            long[] first = cpu(section(sections, "CPU0")), last = cpu(section(sections, "CPU1"));
            long total = last[0] - first[0], idle = last[1] - first[1];
            Double usage = total > 0 && idle >= 0 && idle <= total ? 100.0 * (total - idle) / total : null;
            Map<String, Long> memory = new HashMap<>();
            for (String line : section(sections, "MEM").split("\\n")) {
                String[] parts = line.split(":", 2);
                if (parts.length != 2) continue;
                String[] values = parts[1].trim().split("\\s+");
                if (values.length == 2 && values[1].equals("kB")) memory.put(parts[0], kib(values[0]));
            }
            long memTotal = memory.get("MemTotal");
            if (memTotal <= 0) throw new IllegalArgumentException();
            // Linux 的 available 已包含可回收缓存；不能把 Cached 全算成已使用内存。
            long available = memory.containsKey("MemAvailable") ? memory.get("MemAvailable") : memory.get("MemFree")
                    + memory.getOrDefault("Buffers", 0L) + memory.getOrDefault("Cached", 0L)
                    + memory.getOrDefault("SReclaimable", 0L) - memory.getOrDefault("Shmem", 0L);
            if (available < 0 || available > memTotal) throw new IllegalArgumentException();
            long swapTotal = memory.get("SwapTotal"), swapFree = memory.get("SwapFree");
            if (swapFree > swapTotal) throw new IllegalArgumentException();
            String[] load = section(sections, "LOAD").split("\\s+");
            var loadAverage = List.of(number(load[0]), number(load[1]), number(load[2]));
            double uptime = number(section(sections, "UPTIME").split("\\s+")[0]);
            var networks = new ArrayList<ServerMetricsEntity.Network>();
            for (String line : section(sections, "NET").split("\\n")) {
                int colon = line.lastIndexOf(':');
                if (colon < 0) continue;
                String name = line.substring(0, colon).trim();
                if (name.equals("lo") || name.length() > 64 || name.isBlank()) continue;
                String[] values = line.substring(colon + 1).trim().split("\\s+");
                if (values.length < 16) throw new IllegalArgumentException();
                if (networks.size() == 64) break;
                networks.add(new ServerMetricsEntity.Network(name, counter(values[0]), counter(values[8])));
            }
            return new ServerMetricsEntity(sampledAt, hostname, system, cores, usage,
                    new ServerMetricsEntity.Memory(memTotal, memTotal - available),
                    new ServerMetricsEntity.Memory(swapTotal, swapTotal - swapFree), disk(section(sections, "DISK")),
                    loadAverage, uptime, List.copyOf(networks));
        } catch (RuntimeException exception) {
            // 不把远端原始输出、shell 错误或解析细节带回页面。
            throw new IllegalStateException("服务器返回的监控数据不完整或格式不受支持。", exception);
        }
    }

    private static String section(Map<String, StringBuilder> sections, String name) {
        var value = sections.get("__HUASSH_" + name + "__");
        if (value == null) throw new IllegalArgumentException();
        return value.toString().trim();
    }

    private static long[] cpu(String line) {
        String[] fields = line.split("\\s+");
        if (fields.length < 5 || !fields[0].equals("cpu")) throw new IllegalArgumentException();
        long[] values = Arrays.stream(fields).skip(1).limit(8).mapToLong(ServerMetricsPort::counter).toArray();
        long total = 0;
        for (long value : values) total = Math.addExact(total, value);
        // guest/guest_nice 已包含在 user/nice，不能重复累加；iowait 按空闲时间处理。
        return new long[]{total, values[3] + (values.length > 4 ? values[4] : 0)};
    }

    private static ServerMetricsEntity.Disk disk(String output) {
        if (output.isBlank()) return null;
        for (String line : output.split("\\n")) {
            String[] fields = line.trim().split("\\s+");
            if (fields.length < 6 || !fields[fields.length - 1].equals("/")) continue;
            int end = fields.length;
            long total = kib(fields[end - 5]), used = kib(fields[end - 4]), available = kib(fields[end - 3]);
            double percent = number(fields[end - 2].replace("%", ""));
            if (total == 0 || used > total || available > total || percent > 100) throw new IllegalArgumentException();
            return new ServerMetricsEntity.Disk(total, used, available, percent);
        }
        return null;
    }

    private static long counter(String value) {
        long parsed = Long.parseLong(value);
        if (parsed < 0 || parsed > MAX_SAFE_INTEGER) throw new IllegalArgumentException();
        return parsed;
    }

    private static long kib(String value) {
        long bytes = Math.multiplyExact(counter(value), 1024L);
        if (bytes > MAX_SAFE_INTEGER) throw new IllegalArgumentException();
        return bytes;
    }

    private static double number(String value) {
        double parsed = Double.parseDouble(value);
        if (!Double.isFinite(parsed) || parsed < 0) throw new IllegalArgumentException();
        return parsed;
    }

    @PreDestroy
    public void shutdown() {
        deadlines.shutdownNow();
        activeChannels.forEach(ChannelExec::disconnect);
    }
}
