package cn.bugstack.ai.test.infrastructure;

import cn.bugstack.ai.infrastructure.adapter.port.SftpDirectoryPort;
import cn.bugstack.ai.infrastructure.adapter.port.SshSessionPort;
import com.jcraft.jsch.*;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class SftpDirectoryPortTest {
    private SshSessionPort sessions;
    private Session session;
    private ChannelSftp channel;
    private SftpDirectoryPort port;

    @Before
    public void setup() throws Exception {
        sessions = mock(SshSessionPort.class);
        session = mock(Session.class);
        channel = mock(ChannelSftp.class);
        port = new SftpDirectoryPort(sessions, 5000);
        when(sessions.getSession("ssh-1")).thenReturn(session);
        when(session.isConnected()).thenReturn(true);
        when(session.openChannel("sftp")).thenReturn(channel);
        when(channel.realpath(anyString())).thenReturn("/root");
    }

    @After
    public void cleanup() { port.shutdown(); }

    private ChannelSftp.LsEntry entry(String name, boolean directory, boolean file, long size) {
        var entry = mock(ChannelSftp.LsEntry.class);
        var attrs = mock(SftpATTRS.class);
        when(entry.getFilename()).thenReturn(name);
        when(entry.getAttrs()).thenReturn(attrs);
        when(attrs.isDir()).thenReturn(directory);
        when(attrs.isReg()).thenReturn(file);
        when(attrs.getSize()).thenReturn(size);
        return entry;
    }

    @Test
    public void listsOnlyMetadataAndClosesOnlySftpChannel() throws Exception {
        var items = List.of(entry(".", true, false, 0), entry("..", true, false, 0),
                entry("中文 空格'\n.txt", false, true, 23), entry("项目", true, false, 4096), entry("链接", false, false, 5));
        doAnswer(call -> {
            var selector = call.getArgument(1, ChannelSftp.LsEntrySelector.class);
            for (var item : items) selector.select(item);
            return null;
        }).when(channel).ls(eq("/root/."), any(ChannelSftp.LsEntrySelector.class));
        var result = port.list("ssh-1", ".");
        assertEquals("/root", result.path());
        assertEquals("/", result.parent());
        assertEquals(3, result.entries().size());
        assertEquals("项目", result.entries().get(0).name());
        assertEquals("directory", result.entries().get(0).kind());
        assertNull(result.entries().get(0).size());
        assertEquals(Long.valueOf(23), result.entries().stream().filter(item -> item.kind().equals("file")).findFirst().orElseThrow().size());
        assertFalse(result.truncated());
        verify(session, never()).openChannel("shell");
        verify(session, never()).openChannel("exec");
        verify(session, never()).setTimeout(anyInt());
        verify(session, never()).disconnect();
        verify(channel).disconnect();
    }

    @Test
    public void treatsGlobAndBackslashDirectoryNamesLiterally() throws Exception {
        String path = "/目录/a*[x]?\\name";
        when(channel.realpath(path)).thenReturn(path);
        port.list("ssh-1", path);
        verify(channel).realpath(path);
        verify(channel).ls(eq("/目录/a*[x]?\\\\name/."), any(ChannelSftp.LsEntrySelector.class));
    }

    @Test
    public void rootHasNoParent() throws Exception {
        when(channel.realpath("/")).thenReturn("/");
        assertNull(port.list("ssh-1", "/").parent());
        verify(channel).ls(eq("/."), any(ChannelSftp.LsEntrySelector.class));
    }

    @Test
    public void stopsAtThousandEntriesWithoutBufferingWholeDirectory() throws Exception {
        var item = entry("item", false, true, 0);
        doAnswer(call -> {
            var selector = call.getArgument(1, ChannelSftp.LsEntrySelector.class);
            for (int index = 0; index < 1000; index++) assertEquals(ChannelSftp.LsEntrySelector.CONTINUE, selector.select(item));
            assertEquals(ChannelSftp.LsEntrySelector.BREAK, selector.select(item));
            return null;
        }).when(channel).ls(anyString(), any(ChannelSftp.LsEntrySelector.class));
        var result = port.list("ssh-1", ".");
        assertEquals(1000, result.entries().size());
        assertTrue(result.truncated());
    }

    @Test
    public void disconnectedSessionDoesNotCreateChannel() throws Exception {
        when(session.isConnected()).thenReturn(false);
        assertThrows(IllegalStateException.class, () -> port.list("ssh-1", "."));
        verify(session, never()).openChannel(anyString());
    }

    @Test
    public void permissionFailureReleasesChannelAndAllowsNextRequest() throws Exception {
        when(channel.realpath("/private")).thenThrow(new SftpException(ChannelSftp.SSH_FX_PERMISSION_DENIED, "server-path-detail"));
        var exception = assertThrows(IllegalArgumentException.class, () -> port.list("ssh-1", "/private"));
        assertEquals("没有权限读取该目录。", exception.getMessage());
        port.list("ssh-1", ".");
        verify(channel, times(2)).disconnect();
        verify(session, never()).disconnect();
    }

    @Test
    public void connectFailureStillReleasesChannel() throws Exception {
        doThrow(new JSchException("subsystem unavailable")).when(channel).connect(anyInt());
        assertThrows(IllegalStateException.class, () -> port.list("ssh-1", "."));
        verify(channel).disconnect();
        verify(session, never()).disconnect();
    }

    @Test(timeout = 4000)
    public void readDeadlineClosesOnlyItsChannelAndUnblocksRequest() throws Exception {
        port.shutdown();
        port = new SftpDirectoryPort(sessions, 150);
        var disconnected = new CountDownLatch(1);
        doAnswer(call -> { disconnected.countDown(); return null; }).when(channel).disconnect();
        doAnswer(call -> {
            assertTrue(disconnected.await(2, TimeUnit.SECONDS));
            throw new SftpException(ChannelSftp.SSH_FX_FAILURE, "pipe closed");
        }).when(channel).ls(anyString(), any(ChannelSftp.LsEntrySelector.class));
        var exception = assertThrows(IllegalStateException.class, () -> port.list("ssh-1", "."));
        assertEquals("目录读取超时，请刷新重试。", exception.getMessage());
        verify(session, never()).setTimeout(anyInt());
        verify(session, never()).disconnect();
    }

    @Test
    public void hugeFileDoesNotLoseSizePrecisionOrBreakDirectory() throws Exception {
        doAnswer(call -> {
            call.getArgument(1, ChannelSftp.LsEntrySelector.class).select(entry("huge", false, true, Long.MAX_VALUE));
            return null;
        }).when(channel).ls(anyString(), any(ChannelSftp.LsEntrySelector.class));
        assertNull(port.list("ssh-1", ".").entries().get(0).size());
    }

    @Test(timeout = 5000)
    public void shutdownReleasesBlockedReadWithoutClosingSharedSsh() throws Exception {
        var started = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        doAnswer(call -> { closed.countDown(); return null; }).when(channel).disconnect();
        doAnswer(call -> {
            started.countDown();
            assertTrue(closed.await(2, TimeUnit.SECONDS));
            throw new SftpException(ChannelSftp.SSH_FX_FAILURE, "closed");
        }).when(channel).ls(anyString(), any(ChannelSftp.LsEntrySelector.class));
        var worker = Executors.newSingleThreadExecutor();
        try {
            var read = worker.submit(() -> assertThrows(IllegalStateException.class, () -> port.list("ssh-1", ".")));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            port.shutdown();
            read.get(2, TimeUnit.SECONDS);
            verify(session, never()).disconnect();
        } finally { closed.countDown(); worker.shutdownNow(); }
    }

    @Test(timeout = 8000)
    public void boundsConcurrentReadsInsteadOfQueuingUnlimitedChannels() throws Exception {
        var started = new CountDownLatch(4);
        var release = new CountDownLatch(1);
        when(session.openChannel("sftp")).thenAnswer(call -> {
            var reader = mock(ChannelSftp.class);
            when(reader.realpath(anyString())).thenReturn("/root");
            doAnswer(list -> {
                started.countDown();
                assertTrue(release.await(3, TimeUnit.SECONDS));
                return null;
            }).when(reader).ls(anyString(), any(ChannelSftp.LsEntrySelector.class));
            return reader;
        });
        var workers = Executors.newFixedThreadPool(4);
        try {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int index = 0; index < 4; index++) tasks.add(workers.submit(() -> port.list("ssh-1", ".")));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertEquals("目录读取繁忙，请稍后刷新。", assertThrows(IllegalStateException.class,
                    () -> port.list("ssh-1", ".")).getMessage());
            release.countDown();
            for (var task : tasks) task.get(2, TimeUnit.SECONDS);
            verify(session, times(4)).openChannel("sftp");
            port.list("ssh-1", ".");
        } finally { release.countDown(); workers.shutdownNow(); }
    }
}
