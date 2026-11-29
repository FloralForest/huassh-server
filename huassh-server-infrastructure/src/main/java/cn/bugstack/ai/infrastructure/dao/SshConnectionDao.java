package cn.bugstack.ai.infrastructure.dao;

import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.SshConnectionRecord;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Record7;
import org.jooq.Records;
import org.jooq.ResultQuery;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.SSH_CONNECTION;
import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.SSH_CONNECTION_CONFIG;

@Repository
@Profile("dev")
public class SshConnectionDao {
    private final DSLContext dsl;

    public SshConnectionDao(DSLContext dsl) {
        this.dsl = dsl;
    }

    public long insertAndGetId(SshConnectionRecord record) {
        var connection = SSH_CONNECTION;
        // 显式写入连接基本信息，不写凭据；主键和其他默认字段由数据库生成。
        return dsl.insertInto(connection)
                .set(connection.CONNECTION_ID, record.getConnectionId())
                .set(connection.CONNECTION_NAME, record.getConnectionName())
                .set(connection.HOST, record.getHost())
                .set(connection.PORT, record.getPort())
                .set(connection.USERNAME, record.getUsername())
                .set(connection.USER_ID, record.getUserId())
                .returningResult(connection.ID)
                .fetchSingle()
                .value1();
    }

    public Optional<ConnectionSummary> findByUserAndId(String userId, String connectionId) {
        return selectSummaries(visibleTo(userId).and(SSH_CONNECTION.CONNECTION_ID.eq(connectionId)))
                .fetchOptional(Records.mapping(ConnectionSummary::new));
    }

    public List<ConnectionSummary> findAllByUser(String userId) {
        return selectSummaries(visibleTo(userId)).fetch(Records.mapping(ConnectionSummary::new));
    }

    // 查询主表或配置表都必须限定所属用户，并排除逻辑删除的连接。
    static Condition visibleTo(String userId) {
        return SSH_CONNECTION.USER_ID.eq(userId).and(SSH_CONNECTION.DELETED.eq((byte) 0));
    }

    private ResultQuery<Record7<String, String, String, Integer, String, Integer, Integer>> selectSummaries(Condition condition) {
        var connection = SSH_CONNECTION;
        var config = SSH_CONNECTION_CONFIG;

        // 只取摘要所需字段，不读凭据；未设置额外配置的连接也应出现在列表中。
        return dsl.select(connection.CONNECTION_ID, connection.CONNECTION_NAME,
                          connection.HOST, connection.PORT, connection.USERNAME,
                          config.CONNECT_TIMEOUT, config.KEEPALIVE_INTERVAL)
                .from(connection)
                .leftJoin(config).on(connection.CONNECTION_ID.eq(config.CONNECTION_ID))
                .where(condition)
                .orderBy(connection.CREATED_AT.desc(), connection.ID.desc());
    }

    public record ConnectionSummary(String connectionId, String name, String host, Integer port,
                                    String username, Integer connectTimeoutSeconds, Integer keepaliveSeconds) {
    }
}
