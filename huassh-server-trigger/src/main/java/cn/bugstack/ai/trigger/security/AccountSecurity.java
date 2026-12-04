package cn.bugstack.ai.trigger.security;

import cn.bugstack.ai.domain.account.AccountRepository;
import cn.bugstack.ai.domain.account.AccountPolicy;
import cn.bugstack.ai.types.security.Access;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import java.io.IOException;
import java.util.Map;
import java.util.List;
import org.springframework.web.cors.CorsConfiguration;

@Configuration
@EnableWebSecurity
public class AccountSecurity {
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }
    @Bean HttpSessionSecurityContextRepository securityContexts() { return new HttpSessionSecurityContextRepository(); }
    @Bean HttpSessionCsrfTokenRepository csrfTokens() { return new HttpSessionCsrfTokenRepository(); }
    @Bean SecurityFilterChain accountChain(HttpSecurity http, HttpSessionSecurityContextRepository contexts,
            HttpSessionCsrfTokenRepository csrf, ObjectMapper json, AccountRepository accounts) throws Exception {
        http.securityMatcher("/api/**")
            .cors(value -> value.configurationSource(request -> {
                var config = new CorsConfiguration();
                config.setAllowedOrigins(java.util.List.of("http://localhost:1420", "http://127.0.0.1:1420", "http://tauri.localhost", "https://tauri.localhost", "tauri://localhost"));
                config.setAllowedMethods(java.util.List.of("GET", "POST", "OPTIONS"));
                config.setAllowedHeaders(java.util.List.of("Content-Type", "Accept", "X-CSRF-TOKEN"));
                config.setAllowCredentials(true); return config;
            }))
            .securityContext(value -> value.securityContextRepository(contexts))
            .csrf(value -> value.csrfTokenRepository(csrf).csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
            .authorizeHttpRequests(value -> value.requestMatchers("/api/v1/auth/session", "/api/v1/auth/login").permitAll()
                    .requestMatchers("/api/v1/admin/**").hasRole("ADMIN").anyRequest().authenticated())
            .exceptionHandling(value -> value.authenticationEntryPoint((request, response, error) -> failure(response, json, 401))
                    .accessDeniedHandler((request, response, error) -> failure(response, json, 403)))
            .requestCache(value -> value.disable()).formLogin(value -> value.disable()).httpBasic(value -> value.disable())
            .logout(value -> value.disable());
        // 每次请求重验账号；异步线程拿快照，注销后租约失效，不能继续调用服务器工具。
        http.addFilterAfter(new OncePerRequestFilter() {
            @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
                var authentication = SecurityContextHolder.getContext().getAuthentication();
                if (authentication == null || !(authentication.getPrincipal() instanceof Access.Actor actor)) { chain.doFilter(request, response); return; }
                var account = accounts.findById(actor.id());
                // 账号降权或改名后撤销旧登录；不能继续信任 Cookie 中历史保存的 ADMIN 身份。
                if (account == null || !account.enabled() || "GUEST".equals(account.role())
                        || !actor.name().equals(account.username()) || !actor.role().equals(AccountPolicy.role(account))) {
                    Access.revoke(actor.lease());
                    var session = request.getSession(false); if (session != null) session.invalidate();
                    SecurityContextHolder.clearContext(); failure(response, json, 401); return;
                }
                // 授权同样从已重验的身份重建，避免旧 Session 中残留 ROLE_ADMIN 绕过唯一管理员规则。
                SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken
                        .authenticated(actor, null, List.of(new SimpleGrantedAuthority("ROLE_" + actor.role()))));
                try {
                    Access.refresh(actor);
                    Access.as(actor, () -> { try { chain.doFilter(request, response); return null; }
                        catch (IOException | ServletException exception) { throw new IllegalStateException(exception); } });
                } catch (SecurityException denied) {
                    var session = request.getSession(false); if (session != null) session.invalidate();
                    SecurityContextHolder.clearContext(); if (!response.isCommitted()) failure(response, json, 401);
                }
            }
        }, SecurityContextHolderFilter.class);
        return http.build();
    }
    static void failure(HttpServletResponse response, ObjectMapper json, int status) throws IOException {
        response.setStatus(status); response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        json.writeValue(response.getWriter(), Map.of("code", Integer.toString(status), "info", status == 401 ? "请先登录" : "无权访问或登录校验已失效"));
    }
}
