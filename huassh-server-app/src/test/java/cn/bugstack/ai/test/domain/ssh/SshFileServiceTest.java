package cn.bugstack.ai.test.domain.ssh;

import cn.bugstack.ai.domain.ssh.adapter.port.ISftpDirectoryPort;
import cn.bugstack.ai.domain.ssh.adapter.repository.ISshConnectionRepository;
import cn.bugstack.ai.domain.ssh.model.entity.RemoteDirectoryEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.service.file.SshFileService;
import org.junit.Before;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class SshFileServiceTest {
    private ISshConnectionRepository repository;
    private ISftpDirectoryPort port;
    private SshFileService service;

    @Before
    public void setup() {
        repository = mock(ISshConnectionRepository.class);
        port = mock(ISftpDirectoryPort.class);
        service = new SshFileService(repository, port);
    }

    @Test
    public void checksOwnerBeforeListingAndDoesNotReadCredentials() {
        when(repository.queryConnectionById("owner", "ssh-1")).thenReturn(SshConnectionEntity.builder().build());
        var directory = new RemoteDirectoryEntity("/root", "/", List.of(), false);
        when(port.list("ssh-1", ".")).thenReturn(directory);
        assertSame(directory, service.list("owner", "ssh-1", null));
        var order = inOrder(repository, port);
        order.verify(repository).queryConnectionById("owner", "ssh-1");
        order.verify(port).list("ssh-1", ".");
        verify(repository, never()).queryConnectionForAuth(anyString(), anyString());
    }

    @Test
    public void anotherUserCannotReachExistingInMemorySession() {
        assertThrows(IllegalArgumentException.class, () -> service.list("other", "ssh-1", "/root"));
        verify(repository).queryConnectionById("other", "ssh-1");
        verifyNoInteractions(port);
    }

    @Test
    public void invalidInputsDoNotReachRepositoryOrSftp() {
        assertThrows(IllegalArgumentException.class, () -> service.list(null, "ssh-1", "."));
        assertThrows(IllegalArgumentException.class, () -> service.list("owner", " ", "."));
        assertThrows(IllegalArgumentException.class, () -> service.list("owner", "ssh-1", "/a\0b"));
        assertThrows(IllegalArgumentException.class, () -> service.list("owner", "ssh-1", "x".repeat(4097)));
        verifyNoInteractions(repository, port);
    }

    @Test
    public void preservesLiteralPathsWithoutShellInterpolation() {
        when(repository.queryConnectionById("owner", "ssh-1")).thenReturn(SshConnectionEntity.builder().build());
        String path = "/目录/a b's[*]?\\line\nname; echo test ";
        service.list("owner", "ssh-1", path);
        verify(port).list("ssh-1", path);
    }
}
