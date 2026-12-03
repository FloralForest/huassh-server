package cn.bugstack.ai.infrastructure.adapter.port;

import cn.bugstack.ai.domain.ssh.adapter.port.ISftpDirectoryPort;
import cn.bugstack.ai.domain.ssh.model.entity.RemoteDirectoryEntity;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpException;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class SftpDirectoryPort implements ISftpDirectoryPort {
    private static final int LIMIT = 1000;
    private final SshSessionPort sessions;
    private final long timeoutMs;
    private final Semaphore reads = new Semaphore(4);
    private final Set<ChannelSftp> activeChannels = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "sftp-directory-deadline");
        thread.setDaemon(true);
        return thread;
    });

    public SftpDirectoryPort(SshSessionPort sessions,
                             @Value("${ssh.sftp.read-timeout-ms:10000}") long timeoutMs) {
        this.sessions = sessions;
        this.timeoutMs = Math.max(100, Math.min(timeoutMs, 60000));
    }

    @Override
    public RemoteDirectoryEntity list(String connectionId, String path) {
        Session session = sessions.getSession(connectionId);
        if (session == null || !session.isConnected()) {
            throw new IllegalStateException("SSH 连接已断开，请重新连接后读取目录。");
        }
        if (!reads.tryAcquire()) throw new IllegalStateException("目录读取繁忙，请稍后刷新。");
        ChannelSftp channel = null;
        ScheduledFuture<?> deadline = null;
        AtomicBoolean timedOut = new AtomicBoolean();
        try {
            channel = (ChannelSftp) session.openChannel("sftp");
            activeChannels.add(channel);
            ChannelSftp current = channel;
            // 只关闭本次 SFTP 通道，不修改共享 Session 的 socket 超时，也不影响终端或 AI。
            deadline = deadlines.schedule(() -> {
                timedOut.set(true);
                current.disconnect();
            }, timeoutMs, TimeUnit.MILLISECONDS);
            channel.connect((int) Math.min(timeoutMs, 5000));
            String canonical = channel.realpath(path);
            var entries = new ArrayList<RemoteDirectoryEntity.Entry>();
            AtomicBoolean truncated = new AtomicBoolean();
            // ls 会解释末段通配符；固定末段为 '.'，并转义反斜杠，按字面量读取特殊目录名。
            String literal = canonical.replace("\\", "\\\\") + (canonical.endsWith("/") ? "." : "/.");
            channel.ls(literal, entry -> {
                String name = entry.getFilename();
                if (".".equals(name) || "..".equals(name)) return ChannelSftp.LsEntrySelector.CONTINUE;
                if (entries.size() == LIMIT) {
                    truncated.set(true);
                    return ChannelSftp.LsEntrySelector.BREAK;
                }
                var attrs = entry.getAttrs();
                String kind = attrs.isDir() ? "directory" : attrs.isReg() ? "file" : "other";
                long size = attrs.getSize();
                // JSON 数字到浏览器后不能丢失整数精度；超大文件只省略大小，不让整个目录查询失败。
                entries.add(new RemoteDirectoryEntity.Entry(name, kind,
                        "file".equals(kind) && size >= 0 && size <= 9007199254740991L ? size : null));
                return ChannelSftp.LsEntrySelector.CONTINUE;
            });
            if (timedOut.get()) throw new IllegalStateException("目录读取超时，请刷新重试。");
            entries.sort(Comparator.comparing((RemoteDirectoryEntity.Entry entry) -> !"directory".equals(entry.kind()))
                    .thenComparing(RemoteDirectoryEntity.Entry::name));
            String parent = "/".equals(canonical) ? null : canonical.substring(0, canonical.lastIndexOf('/'));
            return new RemoteDirectoryEntity(canonical, "".equals(parent) ? "/" : parent,
                    java.util.List.copyOf(entries), truncated.get());
        } catch (JSchException | SftpException exception) {
            if (timedOut.get()) throw new IllegalStateException("目录读取超时，请刷新重试。", exception);
            if (exception instanceof SftpException sftp) {
                if (sftp.id == ChannelSftp.SSH_FX_PERMISSION_DENIED) throw new IllegalArgumentException("没有权限读取该目录。");
                if (sftp.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) throw new IllegalArgumentException("目录不存在或已被删除。");
            }
            throw new IllegalStateException("SFTP 目录读取失败，请确认连接正常且服务器已启用 SFTP。", exception);
        } finally {
            if (deadline != null) deadline.cancel(false);
            if (channel != null) { channel.disconnect(); activeChannels.remove(channel); }
            reads.release();
        }
    }

    @PreDestroy
    public void shutdown() {
        deadlines.shutdownNow();
        // 容器关闭时解除仍在等服务端响应的读取，不能只取消它们的超时任务。
        activeChannels.forEach(ChannelSftp::disconnect);
    }
}
