package cn.bugstack.ai.types.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** HTTP 身份只由安全过滤器建立；异步任务显式携带不可变快照，不依赖线程继承。 */
public final class Access {
    public record Actor(String id, String name, String role, String lease) {}
    private record Lease(Actor actor, long expiresAt) {}
    private static final ConcurrentHashMap<String, Lease> LEASES = new ConcurrentHashMap<>();
    private static final ThreadLocal<Actor> CURRENT = new ThreadLocal<>();
    private Access() {}
    public static void register(Actor actor) { LEASES.put(actor.lease(), new Lease(actor, System.currentTimeMillis() + 30 * 60_000L)); }
    /** 只续期仍有效的租约，和注销并发时不能重新创建已撤销的权限。 */
    public static void refresh(Actor actor) {
        long now = System.currentTimeMillis();
        Lease value = LEASES.computeIfPresent(actor.lease(), (key, old) -> old.expiresAt() > now && old.actor().equals(actor)
                ? new Lease(actor, now + 30 * 60_000L) : null);
        if (value == null) throw new SecurityException("登录已失效");
    }
    public static Actor lease(String key) {
        Lease value = key == null ? null : LEASES.get(key);
        if (value == null || value.expiresAt() <= System.currentTimeMillis()) throw new SecurityException("登录已失效");
        return value.actor();
    }
    public static void revoke(String key) { if (key != null) LEASES.remove(key); }
    public static Actor require() {
        Actor actor = CURRENT.get();
        if (actor == null || !lease(actor.lease()).id().equals(actor.id())) throw new SecurityException("请先登录");
        return actor;
    }
    public static <T> T as(Actor actor, Supplier<T> action) {
        lease(actor.lease());
        Actor previous = CURRENT.get();
        CURRENT.set(actor);
        try { return action.get(); } finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
    }
    public static void run(Actor actor, Runnable action) { as(actor, () -> { action.run(); return null; }); }
    public static String userId() { return require().id(); }
    public static void owner(String id) { if (!userId().equals(id)) throw new SecurityException("资源不存在或无权访问"); }
    /** 客户端编号仅表示业务范围；服务器绑定真实账号后派生，不能冒充另一个账号。 */
    public static String chatUser(String scope) {
        if (scope == null || scope.isBlank() || scope.length() > 128) throw new IllegalArgumentException("无效会话范围");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(scope.getBytes(StandardCharsets.UTF_8));
            return userId() + ":" + HexFormat.of().formatHex(digest).substring(0, 24);
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
