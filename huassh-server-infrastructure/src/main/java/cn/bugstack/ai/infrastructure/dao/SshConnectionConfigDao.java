package cn.bugstack.ai.infrastructure.dao;

import org.jooq.DSLContext;
import org.jooq.Records;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

import java.util.Optional;

import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.SSH_CONNECTION;
import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.SSH_CONNECTION_CONFIG;

@Repository
@Profile("dev")
public class SshConnectionConfigDao {
    private final DSLContext dsl;

    public SshConnectionConfigDao(DSLContext dsl) {
        this.dsl = dsl;
    }

    public Optional<ConnectionConfig> findByUserAndId(String userId, String connectionId) {
        var config = SSH_CONNECTION_CONFIG;
        // 配置表没有 user_id，联查主表确认归属；启动命令和 known_hosts 不属于这个读取模型。
        return dsl.select(config.CONNECTION_ID, config.CONNECT_TIMEOUT, config.KEEPALIVE_INTERVAL,
                          config.COMPRESSION, config.STRICT_HOST_KEY_CHECK)
                .from(config)
                .join(SSH_CONNECTION).on(config.CONNECTION_ID.eq(SSH_CONNECTION.CONNECTION_ID))
                .where(SshConnectionDao.visibleTo(userId).and(config.CONNECTION_ID.eq(connectionId)))
                .fetchOptional(Records.mapping(ConnectionConfig::new));
    }

    public record ConnectionConfig(String connectionId, Integer connectTimeoutSeconds, Integer keepaliveSeconds,
                                   Byte compression, Byte strictHostKeyCheck) {
    }
}
