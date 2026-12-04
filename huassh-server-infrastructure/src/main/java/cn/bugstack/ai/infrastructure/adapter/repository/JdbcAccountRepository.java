package cn.bugstack.ai.infrastructure.adapter.repository;

import cn.bugstack.ai.domain.account.AccountRepository;
import cn.bugstack.ai.domain.account.AccountPolicy;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import java.util.List;
import static org.jooq.impl.DSL.*;

@Repository
@Profile("dev")
public class JdbcAccountRepository implements AccountRepository {
    private final DSLContext dsl;
    public JdbcAccountRepository(DSLContext dsl) { this.dsl = dsl; }
    private Account account(Record row) {
        return row == null ? null : new Account(row.get("id", String.class), row.get("username", String.class),
                row.get("password_hash", String.class), row.get("role", String.class), row.get("enabled", Boolean.class));
    }
    public Account find(String username) { return account(dsl.selectFrom(table("app_user")).where(field("username").eq(username)).fetchOne()); }
    public Account findById(String id) { return account(dsl.selectFrom(table("app_user")).where(field("id").eq(id)).fetchOne()); }
    public void create(Account value) {
        dsl.insertInto(table("app_user")).columns(field("id"), field("username"), field("password_hash"), field("role"), field("enabled"))
                .values(value.id(), value.username(), value.passwordHash(), value.role(), value.enabled()).execute();
    }
    public void configureBuiltInAccount(String id, String username, String passwordHash, String role) {
        if (!(AccountPolicy.ADMIN_USERNAME.equals(username) && "ADMIN".equals(role)
                || AccountPolicy.TEST_USERNAME.equals(username) && "USER".equals(role)))
            throw new IllegalArgumentException("不是约定的内置账号配置");
        // 双重限定用户 ID 和内置账号名称；不改名、换 ID 或触及其他账号的数据。
        int changed = dsl.update(table("app_user")).set(field("password_hash"), passwordHash)
                .set(field("role"), role).set(field("enabled"), true)
                .where(field("id").eq(id)).and(field("username").eq(username)).execute();
        if (changed != 1) throw new IllegalStateException("内置账号初始化失败");
    }
    public void demoteOtherAdministrators() {
        dsl.update(table("app_user")).set(field("role"), "USER")
                .where(field("role").eq("ADMIN")).and(field("username").ne(AccountPolicy.ADMIN_USERNAME)).execute();
    }
    public List<Account> users() {
        return dsl.selectFrom(table("app_user")).where(field("role").ne("GUEST")).orderBy(field("created_at").desc()).limit(100).fetch(this::account);
    }
}
