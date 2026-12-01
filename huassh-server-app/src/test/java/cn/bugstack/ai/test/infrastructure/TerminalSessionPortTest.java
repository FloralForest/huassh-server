package cn.bugstack.ai.test.infrastructure;

import cn.bugstack.ai.infrastructure.adapter.port.SshSessionPort;
import cn.bugstack.ai.infrastructure.adapter.port.TerminalSessionPort;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.Session;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class TerminalSessionPortTest {
    @Test
    public void keepUtf8UntilEofAndDoNotRetryWrites() throws Exception {
        var ssh = mock(SshSessionPort.class);
        var session = mock(Session.class);
        var shell = mock(ChannelShell.class);
        var output = mock(OutputStream.class);
        var port = new TerminalSessionPort();
        ReflectionTestUtils.setField(port, "sshSessionService", ssh);

        String line = "\u001b[32m终端输出\u001b[0m\r\n";
        // 每次返回一个字节，确保真实 UTF-8 解码器能处理跨包中文。
        var input = new ByteArrayInputStream(line.getBytes(StandardCharsets.UTF_8)) {
            @Override
            public synchronized int read(byte[] bytes, int offset, int length) {
                return super.read(bytes, offset, Math.min(length, 1));
            }

            @Override
            public synchronized int available() {
                return 0;
            }
        };
        when(ssh.getSession("ssh-1")).thenReturn(session);
        when(session.isConnected()).thenReturn(true);
        when(session.openChannel("shell")).thenReturn(shell);
        when(shell.getInputStream()).thenReturn(input);
        when(shell.getOutputStream()).thenReturn(output);
        doThrow(new IOException("模拟写入未确认")).when(output).write(any(byte[].class));

        String terminalId = port.openTerminal("ssh-1", 96, 24);
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (port.sessionExists(terminalId) && System.nanoTime() < deadline) Thread.sleep(10);
            assertFalse("EOF 后读线程应退出", port.sessionExists(terminalId));
            assertEquals(line, port.read(terminalId));
            assertEquals("", port.read(terminalId));
            assertThrows(IllegalStateException.class, () -> port.write(terminalId, "中文\r"));
            verify(output).write("中文\r".getBytes(StandardCharsets.UTF_8));
        } finally {
            port.closeSession(terminalId);
        }
        verify(shell).disconnect();
    }
}
