package cn.bugstack.ai.trigger.security;

import cn.bugstack.ai.domain.account.AccountRepository;
import cn.bugstack.ai.domain.account.AccountPolicy;
import cn.bugstack.ai.types.security.Access;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@Profile("dev")
@RequestMapping(produces = "application/json")
public class AccountController implements ApplicationRunner {
    private final AccountRepository accounts;
    private final PasswordEncoder passwords;
    private final HttpSessionSecurityContextRepository contexts;
    private final HttpSessionCsrfTokenRepository csrf;
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();
    private record Attempt(int count, long until) {}
    private record User(String id, String username, String role) {}
    public record Login(String username, String password) {}
    @Value("${huassh.auth.test-account-enabled:true}") private boolean testAccountEnabled;
    private final String dummy;
    public AccountController(AccountRepository accounts, PasswordEncoder passwords, HttpSessionSecurityContextRepository contexts, HttpSessionCsrfTokenRepository csrf) {
        this.accounts = accounts; this.passwords = passwords; this.contexts = contexts; this.csrf = csrf;
        dummy = passwords.encode(UUID.randomUUID().toString());
    }
    @Override public void run(ApplicationArguments arguments) {
        // 唯一管理员固定为 huayvshu，先移除旧管理员权限，失败则阻止启动，不能继续带着旧权限运行。
        accounts.demoteOtherAdministrators();
        ensureBuiltIn(AccountPolicy.ADMIN_USERNAME, "huayvshu", "ADMIN");
        if (testAccountEnabled) {
            ensureBuiltIn(AccountPolicy.TEST_USERNAME, "admin", "USER");
        }
    }
    private void ensureBuiltIn(String username, String password, String role) {
        var existing = accounts.find(username);
        if (existing == null) {
            accounts.create(new AccountRepository.Account(id(), username, passwords.encode(password), role, true));
        } else if (!existing.enabled() || !role.equals(existing.role()) || existing.passwordHash() == null
                || !passwords.matches(password, existing.passwordHash())) {
            // 只统一指定内置账号的凭据，保持用户 ID，因此不会丢失原有服务器和聊天归属。
            accounts.configureBuiltInAccount(existing.id(), username, passwords.encode(password), role);
        }
    }
    private static String id() { return UUID.randomUUID().toString().replace("-", ""); }
    private static User publicUser(Access.Actor actor) { return new User(actor.id(), actor.name(), actor.role()); }
    private Map<String, Object> state(HttpServletRequest request, HttpServletResponse response) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var token = csrf.loadDeferredToken(request, response).get();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("user", authentication != null && authentication.getPrincipal() instanceof Access.Actor actor ? publicUser(actor) : null);
        data.put("csrfToken", token.getToken()); data.put("csrfHeader", token.getHeaderName());
        return Map.of("code", "0000", "data", data);
    }
    @GetMapping("/api/v1/auth/session") public Map<String, Object> session(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store"); return state(request, response);
    }
    private void throttle(HttpServletRequest request) {
        long now = System.currentTimeMillis();
        attempts.entrySet().removeIf(entry -> entry.getValue().until() < now);
        if (attempts.size() > 10000) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        Attempt value = attempts.compute(request.getRemoteAddr(), (key, old) -> old == null ? new Attempt(1, now + 60_000) : new Attempt(old.count() + 1, old.until()));
        if (value.count() > 15) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "操作过于频繁，请稍后再试");
    }
    @PostMapping("/api/v1/auth/login") public Map<String, Object> login(@RequestBody Login input, HttpServletRequest request, HttpServletResponse response) {
        throttle(request);
        if (input.username() == null || input.password() == null || input.username().length() > 64
                || input.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var account = accounts.find(input.username().trim());
        boolean matched = passwords.matches(input.password(), account == null || account.passwordHash() == null ? dummy : account.passwordHash());
        if (!matched || account == null || !account.enabled() || "GUEST".equals(account.role())) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "账号或密码错误");
        return enter(account, request, response);
    }
    private Map<String, Object> enter(AccountRepository.Account account, HttpServletRequest request, HttpServletResponse response) {
        // 切换账号必须先撤销旧租约，不能把旧请求的终端权限继承到新账号。
        var old = request.getSession(false);
        if (old != null) { Access.revoke((String) old.getAttribute("HUASSH_ACCESS_LEASE")); old.invalidate(); }
        var session = request.getSession(true);
        session.setMaxInactiveInterval(30 * 60);
        // 工具执行租约与浏览器会话 Cookie 分离，绝不把 JSESSIONID 写入 AI 上下文。
        var actor = new Access.Actor(account.id(), account.username(), AccountPolicy.role(account), id());
        session.setAttribute("HUASSH_ACCESS_LEASE", actor.lease());
        Access.register(actor);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor, null, List.of(new SimpleGrantedAuthority("ROLE_" + actor.role()))));
        SecurityContextHolder.setContext(context); contexts.saveContext(context, request, response);
        csrf.saveToken(null, request, response);
        return state(request, response);
    }
    @PostMapping("/api/v1/auth/logout") public Map<String, Object> logout(HttpServletRequest request) {
        Access.revoke(Access.require().lease());
        var session = request.getSession(false); if (session != null) session.invalidate();
        SecurityContextHolder.clearContext();
        return Map.of("code", "0000");
    }
    private static void validate(String username, String password) {
        if (username == null || !username.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]{2,31}") || username.startsWith("guest-")
                || password == null || password.length() < 12 || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "账号需3至32位字母数字，密码需12位以上且不超过72字节");
    }
    @GetMapping("/api/v1/admin/users") public Map<String, Object> users() {
        return Map.of("code", "0000", "data", accounts.users().stream().map(value -> new User(value.id(), value.username(), AccountPolicy.role(value))).toList());
    }
    @PostMapping("/api/v1/admin/users") public Map<String, Object> createUser(@RequestBody Login input) {
        validate(input.username(), input.password());
        if (accounts.find(input.username()) != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "账号已存在");
        // 此接口只能创建普通账号，角色由后端决定，拒绝前端提权。
        var account = new AccountRepository.Account(id(), input.username(), passwords.encode(input.password()), "USER", true);
        accounts.create(account);
        return Map.of("code", "0000", "data", new User(account.id(), account.username(), account.role()));
    }
}
