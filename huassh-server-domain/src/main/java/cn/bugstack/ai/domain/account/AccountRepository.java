package cn.bugstack.ai.domain.account;

import java.util.List;

public interface AccountRepository {
    record Account(String id, String username, String passwordHash, String role, boolean enabled) {}
    Account find(String username);
    Account findById(String id);
    void create(Account account);
    /** 仅配置内置管理员和测试用户；更新时保留原有用户 ID 和业务数据。 */
    void configureBuiltInAccount(String id, String username, String passwordHash, String role);
    /** 只降权其他旧管理员，不修改他们的密码、ID、启用状态或所属数据。 */
    void demoteOtherAdministrators();
    List<Account> users();
}
