package cn.bugstack.ai.test.domain.ssh;

import cn.bugstack.ai.domain.ssh.adapter.port.ISshSessionPort;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.AuthTypeEnum;
import cn.bugstack.ai.domain.ssh.model.valobj.ConnectionStatusEnum;
import cn.bugstack.ai.domain.ssh.service.ISshConnectionDomainService;
import cn.bugstack.ai.domain.ssh.service.connection.SshConnectionService;
import cn.bugstack.ai.infrastructure.adapter.repository.SshConnectionRepository;
import cn.bugstack.ai.infrastructure.dao.SshConnectionConfigDao;
import cn.bugstack.ai.infrastructure.dao.SshConnectionDao;
import cn.bugstack.ai.infrastructure.security.PasswordEncryptor;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.jooq.DSLContext;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jooq.JooqAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit4.SpringRunner;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.SSH_CONNECTION;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * SSH连接领域服务测试
 */
@Slf4j
@RunWith(SpringRunner.class)
@ContextConfiguration(classes = SshConnectionDomainServiceTest.DatabaseTestConfig.class,
        initializers = ConfigDataApplicationContextInitializer.class)
@ActiveProfiles("dev")
// 测试走业务事务，创建用例成功后可在数据库中查看记录。
public class SshConnectionDomainServiceTest {

    private static final String TEST_USER = "ssh-regression-" + UUID.randomUUID();
    private static final String TEST_HOST = "host.example";
    private static final String UPDATED_HOST = "updated.example";
    private static final String SAMPLE_PASSWORD = randomKey();
    private static final String SAMPLE_PRIVATE_KEY = "synthetic-ssh-key";
    private static final String TEST_KEY = randomKey();

    @Resource
    private ISshConnectionDomainService sshConnectionDomainService;

    @Resource
    private DSLContext dsl;

    // 只模拟 SSH 会话，不连接远程主机；数据库和仓储都使用真实实现。
    @MockitoBean
    private ISshSessionPort sshSessionPort;

    // 显式加载持久化配置，不启动主应用或 AI 智能体。
    @TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, DataSourceTransactionManagerAutoConfiguration.class,
            JooqAutoConfiguration.class})
    @Import({SshConnectionService.class, SshConnectionRepository.class, SshConnectionDao.class,
            SshConnectionConfigDao.class, PasswordEncryptor.class})
    static class DatabaseTestConfig {
    }

    @DynamicPropertySource
    static void testProperties(DynamicPropertyRegistry registry) {
        // 使用临时随机加密密钥，不读写本机业务密钥。
        registry.add("HUASSH_SECRET_KEY", () -> TEST_KEY);
    }

    private static String randomKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    /**
     * 测试：创建SSH连接（密码认证 + 高级配置）
     */
    @Test
    public void test_createConnection_withConfig() {
        // 构造连接实体
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionName("测试连接-密码认证")
                .host(TEST_HOST)
                .port(22)
                .username("regression-user")
                .authType(AuthTypeEnum.PASSWORD)
                .password(SAMPLE_PASSWORD)
                .userId(TEST_USER)
                .build();

        // 构造高级配置
        SshConnectionConfigEntity configEntity = SshConnectionConfigEntity.builder()
                .connectTimeout(15)
                .keepaliveInterval(30)
                .startupCommand("echo hello")
                .compression(true)
                .strictHostKeyCheck(false)
                .build();

        // 执行创建
        sshConnectionDomainService.createConnection(entity, configEntity);

        // 验证连接ID已自动生成
        Assert.assertNotNull("连接ID不应为空", entity.getConnectionId());
        // 验证默认状态为未连接
        Assert.assertEquals("默认状态应为未连接", ConnectionStatusEnum.DISCONNECTED, entity.getStatus());

        // 查询验证
        SshConnectionEntity result = sshConnectionDomainService.getConnection(TEST_USER, entity.getConnectionId());
        Assert.assertNotNull("查询结果不应为空", result);
        Assert.assertEquals("连接名称应匹配", "测试连接-密码认证", result.getConnectionName());
        Assert.assertEquals("主机地址应匹配", TEST_HOST, result.getHost());
        Assert.assertEquals("端口应匹配", Integer.valueOf(22), result.getPort());
        Assert.assertEquals("用户名应匹配", "regression-user", result.getUsername());
        Assert.assertEquals("认证类型应匹配", AuthTypeEnum.PASSWORD, result.getAuthType());

        // 验证高级配置
        SshConnectionConfigEntity configResult = sshConnectionDomainService.getConnectionConfig(TEST_USER, entity.getConnectionId());
        Assert.assertNotNull("高级配置不应为空", configResult);
        Assert.assertEquals("连接超时应匹配", Integer.valueOf(15), configResult.getConnectTimeout());
        Assert.assertEquals("心跳间隔应匹配", Integer.valueOf(30), configResult.getKeepaliveInterval());
        Assert.assertEquals("启动命令应匹配", "echo hello", configResult.getStartupCommand());
        Assert.assertEquals("压缩应匹配", Boolean.TRUE, configResult.getCompression());
        Assert.assertEquals("严格主机检查应匹配", Boolean.FALSE, configResult.getStrictHostKeyCheck());

        log.info("测试结果：创建连接成功，connectionId:{}", entity.getConnectionId());
    }

    /**
     * 测试：创建SSH连接（私钥认证 + 无高级配置）
     */
    @Test
    public void test_createConnection_privateKey_noConfig() {
        // 构造连接实体
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionName("测试连接-私钥认证")
                .host(TEST_HOST)
                .port(2222)
                .username("regression-user")
                .authType(AuthTypeEnum.PRIVATE_KEY)
                .privateKey(SAMPLE_PRIVATE_KEY)
                .userId(TEST_USER)
                .build();

        // 执行创建（不传高级配置）
        sshConnectionDomainService.createConnection(entity, null);

        // 验证
        Assert.assertNotNull("连接ID不应为空", entity.getConnectionId());
        SshConnectionEntity result = sshConnectionDomainService.getConnection(TEST_USER, entity.getConnectionId());
        Assert.assertNotNull("查询结果不应为空", result);
        Assert.assertEquals("认证类型应为私钥", AuthTypeEnum.PRIVATE_KEY, result.getAuthType());
        Assert.assertEquals("端口应匹配", Integer.valueOf(2222), result.getPort());
        Assert.assertNull(result.getPrivateKey());
        when(sshSessionPort.connect(entity.getConnectionId(), TEST_HOST, 2222, "regression-user", null,
                SAMPLE_PRIVATE_KEY)).thenReturn(true);
        Assert.assertTrue(sshConnectionDomainService.connect(TEST_USER, entity.getConnectionId()));

        log.info("测试结果：私钥认证创建连接成功，connectionId:{}", entity.getConnectionId());
    }

    /**
     * 测试：创建SSH连接 - 必填字段校验
     */
    @Test(expected = IllegalArgumentException.class)
    public void test_createConnection_validateFail() {
        // 构造缺少必填字段的实体
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionName("")
                .host(null)
                .build();

        // 应抛出 IllegalArgumentException
        sshConnectionDomainService.createConnection(entity, null);
    }

    /**
     * 测试：更新SSH连接
     */
    @Test
    public void test_updateConnection() {
        // 先创建一条数据
        SshConnectionEntity createEntity = SshConnectionEntity.builder()
                .connectionName("测试连接-更新前")
                .host(TEST_HOST)
                .port(22)
                .username("regression-user")
                .authType(AuthTypeEnum.PASSWORD)
                .password(SAMPLE_PASSWORD)
                .userId(TEST_USER)
                .build();
        sshConnectionDomainService.createConnection(createEntity, null);
        String connectionId = createEntity.getConnectionId();

        String originalCiphertext = storedPassword(connectionId);
        // 构造更新实体（密码留空，保留原值）
        SshConnectionEntity updateEntity = SshConnectionEntity.builder()
                .connectionId(connectionId)
                .userId(TEST_USER)
                .connectionName("测试连接-更新后")
                .host(UPDATED_HOST)
                .port(2222)
                .username("updateduser")
                .authType(AuthTypeEnum.PRIVATE_KEY)
                .password("")
                .privateKey(SAMPLE_PRIVATE_KEY)
                .build();

        // 构造更新后的高级配置
        SshConnectionConfigEntity updateConfig = SshConnectionConfigEntity.builder()
                .connectTimeout(20)
                .keepaliveInterval(45)
                .build();

        // 执行更新
        sshConnectionDomainService.updateConnection(updateEntity, updateConfig);

        // 查询验证
        SshConnectionEntity result = sshConnectionDomainService.getConnection(TEST_USER, connectionId);
        Assert.assertNotNull("查询结果不应为空", result);
        Assert.assertEquals("连接名称应已更新", "测试连接-更新后", result.getConnectionName());
        Assert.assertEquals("主机地址应已更新", UPDATED_HOST, result.getHost());
        Assert.assertEquals("端口应已更新", Integer.valueOf(2222), result.getPort());
        Assert.assertEquals("用户名应已更新", "updateduser", result.getUsername());
        Assert.assertEquals("认证类型应已更新", AuthTypeEnum.PRIVATE_KEY, result.getAuthType());
        // 详情不读凭据；用户未提交密码，数据库保留原密文。
        Assert.assertNull(result.getPassword());
        Assert.assertNull(result.getPrivateKey());
        Assert.assertEquals(originalCiphertext, storedPassword(connectionId));

        // 验证高级配置已更新
        SshConnectionConfigEntity configResult = sshConnectionDomainService.getConnectionConfig(TEST_USER, connectionId);
        Assert.assertNotNull("高级配置不应为空", configResult);
        Assert.assertEquals("连接超时应已更新", Integer.valueOf(20), configResult.getConnectTimeout());
        Assert.assertEquals("心跳间隔应已更新", Integer.valueOf(45), configResult.getKeepaliveInterval());

        log.info("测试结果：更新连接成功，connectionId:{}", connectionId);
    }

    /**
     * 测试：更新不存在的连接
     */
    @Test(expected = IllegalArgumentException.class)
    public void test_updateConnection_notExist() {
        // 构造不存在的连接ID
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionId("not-exist-connection-id")
                .userId(TEST_USER)
                .connectionName("不存在的连接")
                .host(TEST_HOST)
                .port(22)
                .username("regression-user")
                .build();

        // 应抛出 IllegalArgumentException
        sshConnectionDomainService.updateConnection(entity, null);
    }

    /**
     * 测试：删除SSH连接
     */
    @Test
    public void test_deleteConnection() {
        // 先创建一条数据
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionName("测试连接-待删除")
                .host(TEST_HOST)
                .port(22)
                .username("regression-user")
                .authType(AuthTypeEnum.PASSWORD)
                .password(SAMPLE_PASSWORD)
                .userId(TEST_USER)
                .build();
        sshConnectionDomainService.createConnection(entity, null);
        String connectionId = entity.getConnectionId();

        // 验证数据存在
        SshConnectionEntity beforeDelete = sshConnectionDomainService.getConnection(TEST_USER, connectionId);
        Assert.assertNotNull("删除前数据应存在", beforeDelete);

        // 执行删除
        sshConnectionDomainService.deleteConnection(TEST_USER, connectionId);

        // 验证删除后查询为空
        SshConnectionEntity afterDelete = sshConnectionDomainService.getConnection(TEST_USER, connectionId);
        Assert.assertNull("删除后查询结果应为空", afterDelete);

        log.info("测试结果：删除连接成功，connectionId:{}", connectionId);
    }

    /**
     * 测试：删除连接 - 连接ID为空
     */
    @Test(expected = IllegalArgumentException.class)
    public void test_deleteConnection_emptyId() {
        // 应抛出 IllegalArgumentException
        sshConnectionDomainService.deleteConnection(TEST_USER, "");
    }

    /**
     * 测试：查询单个连接
     */
    @Test
    public void test_getConnection() {
        // 先创建一条数据
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionName("测试连接-查询测试")
                .host(TEST_HOST)
                .port(22)
                .username("regression-user")
                .authType(AuthTypeEnum.PASSWORD)
                .password(SAMPLE_PASSWORD)
                .userId(TEST_USER)
                .build();
        sshConnectionDomainService.createConnection(entity, null);
        String connectionId = entity.getConnectionId();

        // 执行查询
        SshConnectionEntity result = sshConnectionDomainService.getConnection(TEST_USER, connectionId);

        // 验证
        Assert.assertNotNull("查询结果不应为空", result);
        Assert.assertEquals("连接ID应匹配", connectionId, result.getConnectionId());
        Assert.assertEquals("连接名称应匹配", "测试连接-查询测试", result.getConnectionName());
        Assert.assertEquals("主机地址应匹配", TEST_HOST, result.getHost());
        Assert.assertEquals("端口应匹配", Integer.valueOf(22), result.getPort());
        Assert.assertEquals("用户名应匹配", "regression-user", result.getUsername());
        Assert.assertEquals("认证类型应匹配", AuthTypeEnum.PASSWORD, result.getAuthType());
        Assert.assertEquals("状态应为未连接", ConnectionStatusEnum.DISCONNECTED, result.getStatus());

        log.info("测试结果：查询连接成功，connectionId:{}, name:{}", result.getConnectionId(), result.getConnectionName());
    }

    /**
     * 测试：查询不存在的连接
     */
    @Test
    public void test_getConnection_notExist() {
        SshConnectionEntity result = sshConnectionDomainService.getConnection(TEST_USER, "not-exist-id");
        Assert.assertNull("查询不存在的连接应返回null", result);
        log.info("测试结果：查询不存在的连接返回null");
    }

    /**
     * 测试：查询用户的所有连接
     */
    @Test
    public void test_getConnectionList() {
        // 先创建两条数据
        SshConnectionEntity entity1 = SshConnectionEntity.builder()
                .connectionName("测试连接-列表1")
                .host(TEST_HOST)
                .port(22)
                .username("regression-user")
                .authType(AuthTypeEnum.PASSWORD)
                .password(SAMPLE_PASSWORD)
                .userId(TEST_USER)
                .build();
        sshConnectionDomainService.createConnection(entity1, null);

        SshConnectionEntity entity2 = SshConnectionEntity.builder()
                .connectionName("测试连接-列表2")
                .host(UPDATED_HOST)
                .port(22)
                .username("regression-user")
                .authType(AuthTypeEnum.PRIVATE_KEY)
                .privateKey(SAMPLE_PRIVATE_KEY)
                .userId(TEST_USER)
                .build();
        sshConnectionDomainService.createConnection(entity2, null);

        // 执行查询
        List<SshConnectionEntity> result = sshConnectionDomainService.getConnectionList(TEST_USER);

        // 验证
        Assert.assertNotNull("查询结果列表不应为空", result);
        Assert.assertTrue("应至少有2条记录", result.size() >= 2);

        // 验证所有记录的userId匹配
        for (SshConnectionEntity conn : result) {
            Assert.assertEquals("用户ID应匹配", TEST_USER, conn.getUserId());
        }

        log.info("测试结果：查询连接列表成功，共{}条记录", result.size());
        result.forEach(conn -> log.info("  - 连接:[{}], 主机:[{}], 用户名:[{}]",
                conn.getConnectionName(), conn.getHost(), conn.getUsername()));
    }

    /** 用户归属缺失时拒绝查询，避免回退到共享用户。 */
    @Test(expected = IllegalArgumentException.class)
    public void test_getConnectionList_noUser() {
        sshConnectionDomainService.getConnectionList(null);
    }

    /**
     * 测试：获取连接的高级配置
     */
    @Test
    public void test_getConnectionConfig() {
        // 先创建连接（带高级配置）
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionName("测试连接-配置查询")
                .host(TEST_HOST)
                .port(22)
                .username("regression-user")
                .authType(AuthTypeEnum.PASSWORD)
                .password(SAMPLE_PASSWORD)
                .userId(TEST_USER)
                .build();

        SshConnectionConfigEntity configEntity = SshConnectionConfigEntity.builder()
                .connectTimeout(10)
                .keepaliveInterval(60)
                .startupCommand("ls -la")
                .compression(false)
                .strictHostKeyCheck(true)
                .build();

        sshConnectionDomainService.createConnection(entity, configEntity);
        String connectionId = entity.getConnectionId();

        // 执行查询
        SshConnectionConfigEntity result = sshConnectionDomainService.getConnectionConfig(TEST_USER, connectionId);

        // 验证
        Assert.assertNotNull("高级配置不应为空", result);
        Assert.assertEquals("连接ID应匹配", connectionId, result.getConnectionId());
        Assert.assertEquals("连接超时应匹配", Integer.valueOf(10), result.getConnectTimeout());
        Assert.assertEquals("心跳间隔应匹配", Integer.valueOf(60), result.getKeepaliveInterval());
        Assert.assertEquals("启动命令应匹配", "ls -la", result.getStartupCommand());
        Assert.assertEquals("压缩应匹配", Boolean.FALSE, result.getCompression());
        Assert.assertEquals("严格主机检查应匹配", Boolean.TRUE, result.getStrictHostKeyCheck());

        log.info("测试结果：查询高级配置成功，connectTimeout:{}, keepaliveInterval:{}",
                result.getConnectTimeout(), result.getKeepaliveInterval());
    }

    /**
     * 测试：获取不存在连接的高级配置
     */
    @Test
    public void test_getConnectionConfig_notExist() {
        SshConnectionConfigEntity result = sshConnectionDomainService.getConnectionConfig(TEST_USER, "not-exist-id");
        Assert.assertNull("查询不存在的配置应返回null", result);
        log.info("测试结果：查询不存在的配置返回null");
    }

    /** 验证解密后的凭据仅交给 SSH 会话端口，并持久化连接结果。 */
    @Test
    public void test_connect() {
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionName("测试连接-连接测试")
                .host(TEST_HOST)
                .port(22)
                .username("regression-user")
                .authType(AuthTypeEnum.PASSWORD)
                .password(SAMPLE_PASSWORD)
                .userId(TEST_USER)
                .build();
        sshConnectionDomainService.createConnection(entity, null);
        String connectionId = entity.getConnectionId();

        String ciphertext = storedPassword(connectionId);
        Assert.assertNotNull(ciphertext);
        Assert.assertNotEquals(SAMPLE_PASSWORD, ciphertext);
        when(sshSessionPort.connect(connectionId, TEST_HOST, 22, "regression-user", SAMPLE_PASSWORD, null))
                .thenReturn(true, false);

        Assert.assertTrue(sshConnectionDomainService.connect(TEST_USER, connectionId));
        Assert.assertEquals(ConnectionStatusEnum.CONNECTED,
                sshConnectionDomainService.getConnection(TEST_USER, connectionId).getStatus());
        Assert.assertFalse(sshConnectionDomainService.connect(TEST_USER, connectionId));
        Assert.assertEquals(ConnectionStatusEnum.FAILED,
                sshConnectionDomainService.getConnection(TEST_USER, connectionId).getStatus());
        Assert.assertEquals(ciphertext, storedPassword(connectionId));
    }

    /**
     * 测试：连接不存在的连接ID
     */
    @Test(expected = IllegalArgumentException.class)
    public void test_connect_notExist() {
        // 应抛出 IllegalArgumentException
        sshConnectionDomainService.connect(TEST_USER, "not-exist-connection-id");
    }

    /**
     * 测试：断开SSH连接
     */
    @Test
    public void test_disconnect() {
        // 先创建连接
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionName("测试连接-断开测试")
                .host(TEST_HOST)
                .port(22)
                .username("regression-user")
                .authType(AuthTypeEnum.PASSWORD)
                .password(SAMPLE_PASSWORD)
                .userId(TEST_USER)
                .build();
        sshConnectionDomainService.createConnection(entity, null);
        String connectionId = entity.getConnectionId();

        // 执行断开（即使未连接也不应报错）
        sshConnectionDomainService.disconnect(TEST_USER, connectionId);
        verify(sshSessionPort).disconnect(connectionId);

        // 验证状态为未连接
        SshConnectionEntity result = sshConnectionDomainService.getConnection(TEST_USER, connectionId);
        Assert.assertNotNull("查询结果不应为空", result);
        Assert.assertEquals("断开后状态应为未连接", ConnectionStatusEnum.DISCONNECTED, result.getStatus());

        log.info("测试结果：断开连接成功，connectionId:{}", connectionId);
    }

    /**
     * 测试：检查连接是否活跃
     */
    @Test
    public void test_isConnected() {
        // 先创建连接
        SshConnectionEntity entity = SshConnectionEntity.builder()
                .connectionName("测试连接-活跃检查")
                .host(TEST_HOST)
                .port(22)
                .username("regression-user")
                .authType(AuthTypeEnum.PASSWORD)
                .password(SAMPLE_PASSWORD)
                .userId(TEST_USER)
                .build();
        sshConnectionDomainService.createConnection(entity, null);
        String connectionId = entity.getConnectionId();

        // 检查未连接状态
        boolean connected = sshConnectionDomainService.isConnected(TEST_USER, connectionId);
        Assert.assertFalse("未建立连接时应返回false", connected);

        log.info("测试结果：连接活跃检查，isConnected:{}", connected);
    }

    /**
     * 测试：完整生命周期（创建 → 查询 → 更新 → 查询 → 删除 → 查询）
     */
    @Test
    public void test_fullLifecycle() {
        log.info("=== 完整生命周期测试开始 ===");

        // 1. 创建
        SshConnectionEntity createEntity = SshConnectionEntity.builder()
                .connectionName("生命周期测试连接")
                .host(TEST_HOST)
                .port(22)
                .username("regression-user")
                .authType(AuthTypeEnum.PASSWORD)
                .password(SAMPLE_PASSWORD)
                .userId(TEST_USER)
                .build();

        SshConnectionConfigEntity createConfig = SshConnectionConfigEntity.builder()
                .connectTimeout(10)
                .keepaliveInterval(60)
                .build();

        sshConnectionDomainService.createConnection(createEntity, createConfig);
        String connectionId = createEntity.getConnectionId();
        Assert.assertNotNull("创建后连接ID不应为空", connectionId);
        log.info("1. 创建成功，connectionId:{}", connectionId);

        // 2. 查询
        SshConnectionEntity queryResult = sshConnectionDomainService.getConnection(TEST_USER, connectionId);
        Assert.assertNotNull("查询结果不应为空", queryResult);
        Assert.assertEquals("生命周期测试连接", queryResult.getConnectionName());
        log.info("2. 查询成功，name:{}", queryResult.getConnectionName());

        // 3. 更新
        SshConnectionEntity updateEntity = SshConnectionEntity.builder()
                .connectionId(connectionId)
                .userId(TEST_USER)
                .connectionName("生命周期测试连接-已更新")
                .host(UPDATED_HOST)
                .port(2222)
                .username("updated-user")
                .authType(AuthTypeEnum.PASSWORD)
                .password("")
                .build();
        // 再次保存相同连接的配置走唯一键更新。
        sshConnectionDomainService.updateConnection(updateEntity,
                SshConnectionConfigEntity.builder().connectTimeout(25).build());
        Assert.assertEquals(Integer.valueOf(25),
                sshConnectionDomainService.getConnectionConfig(TEST_USER, connectionId).getConnectTimeout());
        log.info("3. 更新成功");

        // 4. 查询验证更新
        SshConnectionEntity afterUpdate = sshConnectionDomainService.getConnection(TEST_USER, connectionId);
        Assert.assertNotNull("更新后查询结果不应为空", afterUpdate);
        Assert.assertEquals("生命周期测试连接-已更新", afterUpdate.getConnectionName());
        Assert.assertEquals(UPDATED_HOST, afterUpdate.getHost());
        Assert.assertEquals(Integer.valueOf(2222), afterUpdate.getPort());
        log.info("4. 更新验证成功，name:{}", afterUpdate.getConnectionName());

        // 他人既不能查询主表和配置表，也不能删除该连接。
        String otherUser = TEST_USER + "-other";
        Assert.assertNull(sshConnectionDomainService.getConnection(otherUser, connectionId));
        Assert.assertNull(sshConnectionDomainService.getConnectionConfig(otherUser, connectionId));
        sshConnectionDomainService.deleteConnection(otherUser, connectionId);
        Assert.assertNotNull(sshConnectionDomainService.getConnection(TEST_USER, connectionId));
        verifyNoInteractions(sshSessionPort);

        // 逻辑删除后数据库仍保留主表记录，主表和配置查询都不可见。
        sshConnectionDomainService.deleteConnection(TEST_USER, connectionId);
        verify(sshSessionPort).disconnect(connectionId);
        Assert.assertEquals(Byte.valueOf((byte) 1), dsl.select(SSH_CONNECTION.DELETED)
                .from(SSH_CONNECTION).where(SSH_CONNECTION.CONNECTION_ID.eq(connectionId)).fetchSingle().value1());
        Assert.assertNull(sshConnectionDomainService.getConnectionConfig(TEST_USER, connectionId));
        log.info("5. 删除成功");

        // 6. 查询验证删除
        SshConnectionEntity afterDelete = sshConnectionDomainService.getConnection(TEST_USER, connectionId);
        Assert.assertNull("删除后查询结果应为空", afterDelete);
        log.info("6. 删除验证成功");

        log.info("=== 完整生命周期测试通过 ===");
    }

    private String storedPassword(String connectionId) {
        return dsl.select(SSH_CONNECTION.PASSWORD).from(SSH_CONNECTION)
                .where(SSH_CONNECTION.CONNECTION_ID.eq(connectionId).and(SSH_CONNECTION.USER_ID.eq(TEST_USER)))
                .fetchSingle().value1();
    }

}

