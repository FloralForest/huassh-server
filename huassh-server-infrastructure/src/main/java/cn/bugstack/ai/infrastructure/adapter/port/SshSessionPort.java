package cn.bugstack.ai.infrastructure.adapter.port;

import cn.bugstack.ai.domain.ssh.adapter.port.ISshSessionPort;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
public class SshSessionPort implements ISshSessionPort {

    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    /**
     * 建立 SSH 连接
     *
     * @param connectionId 连接ID
     * @param host         主机地址
     * @param port         端口
     * @param username     用户名
     * @param password     密码（密码认证时）
     * @param privateKey   私钥（密钥认证时）
     * @return 是否连接成功
     */
    public boolean connect(String connectionId, String host, int port, String username,
                           String password, String privateKey) {
        return connect(connectionId, host, port, username, password, privateKey, new SshConnectionConfigEntity());
    }

    @Override
    public boolean connect(String connectionId, String host, int port, String username,
                           String password, String privateKey, SshConnectionConfigEntity config) {
        // 如果已连接，先断开
        disconnect(connectionId);

        Session session = null;
        try {
            config.withDefaults();
            // 每次只加载当前连接的凭据，避免共享 JSch 实例串用身份。
            JSch jsch = new JSch();
            var trustedHosts = Path.of(System.getProperty("user.home"), ".ssh", "known_hosts");
            if (config.getKnownHosts() != null && !config.getKnownHosts().isBlank()) {
                jsch.setKnownHosts(new ByteArrayInputStream(config.getKnownHosts().getBytes(StandardCharsets.UTF_8)));
            } else if (Files.isRegularFile(trustedHosts)) {
                jsch.setKnownHosts(trustedHosts.toString());
            }
            session = jsch.getSession(username, host, port);
            session.setConfig("StrictHostKeyChecking", config.getStrictHostKeyCheck() ? "yes" : "no");
            session.setServerAliveInterval(Math.max(0, Math.min(config.getKeepaliveInterval(), 3600)) * 1000);
            if (config.getCompression()) {
                session.setConfig("compression.s2c", "zlib@openssh.com,zlib,none");
                session.setConfig("compression.c2s", "zlib@openssh.com,zlib,none");
            }

            if (privateKey != null && !privateKey.isEmpty()) {
                // 私钥认证
                jsch.addIdentity(connectionId, privateKey.getBytes(StandardCharsets.UTF_8), null, null);
            } else if (password != null && !password.isEmpty()) {
                // 密码认证
                session.setPassword(password);
            } else {
                log.error("SSH连接失败：未提供认证信息 connectionId={}", connectionId);
                return false;
            }

            session.connect(Math.max(1, Math.min(config.getConnectTimeout(), 60)) * 1000);
            sessions.put(connectionId, session);
            log.info("SSH连接成功 connectionId={} host={}:{} user={}", connectionId, host, port, username);
            return true;
        } catch (JSchException e) {
            if (session != null) session.disconnect();
            log.error("SSH连接失败 connectionId={} host={}:{} error={}", connectionId, host, port, e.getMessage());
            return false;
        }
    }

    /**
     * 断开 SSH 连接
     *
     * @param connectionId 连接ID
     */
    public void disconnect(String connectionId) {
        Session session = sessions.remove(connectionId);
        if (session != null && session.isConnected()) {
            session.disconnect();
            log.info("SSH连接已断开 connectionId={}", connectionId);
        }
    }

    /**
     * 检查连接是否活跃
     *
     * @param connectionId 连接ID
     * @return 是否已连接
     */
    public boolean isConnected(String connectionId) {
        Session session = sessions.get(connectionId);
        return session != null && session.isConnected();
    }

    /**
     * 获取会话
     *
     * @param connectionId 连接ID
     * @return JSch Session
     */
    public Session getSession(String connectionId) {
        return sessions.get(connectionId);
    }
}

