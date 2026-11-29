package cn.bugstack.ai.test.infrastructure.dao;

import cn.bugstack.ai.infrastructure.dao.SshConnectionDao;
import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.SshConnectionRecord;
import org.jooq.DSLContext;
import org.junit.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jooq.JooqAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.UUID;

import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.SSH_CONNECTION;
import static org.assertj.core.api.Assertions.assertThat;

public class SshConnectionDaoTest {
    @Test
    public void testInsert() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, JooqAutoConfiguration.class))
                .withUserConfiguration(SshConnectionDao.class)
                // 这是入库演示，插入成功后保留记录。
                .withPropertyValues("spring.profiles.active=dev", "spring.datasource.hikari.auto-commit=true")
                .run(context -> {
                    assertThat(context.getEnvironment().getRequiredProperty("spring.datasource.url"))
                            .startsWith("jdbc:mysql://127.0.0.1:3306/ssh?");

                    var fixture = new SshConnectionRecord();
                    fixture.setConnectionId(UUID.randomUUID().toString());
                    fixture.setConnectionName("测试连接-插入");
                    fixture.setHost("host.example");
                    fixture.setPort(22);
                    fixture.setUsername("fixture-user");
                    fixture.setUserId(UUID.randomUUID().toString());

                    long id = context.getBean(SshConnectionDao.class).insertAndGetId(fixture);
                    assertThat(id).isPositive();
                    String savedName = context.getBean(DSLContext.class).select(SSH_CONNECTION.CONNECTION_NAME)
                            .from(SSH_CONNECTION).where(SSH_CONNECTION.ID.eq(id)).fetchSingle().value1();
                    assertThat(savedName).isEqualTo(fixture.getConnectionName());
                    System.out.printf("插入成功：id=%d，连接名称=%s%n", id, savedName);
                });
    }
}
