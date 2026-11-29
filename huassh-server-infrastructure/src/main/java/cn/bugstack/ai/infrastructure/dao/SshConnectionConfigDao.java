package cn.bugstack.ai.infrastructure.dao;

import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.SshConnectionConfigRecord;
import org.jooq.DSLContext;
import org.jooq.Records;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

import java.util.Optional;

import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.SSH_CONNECTION;
import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.SSH_CONNECTION_CONFIG;
import static org.jooq.impl.DSL.val;

@Repository
@Profile("dev")
public class SshConnectionConfigDao {
    private final DSLContext dsl;

    public SshConnectionConfigDao(DSLContext dsl) {
        this.dsl = dsl;
    }

    public void upsert(String userId, SshConnectionConfigRecord values) {
        var c = SSH_CONNECTION_CONFIG;
        // 只从该用户未删除的连接插入配置；命中 connection_id 唯一键时在同一条 SQL 更新。
        dsl.insertInto(c, c.CONNECTION_ID, c.CONNECT_TIMEOUT, c.KEEPALIVE_INTERVAL, c.STARTUP_COMMAND,
                        c.COMPRESSION, c.STRICT_HOST_KEY_CHECK, c.KNOWN_HOSTS)
                .select(dsl.select(SSH_CONNECTION.CONNECTION_ID,
                                val(values.getConnectTimeout()), val(values.getKeepaliveInterval()),
                                val(values.getStartupCommand(), c.STARTUP_COMMAND.getDataType()),
                                val(values.getCompression()), val(values.getStrictHostKeyCheck()),
                                val(values.getKnownHosts(), c.KNOWN_HOSTS.getDataType()))
                        .from(SSH_CONNECTION)
                        .where(SshConnectionDao.ownedConnection(userId, values.getConnectionId())))
                .onDuplicateKeyUpdate()
                .set(c.CONNECT_TIMEOUT, values.getConnectTimeout())
                .set(c.KEEPALIVE_INTERVAL, values.getKeepaliveInterval())
                .set(c.STARTUP_COMMAND, values.getStartupCommand())
                .set(c.COMPRESSION, values.getCompression())
                .set(c.STRICT_HOST_KEY_CHECK, values.getStrictHostKeyCheck())
                .set(c.KNOWN_HOSTS, values.getKnownHosts())
                .execute();
    }

    public Optional<SshConnectionConfigRecord> findDetails(String userId, String connectionId) {
        var c = SSH_CONNECTION_CONFIG;
        return dsl.select(c.fields()).from(c)
                .join(SSH_CONNECTION).on(c.CONNECTION_ID.eq(SSH_CONNECTION.CONNECTION_ID))
                .where(SshConnectionDao.ownedConnection(userId, connectionId))
                .fetchOptional(row -> row.into(c));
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
