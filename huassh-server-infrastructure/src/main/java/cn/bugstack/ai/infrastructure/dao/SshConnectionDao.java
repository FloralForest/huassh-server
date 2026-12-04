package cn.bugstack.ai.infrastructure.dao;

import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.SshConnectionRecord;
import cn.bugstack.ai.domain.ssh.model.valobj.ServerOverview;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.Record7;
import org.jooq.Records;
import org.jooq.ResultQuery;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.SSH_CONNECTION;
import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.SSH_CONNECTION_CONFIG;
import static org.jooq.impl.DSL.*;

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

    public long insert(SshConnectionRecord record) {
        return dsl.insertInto(SSH_CONNECTION)
                .set(record)
                .returningResult(SSH_CONNECTION.ID)
                .fetchSingle()
                .value1();
    }

    public int update(String userId, String connectionId, SshConnectionRecord values) {
        return dsl.update(SSH_CONNECTION).set(values).where(ownedConnection(userId, connectionId)).execute();
    }

    public int delete(String userId, String connectionId) {
        return dsl.update(SSH_CONNECTION)
                .set(SSH_CONNECTION.DELETED, (byte) 1)
                .where(ownedConnection(userId, connectionId))
                .execute();
    }

    public Optional<SshConnectionRecord> findDetails(String userId, String connectionId) {
        return selectDetails(ownedConnection(userId, connectionId))
                .fetchOptional(row -> row.into(SSH_CONNECTION));
    }

    public List<SshConnectionRecord> findDetailsByUser(String userId) {
        return selectDetails(visibleTo(userId)).fetch(row -> row.into(SSH_CONNECTION));
    }

    public List<ServerOverview> findServerOverview() {
        var c = SSH_CONNECTION;
        var user = table(name("app_user")).as("owner");
        var ownerName = field(name("owner", "username"), String.class).as("owner_name");
        // 显式选摘要字段，不读凭据；左连接保留旧 default 或所属账号缺失的历史记录。
        return dsl.select(c.CONNECTION_ID, c.CONNECTION_NAME, c.HOST, c.PORT, c.USERNAME,
                        c.STATUS, c.USER_ID, ownerName)
                .from(c).leftJoin(user).on(field(name("owner", "id"), String.class).eq(c.USER_ID))
                .where(c.DELETED.eq((byte) 0)).orderBy(c.CREATED_AT.desc(), c.ID.desc())
                .fetch(row -> new ServerOverview(row.get(c.CONNECTION_ID), row.get(c.CONNECTION_NAME),
                        row.get(c.HOST), row.get(c.PORT), row.get(c.USERNAME),
                        row.get(c.STATUS) == null ? 0 : row.get(c.STATUS).intValue(), row.get(c.USER_ID), row.get(ownerName)));
    }

    public Optional<SshConnectionRecord> findForAuth(String userId, String connectionId) {
        return dsl.selectFrom(SSH_CONNECTION).where(ownedConnection(userId, connectionId)).fetchOptional();
    }

    static Condition ownedConnection(String userId, String connectionId) {
        return visibleTo(userId).and(SSH_CONNECTION.CONNECTION_ID.eq(connectionId));
    }

    private ResultQuery<Record> selectDetails(Condition condition) {
        var c = SSH_CONNECTION;
        // 详情和列表的 SQL 均不读取凭据；只在建立会话时单独查询。
        return dsl.select(List.of(c.ID, c.CONNECTION_ID, c.CONNECTION_NAME, c.HOST, c.PORT,
                        c.USERNAME, c.AUTH_TYPE, c.STATUS, c.ENCRYPTED, c.USER_ID, c.CREATED_AT, c.UPDATED_AT))
                .from(c).where(condition).orderBy(c.CREATED_AT.desc(), c.ID.desc());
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
