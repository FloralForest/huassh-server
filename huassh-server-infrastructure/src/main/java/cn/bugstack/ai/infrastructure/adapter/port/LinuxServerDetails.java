package cn.bugstack.ai.infrastructure.adapter.port;

import cn.bugstack.ai.domain.ssh.model.entity.ServerDetailsEntity;
import cn.bugstack.ai.domain.ssh.model.entity.ServerMetricsEntity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class LinuxServerDetails {
    private LinuxServerDetails() { }
    private static final long MAX_SAFE = 9007199254740991L;
    private static final Set<String> PSEUDO = Set.of("proc", "sysfs", "devpts", "cgroup", "cgroup2", "securityfs",
            "debugfs", "tracefs", "pstore", "mqueue", "hugetlbfs", "fusectl", "configfs", "binfmt_misc", "autofs", "rpc_pipefs");
    private static final Pattern DF = Pattern.compile("^.+?\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)%\\s+(.+)$");

    // 只投影 stat 中的 PID、启动 tick、CPU tick、RSS 和 comm；不读 cmdline/environ。
    static final String PROCESS_AWK = """
            {
              if (!match($0, /^.*\\) /)) next;
              end=RLENGTH; begin=index($0,"(");
              if (begin<2 || split(substr($0,end+1),a," ")<22) next;
              pid=substr($0,1,begin-2); name=substr($0,begin+1,end-begin-2);
              if (pid !~ /^[0-9]+$/ || a[12] !~ /^[0-9]+$/ || a[13] !~ /^[0-9]+$/ || a[20] !~ /^[0-9]+$/ || a[22] !~ /^[0-9]+$/) next;
              gsub(/[[:cntrl:]]/,"?",name);
              printf "%s\\t%s\\t%s\\t%s\\t%s\\t%s\\n",pid,a[20],a[12],a[13],a[22],name;
            }
            """;
    static final String COMMAND = """
            LC_ALL=C; export LC_ALL
            [ "$(uname -s)" = Linux ] || exit 42
            processes() {
              set --; n=0
              for f in /proc/[0-9]*/stat; do
                [ -r "$f" ] || continue
                if [ "$n" -ge 1024 ]; then printf '#truncated\\t1\\n'; break; fi
                set -- "$@" "$f"; n=$((n+1))
              done
              [ "$n" -gt 0 ] || return
              awk '
            """ + PROCESS_AWK + """
              ' "$@" 2>/dev/null
            }
            printf '__HUASSH_MOUNTS__\\n'
            awk '{for(i=7;i<=NF;i++)if($i=="-"){print $5 "\\t" $(i+1);break} if(++n==256)exit}' /proc/self/mountinfo 2>/dev/null
            printf '__HUASSH_SPACE__\\n'; df -Pkl 2>/dev/null
            printf '__HUASSH_INODES__\\n'; df -Pil 2>/dev/null
            printf '__HUASSH_BLOCKS__\\n'
            for p in /sys/block/*; do
              [ -d "$p" ] || continue
              n=${p##*/}; case "$n" in loop*|ram*|zram*) continue;; esac
              printf '%s\\n' "$n"
            done
            printf '__HUASSH_UPTIME__\\n'; cat /proc/uptime
            printf '__HUASSH_IO__\\n'
            awk '$3 !~ /^(loop|ram|zram)[0-9]/ {print; if(++n==128){print "#truncated";exit}}' /proc/diskstats 2>/dev/null
            printf '__HUASSH_CLOCK__\\n'; getconf CLK_TCK 2>/dev/null; getconf PAGESIZE 2>/dev/null
            printf '__HUASSH_TIME0__\\n'; cat /proc/uptime
            printf '__HUASSH_PROC0__\\n'; processes
            sleep 0.25
            printf '__HUASSH_TIME1__\\n'; cat /proc/uptime
            printf '__HUASSH_PROC1__\\n'; processes
            exit 0
            """;

    public static ServerDetailsEntity parse(String output, long sampledAt) {
        try {
            if (output.length() > 524288) throw new IllegalArgumentException();
            var sections = sections(output);
            var warnings = new ArrayList<String>();
            var space = df(section(sections, "SPACE"));
            var inodes = df(section(sections, "INODES"));
            var mounts = new LinkedHashMap<String, ServerDetailsEntity.Mount>();
            String[] mountLines = section(sections, "MOUNTS").split("\\n");
            for (String line : mountLines) {
                String[] fields = line.split("\\t", 2);
                if (fields.length != 2 || PSEUDO.contains(fields[1])) continue;
                String path = unescape(fields[0]);
                if (!path.startsWith("/") || path.length() > 4096 || fields[1].length() > 64) continue;
                long[] size = space.get(path), inode = inodes.get(path);
                var disk = size == null ? null : new ServerMetricsEntity.Disk(bytes(size[0], 1024), bytes(size[1], 1024), bytes(size[2], 1024), size[3]);
                var node = inode == null ? null : new ServerDetailsEntity.Inodes(inode[0], inode[1], inode[3]);
                mounts.put(path, new ServerDetailsEntity.Mount(display(path), fields[1], disk, node));
            }
            var orderedMounts = mounts.values().stream().sorted(Comparator
                    .comparing((ServerDetailsEntity.Mount item) -> !item.mountPoint().equals("/"))
                    .thenComparing(ServerDetailsEntity.Mount::mountPoint)).limit(64).toList();
            boolean mountLimit = mountLines.length >= 256 || mounts.size() > 64;
            if (orderedMounts.isEmpty()) warnings.add("挂载点信息暂不可用。");
            else if (orderedMounts.stream().anyMatch(item -> item.space() == null)) warnings.add("部分挂载点容量不可用；不主动读取网络文件系统。");

            var blocks = new HashSet<>(List.of(section(sections, "BLOCKS").split("\\n")));
            var disks = new ArrayList<ServerDetailsEntity.DiskIo>();
            if (section(sections, "IO").contains("#truncated")) warnings.add("磁盘统计项过多，部分设备的 IO 数据已截断。");
            // diskstats 的扇区计数固定按 512 字节换算，与设备的物理扇区大小无关；不叠加设备层。
            for (String line : section(sections, "IO").split("\\n")) {
                String[] fields = line.trim().split("\\s+");
                if (fields.length < 14 || !blocks.contains(fields[2]) || fields[2].length() > 64) continue;
                if (disks.size() == 64) { warnings.add("块设备过多，IO 指标仅展示前 64 个。"); break; }
                disks.add(new ServerDetailsEntity.DiskIo(fields[2], bytes(counter(fields[5]), 512),
                        bytes(counter(fields[9]), 512), counter(fields[3]), counter(fields[7])));
            }
            if (disks.isEmpty()) warnings.add("磁盘 IO 指标暂不可用。");
            double uptime = number(first(section(sections, "UPTIME")));
            var cpuTop = new ArrayList<ServerDetailsEntity.Process>();
            var memoryTop = new ArrayList<ServerDetailsEntity.Process>();
            int visible = 0;
            boolean processLimit = section(sections, "PROC0").contains("#truncated") || section(sections, "PROC1").contains("#truncated");
            try {
                String[] clock = section(sections, "CLOCK").split("\\s+");
                long hz = counter(clock[0]), pageSize = counter(clock[1]);
                double seconds = number(first(section(sections, "TIME1"))) - number(first(section(sections, "TIME0")));
                if (hz < 1 || pageSize < 1 || seconds <= 0 || seconds > 60) throw new IllegalArgumentException();
                var before = processes(section(sections, "PROC0"));
                var after = processes(section(sections, "PROC1"));
                visible = after.size();
                for (var item : after.values()) {
                    var old = before.get(item.pid());
                    // PID 和启动 tick 必须同时一致，不能把退出后复用的 PID 当成同一个进程。
                    Double cpu = old != null && old.start() == item.start() && item.cpu() >= old.cpu()
                            ? (item.cpu() - old.cpu()) / (seconds * hz) * 100 : null;
                    var row = new ServerDetailsEntity.Process(item.pid(), display(item.name()), cpu, bytes(item.pages(), pageSize));
                    memoryTop.add(row);
                    if (cpu != null) cpuTop.add(row);
                }
                cpuTop.sort(Comparator.comparing(ServerDetailsEntity.Process::cpuPercent).reversed()
                        .thenComparing(Comparator.comparingLong(ServerDetailsEntity.Process::memoryBytes).reversed()).thenComparingLong(ServerDetailsEntity.Process::pid));
                memoryTop.sort(Comparator.comparingLong(ServerDetailsEntity.Process::memoryBytes).reversed().thenComparingLong(ServerDetailsEntity.Process::pid));
                if (visible == 0) warnings.add("当前用户没有可读取的进程样本。");
            } catch (RuntimeException ignored) {
                cpuTop.clear(); memoryTop.clear();
                warnings.add("进程指标暂不可用，请检查读取权限及 getconf/awk 支持。");
            }
            return new ServerDetailsEntity(sampledAt, uptime, orderedMounts, mountLimit, List.copyOf(disks),
                    cpuTop.stream().limit(10).toList(), memoryTop.stream().limit(10).toList(), visible, processLimit, List.copyOf(warnings));
        } catch (RuntimeException exception) {
            throw new IllegalStateException("服务器返回的扩展监控数据格式不受支持。", exception);
        }
    }

    private record ProcessCounter(long pid, long start, long cpu, long pages, String name) { }
    private static Map<Long, ProcessCounter> processes(String value) {
        var result = new LinkedHashMap<Long, ProcessCounter>();
        for (String line : value.split("\\n")) {
            if (line.startsWith("#")) continue;
            String[] fields = line.split("\\t", 6);
            if (fields.length != 6 || fields[5].isBlank() || fields[5].length() > 256) continue;
            if (result.size() == 1024) break;
            try {
                long pid = counter(fields[0]);
                if (pid == 0) continue;
                var item = new ProcessCounter(pid, counter(fields[1]), Math.addExact(counter(fields[2]), counter(fields[3])), counter(fields[4]), fields[5]);
                if (result.putIfAbsent(pid, item) != null) throw new IllegalArgumentException();
            } catch (NumberFormatException ignored) { /* 退出中的进程可留下不完整记录，不影响其他进程。 */ }
        }
        return result;
    }

    private static Map<String, long[]> df(String output) {
        var result = new HashMap<String, long[]>();
        for (String line : output.split("\\n")) {
            var match = DF.matcher(line);
            if (!match.matches()) continue;
            long total = counter(match.group(1)), used = counter(match.group(2)), available = counter(match.group(3)), percent = counter(match.group(4));
            if (total == 0 || used > total || available > total || percent > 100) continue;
            result.put(unescape(match.group(5)), new long[]{total, used, available, percent});
        }
        return result;
    }

    private static Map<String, StringBuilder> sections(String output) {
        var result = new HashMap<String, StringBuilder>();
        StringBuilder current = null;
        for (String line : output.split("\\r?\\n")) {
            if (line.matches("__HUASSH_[A-Z0-9]+__")) {
                current = new StringBuilder();
                if (result.putIfAbsent(line, current) != null) throw new IllegalArgumentException();
            } else if (current != null) current.append(line).append('\n');
        }
        return result;
    }
    private static String section(Map<String, StringBuilder> sections, String name) {
        var value = sections.get("__HUASSH_" + name + "__");
        return value == null ? "" : value.toString();
    }
    private static String first(String value) { return value.split("\\s+")[0]; }
    private static String unescape(String value) {
        // mountinfo 使用固定的八进制转义；不能把末尾的空格路径 trim 掉。
        return value.replace("\\040", " ").replace("\\011", "\t").replace("\\012", "\n").replace("\\134", "\\");
    }
    private static String display(String value) { return value.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t").replaceAll("[\\x00-\\x1f\\x7f]", "?"); }
    private static long counter(String value) {
        long parsed = Long.parseLong(value);
        if (parsed < 0 || parsed > MAX_SAFE) throw new IllegalArgumentException();
        return parsed;
    }
    private static long bytes(long value, long multiplier) {
        long bytes = Math.multiplyExact(value, multiplier);
        if (bytes > MAX_SAFE) throw new IllegalArgumentException();
        return bytes;
    }
    private static double number(String value) {
        double parsed = Double.parseDouble(value);
        if (!Double.isFinite(parsed) || parsed < 0) throw new IllegalArgumentException();
        return parsed;
    }
}
