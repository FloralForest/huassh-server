package cn.bugstack.ai.domain.account;

/** 唯一管理员规则由后端统一定义，初始化、会话授权和数据库清理不能各自猜测。 */
public final class AccountPolicy {
    public static final String ADMIN_USERNAME = "huayvshu";
    public static final String TEST_USERNAME = "admin";
    private AccountPolicy() {}

    public static String role(AccountRepository.Account account) {
        return ADMIN_USERNAME.equals(account.username()) && "ADMIN".equals(account.role()) ? "ADMIN" : "USER";
    }
}
