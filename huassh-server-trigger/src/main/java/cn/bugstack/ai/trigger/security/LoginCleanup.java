package cn.bugstack.ai.trigger.security;

import cn.bugstack.ai.domain.ssh.service.terminal.SshTerminalService;
import cn.bugstack.ai.domain.ssh.service.connection.SshConnectionService;
import cn.bugstack.ai.types.security.Access;
import jakarta.servlet.http.*;
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean;
import org.springframework.context.annotation.*;

@Configuration
@Profile("dev")
public class LoginCleanup {
    @Bean ServletListenerRegistrationBean<HttpSessionListener> logoutCleanup(SshTerminalService terminals, SshConnectionService connections) {
        return new ServletListenerRegistrationBean<>(new HttpSessionListener() {
            @Override public void sessionDestroyed(HttpSessionEvent event) {
                String lease = (String) event.getSession().getAttribute("HUASSH_ACCESS_LEASE");
                if (lease == null) return;
                Access.revoke(lease);
                terminals.closeLogin(lease);
                connections.closeLogin(lease);
            }
        });
    }
}
