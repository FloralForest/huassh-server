package cn.bugstack.ai.test.app;

import cn.bugstack.ai.infrastructure.security.PasswordEncryptor;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.nio.file.Files;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class SshConfigTest {
    private static final String TEST_KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private static final String DB_URL = "jdbc:mysql://db.example:3306/ssh";
    private static final String AGENT_PREFIX = "ai.agent.config.tables.testAgent03.module";

    @Rule
    public TemporaryFolder files = new TemporaryFolder();

    @Test
    public void environmentOverrides() {
        // 模拟部署进程的环境变量；只加载属性与加密组件，不启动数据库或模型。
        runner(Map.of(
                "SSH_DB_URL", DB_URL,
                "SSH_DB_USER", "fixture-user",
                "SSH_DB_PASSWORD", "fixture-password",
                "HUASSH_SECRET_KEY", TEST_KEY,
                "SERVER_PORT", "9082",
                "AI_API_BASE_URL", "https://model.example"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var env = context.getEnvironment();
                    assertThat(env.getProperty("spring.datasource.url")).isEqualTo(DB_URL);
                    // 断言失败也不把实际配置值输出到测试报告里。
                    assertThat("fixture-user".equals(env.getProperty("spring.datasource.username")))
                            .as("数据库用户名来自环境变量").isTrue();
                    assertThat("fixture-password".equals(env.getProperty("spring.datasource.password")))
                            .as("数据库密码来自环境变量").isTrue();
                    assertThat(env.getProperty("server.port", Integer.class)).isEqualTo(9082);
                    assertThat(env.getProperty(AGENT_PREFIX + ".ai-api.base-url")).isEqualTo("https://model.example");
                    assertEncryption(context.getBean(PasswordEncryptor.class));
                });
    }

    @Test
    public void externalFile() throws Exception {
        var config = files.newFile("deployment.properties").toPath();
        Files.writeString(config, "spring.datasource.url=" + DB_URL + "\n"
                + "huassh.ssh.secret-key=" + TEST_KEY + "\n");
        // 部署可直接填写 Spring 属性，不必把真实值写入仓库 YAML。
        runner(Map.of()).withPropertyValues("spring.config.additional-location=" + config.toUri())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getEnvironment().getProperty("spring.datasource.url")).isEqualTo(DB_URL);
                    assertEncryption(context.getBean(PasswordEncryptor.class));
                });
    }

    @Test
    public void missingKeyDoesNotEncrypt() {
        runner(Map.of("HUASSH_SECRET_KEY", "")).run(context -> {
            assertThat(context).hasNotFailed();
            assertThatThrownBy(() -> context.getBean(PasswordEncryptor.class).encrypt("fixture"))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("HUASSH_SECRET_KEY");
        });
    }

    private static ApplicationContextRunner runner(Map<String, Object> env) {
        return new ApplicationContextRunner()
                .withPropertyValues("spring.profiles.active=dev")
                .withInitializer(context -> {
                    String name = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
                    context.getEnvironment().getPropertySources().replace(name, new SystemEnvironmentPropertySource(name, env));
                })
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(PasswordEncryptor.class);
    }

    private static void assertEncryption(PasswordEncryptor encryptor) {
        String encrypted = encryptor.encrypt("fixture-password");
        assertThat(encrypted).isNotEqualTo("fixture-password");
        assertThat(encryptor.decrypt(encrypted)).isEqualTo("fixture-password");
    }
}
