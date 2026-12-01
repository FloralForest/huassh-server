package cn.bugstack.ai.test.domain.ssh;

import cn.bugstack.ai.domain.ssh.adapter.port.ISshSessionPort;
import cn.bugstack.ai.domain.ssh.adapter.port.ITerminalSessionPort;
import cn.bugstack.ai.domain.ssh.service.terminal.SshTerminalService;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class SshTerminalServiceTest {
    private final ISshSessionPort ssh = mock(ISshSessionPort.class);
    private final ITerminalSessionPort terminal = mock(ITerminalSessionPort.class);
    private final SshTerminalService service = new SshTerminalService(ssh, terminal);

    @Test
    public void sameConnectionOpensInSequence() throws Exception {
        var firstEntered = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        when(ssh.isConnected("ssh-a")).thenReturn(true);
        when(terminal.openTerminal("ssh-a", 80, 24)).thenAnswer(call -> {
            firstEntered.countDown();
            assertTrue(releaseFirst.await(5, SECONDS));
            return "shell-first";
        });
        when(terminal.openTerminal("ssh-a", 100, 24)).thenReturn("shell-second");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> service.openTerminal("ssh-a", 80, 24));
            assertTrue(firstEntered.await(3, SECONDS));
            var second = pool.submit(() -> {
                secondStarted.countDown();
                return service.openTerminal("ssh-a", 100, 24);
            });
            assertTrue(secondStarted.await(3, SECONDS));
            assertThrows(TimeoutException.class, () -> second.get(250, MILLISECONDS));

            releaseFirst.countDown();
            assertEquals("shell-first", first.get(3, SECONDS).getSessionId());
            var latest = second.get(3, SECONDS);
            assertEquals("shell-second", latest.getSessionId());
            assertNull(service.getTerminalSession("shell-first"));
            assertSame(latest, service.getTerminalSession("shell-second"));
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    public void differentConnectionsDoNotWaitEvenOnHashCollision() throws Exception {
        // 两个不同 ID 的哈希相同，排除把阻塞 I/O 放在 Map 的同一个桶锁里。
        var firstEntered = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        when(ssh.isConnected(anyString())).thenReturn(true);
        when(terminal.openTerminal("Aa", 80, 24)).thenAnswer(call -> {
            firstEntered.countDown();
            assertTrue(releaseFirst.await(5, SECONDS));
            return "shell-a";
        });
        when(terminal.openTerminal("BB", 80, 24)).thenReturn("shell-b");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> service.openTerminal("Aa", 80, 24));
            assertTrue(firstEntered.await(3, SECONDS));
            var second = pool.submit(() -> service.openTerminal("BB", 80, 24));
            assertEquals("shell-b", second.get(3, SECONDS).getSessionId());
            releaseFirst.countDown();
            assertEquals("shell-a", first.get(3, SECONDS).getSessionId());
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
    }
}
