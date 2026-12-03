package cn.bugstack.ai.test.infrastructure;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import javax.sql.DataSource;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.Assert.*;

/**
 * MySQL 8 正式迁移回归，沿用 SSH_DB_* 环境变量，不启动模型或 SSH。
 * testFresh/testBaseline 只创建和删除随机测试库；testMigrate 迁移配置的真实库并保留结果。
 */
public class FlywayMigrationTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testFresh() throws Exception {
        withTestDatabase(url -> context(url).run(app -> {
            assertNull("空库迁移失败", app.getStartupFailure());
            Flyway flyway = app.getBean(Flyway.class);
            var jdbc = new JdbcTemplate(app.getBean(DataSource.class));
            assertEquals(8, businessTableCount(jdbc));
            assertEquals("26120301", flyway.info().current().getVersion().getVersion());
            assertEquals(2L, count(jdbc, "SELECT COUNT(*) FROM flyway_schema_history WHERE type='SQL' AND success=1"));
            assertEquals("重复迁移不应再次执行 SQL", 0, flyway.migrate().migrationsExecuted);
            flyway.validate();
            assertThrows("禁止 clean 清空数据库", FlywayException.class, flyway::clean);
            assertEquals(8, businessTableCount(jdbc));
        }));
    }

    @Test
    public void testBaseline() throws Exception {
        withTestDatabase(url -> {
            var source = dataSource(url);
            // 模拟接入 Flyway 前的旧库：两张表、已有连接记录，没有历史表。
            try (var connection = source.getConnection()) {
                ScriptUtils.executeSqlScript(connection, new EncodedResource(
                        new ClassPathResource("db/migration/V1__create_ssh_connection_tables.sql"), StandardCharsets.UTF_8));
            } catch (Exception e) {
                throw new IllegalStateException("构造旧库失败", e);
            }
            var jdbc = new JdbcTemplate(source);
            jdbc.update("INSERT INTO ssh_connection (connection_id,connection_name,host,username) VALUES (?,?,?,?)",
                    "历史连接", "已有中文连接", "host.example", "测试用户");
            jdbc.update("INSERT INTO ssh_connection_config (connection_id,startup_command) VALUES (?,?)",
                    "历史连接", "已有配置");
            context(url).run(app -> {
                assertNull("旧库接入迁移失败", app.getStartupFailure());
                assertEquals(8, businessTableCount(jdbc));
                assertEquals("已有中文连接", jdbc.queryForObject(
                        "SELECT connection_name FROM ssh_connection WHERE connection_id='历史连接'", String.class));
                assertEquals("已有配置", jdbc.queryForObject(
                        "SELECT startup_command FROM ssh_connection_config WHERE connection_id='历史连接'", String.class));
                assertEquals(1L, count(jdbc, "SELECT COUNT(*) FROM flyway_schema_history WHERE version='1' AND type='BASELINE'"));
                assertEquals(1L, count(jdbc, "SELECT COUNT(*) FROM flyway_schema_history WHERE type='SQL' AND success=1"));
            });
            // 再次启动同一旧库，只校验，不重复迁移，也不重复插入数据。
            context(url).run(app -> {
                assertNull("重启校验失败", app.getStartupFailure());
                assertEquals(0, app.getBean(Flyway.class).migrate().migrationsExecuted);
                assertEquals(1L, count(jdbc, "SELECT COUNT(*) FROM ssh_connection"));
                assertEquals(1L, count(jdbc, "SELECT COUNT(*) FROM ssh_connection_config"));
            });
        });
    }

    @Test
    public void testMigrate() {
        String url = configuredUrl();
        var jdbc = new JdbcTemplate(dataSource(url));
        long connections = count(jdbc, "SELECT COUNT(*) FROM ssh_connection");
        long configs = count(jdbc, "SELECT COUNT(*) FROM ssh_connection_config");
        // 与 Application 启动使用同一套自动配置，真实迁移保留，不回滚或删除业务数据。
        context(url).run(app -> {
            assertNull("配置库迁移失败", app.getStartupFailure());
            var flyway = app.getBean(Flyway.class);
            flyway.validate();
            assertEquals(8, businessTableCount(jdbc));
            assertEquals(connections, count(jdbc, "SELECT COUNT(*) FROM ssh_connection"));
            assertEquals(configs, count(jdbc, "SELECT COUNT(*) FROM ssh_connection_config"));
            assertEquals(0, flyway.migrate().migrationsExecuted);
            System.out.println("Flyway 迁移完成，版本=" + flyway.info().current().getVersion()
                    + "，已有连接和配置数量保持不变。");
        });
    }

    @Test
    public void testChecksum() throws Exception {
        var directory = temporary.newFolder("migration").toPath();
        for (String name : new String[]{"V1__create_ssh_connection_tables.sql", "V26120301__create_react_memory_tables.sql"}) {
            try (var input = new ClassPathResource("db/migration/" + name).getInputStream()) {
                Files.copy(input, directory.resolve(name));
            }
        }
        withTestDatabase(url -> {
            var runner = context(url).withPropertyValues("spring.flyway.locations=filesystem:" + directory);
            runner.run(app -> assertNull(app.getStartupFailure()));
            try {
                // 只篡改临时副本，确保已执行脚本发生变化时启动校验确实失败。
                Files.writeString(directory.resolve("V26120301__create_react_memory_tables.sql"),
                        "\n-- 校验和变更测试\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            runner.run(app -> {
                assertNotNull("已执行脚本变化后不能继续启动", app.getStartupFailure());
                assertTrue(app.getStartupFailure().getMessage().contains("checksum mismatch"));
            });
        });
    }

    @Test
    public void testOtherProfiles() {
        for (String profile : new String[]{"test", "prod"}) {
            new ApplicationContextRunner()
                    .withInitializer(new ConfigDataApplicationContextInitializer())
                    .withConfiguration(AutoConfigurations.of(FlywayAutoConfiguration.class))
                    .withPropertyValues("spring.profiles.active=" + profile)
                    .run(app -> {
                        assertNull(app.getStartupFailure());
                        assertEquals("false", app.getEnvironment().getProperty("spring.flyway.enabled"));
                        assertFalse("未配置数据源的环境不能执行迁移", app.containsBean("flyway"));
                    });
        }
    }

    private ApplicationContextRunner context(String url) {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, FlywayAutoConfiguration.class))
                .withPropertyValues("spring.profiles.active=dev", "spring.datasource.url=" + url);
    }

    private static String configuredUrl() {
        return System.getenv().getOrDefault("SSH_DB_URL",
                "jdbc:mysql://127.0.0.1:3306/ssh?connectTimeout=5000&socketTimeout=15000");
    }

    private static DriverManagerDataSource dataSource(String url) {
        var source = new DriverManagerDataSource();
        source.setUrl(url);
        source.setUsername(System.getenv("SSH_DB_USER"));
        source.setPassword(System.getenv("SSH_DB_PASSWORD"));
        return source;
    }

    private static long count(JdbcTemplate jdbc, String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }

    private static int businessTableCount(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() "
                + "AND table_name IN ('ssh_connection','ssh_connection_config','chat_session','chat_message',"
                + "'chat_milestone','core_memory','long_term_memory','ssh_session_log')", Integer.class);
    }

    private static void withTestDatabase(Consumer<String> test) throws Exception {
        String name = "huassh_flyway_test_" + UUID.randomUUID().toString().replace("-", "");
        var uri = URI.create(configuredUrl().substring("jdbc:".length()));
        String testUrl = "jdbc:" + new URI(uri.getScheme(), uri.getUserInfo(), uri.getHost(), uri.getPort(),
                "/" + name, uri.getQuery(), null);
        var admin = new JdbcTemplate(dataSource(configuredUrl()));
        admin.execute("CREATE DATABASE `" + name + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        try {
            test.accept(testUrl);
        } finally {
            // 仅清理本方法生成的独立测试库，绝不对配置中的业务库执行 DROP 或 Flyway clean。
            if (!name.matches("huassh_flyway_test_[a-f0-9]{32}")) throw new IllegalStateException("测试库名称不合法");
            admin.execute("DROP DATABASE `" + name + "`");
        }
    }
}
