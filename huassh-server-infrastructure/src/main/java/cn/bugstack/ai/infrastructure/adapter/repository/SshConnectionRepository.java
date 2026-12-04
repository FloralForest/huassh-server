package cn.bugstack.ai.infrastructure.adapter.repository;

import cn.bugstack.ai.domain.ssh.adapter.repository.ISshConnectionRepository;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.AuthTypeEnum;
import cn.bugstack.ai.domain.ssh.model.valobj.ConnectionStatusEnum;
import cn.bugstack.ai.domain.ssh.model.valobj.ServerOverview;
import cn.bugstack.ai.infrastructure.dao.SshConnectionConfigDao;
import cn.bugstack.ai.infrastructure.dao.SshConnectionDao;
import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.SshConnectionConfigRecord;
import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.SshConnectionRecord;
import cn.bugstack.ai.infrastructure.security.PasswordEncryptor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * SSH连接仓储实现
 */
@Repository
@Profile("dev")
public class SshConnectionRepository implements ISshConnectionRepository {

    private final SshConnectionDao connectionDao;
    private final SshConnectionConfigDao configDao;
    private final PasswordEncryptor passwordEncryptor;

    public SshConnectionRepository(SshConnectionDao connectionDao, SshConnectionConfigDao configDao,
                                   PasswordEncryptor passwordEncryptor) {
        this.connectionDao = connectionDao;
        this.configDao = configDao;
        this.passwordEncryptor = passwordEncryptor;
    }

    @Override
    public void saveConnection(SshConnectionEntity entity) {
        SshConnectionRecord record = connectionValues(entity);
        record.setConnectionId(entity.getConnectionId());
        record.setUserId(entity.getUserId());
        record.setStatus((byte) ConnectionStatusEnum.DISCONNECTED.getCode());
        setCredentials(record, entity.getPassword(), entity.getPrivateKey());
        entity.setId(connectionDao.insert(record));
    }

    @Override
    public void updateConnection(SshConnectionEntity entity) {
        SshConnectionRecord record = connectionValues(entity);
        String password = entity.getPassword();
        String privateKey = entity.getPrivateKey();
        if (hasValue(password) || hasValue(privateKey)) {
            // 老记录可能含未加密凭据。切换整行加密标记时，也加密未改动的旧值。
            var existing = connectionDao.findForAuth(entity.getUserId(), entity.getConnectionId()).orElse(null);
            if (existing == null) {
                throw new IllegalArgumentException("连接不存在");
            }
            if (existing.getEncrypted() == 0) {
                password = hasValue(password) ? password : existing.getPassword();
                privateKey = hasValue(privateKey) ? privateKey : existing.getPrivateKey();
            }
            setCredentials(record, password, privateKey);
        }
        // 用户和连接 ID 只用于定位，不作为可改写字段。
        connectionDao.update(entity.getUserId(), entity.getConnectionId(), record);
    }

    @Override
    public void updateConnectionStatus(String userId, String connectionId, ConnectionStatusEnum status) {
        SshConnectionRecord values = new SshConnectionRecord();
        values.setStatus((byte) status.getCode());
        connectionDao.update(userId, connectionId, values);
    }

    @Override
    public boolean deleteConnection(String userId, String connectionId) {
        return connectionDao.delete(userId, connectionId) > 0;
    }

    @Override
    public SshConnectionEntity queryConnectionById(String userId, String connectionId) {
        return connectionDao.findDetails(userId, connectionId).map(this::toEntity).orElse(null);
    }

    @Override
    public SshConnectionEntity queryConnectionForAuth(String userId, String connectionId) {
        return connectionDao.findForAuth(userId, connectionId).map(record -> {
            SshConnectionEntity entity = toEntity(record);
            boolean encrypted = Byte.valueOf((byte) 1).equals(record.getEncrypted());
            if (entity.getAuthType() == AuthTypeEnum.PRIVATE_KEY) {
                entity.setPrivateKey(encrypted ? passwordEncryptor.decrypt(record.getPrivateKey()) : record.getPrivateKey());
            } else {
                entity.setPassword(encrypted ? passwordEncryptor.decrypt(record.getPassword()) : record.getPassword());
            }
            return entity;
        }).orElse(null);
    }

    @Override
    public List<SshConnectionEntity> queryConnectionListByUserId(String userId) {
        return connectionDao.findDetailsByUser(userId).stream()
                .map(this::toEntity)
                .toList();
    }

    @Override public List<ServerOverview> queryServerOverview() {
        return connectionDao.findServerOverview();
    }

    @Override
    public void saveConnectionConfig(String userId, SshConnectionConfigEntity entity) {
        entity.withDefaults();
        SshConnectionConfigRecord record = new SshConnectionConfigRecord();
        record.setConnectionId(entity.getConnectionId());
        record.setConnectTimeout(entity.getConnectTimeout());
        record.setKeepaliveInterval(entity.getKeepaliveInterval());
        record.setStartupCommand(entity.getStartupCommand());
        record.setCompression((byte) (entity.getCompression() ? 1 : 0));
        record.setStrictHostKeyCheck((byte) (entity.getStrictHostKeyCheck() ? 1 : 0));
        record.setKnownHosts(entity.getKnownHosts());
        configDao.upsert(userId, record);
    }

    @Override
    public SshConnectionConfigEntity queryConnectionConfigById(String userId, String connectionId) {
        return configDao.findDetails(userId, connectionId).map(this::toConfigEntity).orElse(null);
    }

    private SshConnectionRecord connectionValues(SshConnectionEntity entity) {
        SshConnectionRecord record = new SshConnectionRecord();
        record.setConnectionName(entity.getConnectionName());
        record.setHost(entity.getHost());
        record.setPort(entity.getPort());
        record.setUsername(entity.getUsername());
        AuthTypeEnum authType = entity.getAuthType();
        if (authType == null && (hasValue(entity.getPassword()) || hasValue(entity.getPrivateKey()))) {
            authType = hasValue(entity.getPrivateKey()) ? AuthTypeEnum.PRIVATE_KEY : AuthTypeEnum.PASSWORD;
        }
        if (authType != null) {
            record.setAuthType((byte) authType.getCode());
        }
        return record;
    }

    private void setCredentials(SshConnectionRecord record, String password, String privateKey) {
        // 值由业务层作为明文传入；不按 Base64 外观判断是否已加密。
        if (hasValue(password)) {
            String ciphertext = passwordEncryptor.encrypt(password);
            if (ciphertext.length() > 512) {
                throw new IllegalArgumentException("SSH 密码过长");
            }
            record.setPassword(ciphertext);
            record.setEncrypted((byte) 1);
        }
        if (hasValue(privateKey)) {
            record.setPrivateKey(passwordEncryptor.encrypt(privateKey));
            record.setEncrypted((byte) 1);
        }
    }

    private SshConnectionEntity toEntity(SshConnectionRecord record) {
        return SshConnectionEntity.builder()
                .id(record.getId())
                .connectionId(record.getConnectionId())
                .connectionName(record.getConnectionName())
                .host(record.getHost())
                .port(record.getPort())
                .username(record.getUsername())
                .authType(AuthTypeEnum.fromCode(record.getAuthType()))
                .encrypted(record.getEncrypted().intValue())
                .status(ConnectionStatusEnum.fromCode(record.getStatus()))
                .userId(record.getUserId())
                .createdAt(record.getCreatedAt())
                .updatedAt(record.getUpdatedAt())
                .build();
    }

    private SshConnectionConfigEntity toConfigEntity(SshConnectionConfigRecord record) {
        return SshConnectionConfigEntity.builder()
                .id(record.getId())
                .connectionId(record.getConnectionId())
                .connectTimeout(record.getConnectTimeout())
                .keepaliveInterval(record.getKeepaliveInterval())
                .startupCommand(record.getStartupCommand())
                .compression(record.getCompression() == 1)
                .strictHostKeyCheck(record.getStrictHostKeyCheck() == 1)
                .knownHosts(record.getKnownHosts())
                .updatedAt(record.getUpdatedAt())
                .build();
    }

    private static boolean hasValue(String value) {
        return value != null && !value.isEmpty();
    }

}

