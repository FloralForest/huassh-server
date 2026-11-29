package cn.bugstack.ai.test.infrastructure.dao;

import cn.bugstack.ai.infrastructure.dao.SshConnectionDao;
import org.jooq.DSLContext;
import org.junit.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jooq.JooqAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.SSH_CONNECTION;
import static org.assertj.core.api.Assertions.assertThat;

public class SshConnectionQueryTest {
    @Test
    public void testQuery() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, JooqAutoConfiguration.class))
                .withUserConfiguration(SshConnectionDao.class)
                .withPropertyValues("spring.profiles.active=dev", "spring.datasource.hikari.read-only=true")
                .run(context -> {
                    var dsl = context.getBean(DSLContext.class);
                    // 查最近插入的测试连接，用实际 user_id 查询，不写死随机 ID。
                    var inserted = dsl.select(SSH_CONNECTION.ID, SSH_CONNECTION.CONNECTION_ID, SSH_CONNECTION.USER_ID)
                            .from(SSH_CONNECTION)
                            .where(SSH_CONNECTION.CONNECTION_NAME.eq("测试连接-插入")
                                    .and(SSH_CONNECTION.HOST.eq("host.example"))
                                    .and(SSH_CONNECTION.DELETED.eq((byte) 0)))
                            .orderBy(SSH_CONNECTION.ID.desc()).limit(1).fetchOne();
                    assertThat(inserted).as("未找到测试连接，请先运行 testInsert()").isNotNull();

                    var connections = context.getBean(SshConnectionDao.class).findAllByUser(inserted.value3());
                    assertThat(connections).extracting(SshConnectionDao.ConnectionSummary::connectionId)
                            .contains(inserted.value2());
                    System.out.printf("查询成功：最近插入 id=%d，列表共 %d 条%n", inserted.value1(), connections.size());
                    connections.forEach(connection -> System.out.printf("connection_id=%s，名称=%s%n",
                            connection.connectionId(), connection.name()));
                });
    }
}
