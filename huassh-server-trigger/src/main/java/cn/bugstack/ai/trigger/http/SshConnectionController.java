package cn.bugstack.ai.trigger.http;

import cn.bugstack.ai.api.ISshConnectionService;
import cn.bugstack.ai.api.dto.SshConnectionRequestDTO;
import cn.bugstack.ai.api.dto.SshConnectionResponseDTO;
import cn.bugstack.ai.api.response.Response;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.AuthTypeEnum;
import cn.bugstack.ai.domain.ssh.model.valobj.ConnectionStatusEnum;
import cn.bugstack.ai.domain.ssh.service.ISshConnectionDomainService;
import cn.bugstack.ai.types.enums.ResponseCode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.function.Supplier;

/** SSH 连接管理：当前仅供本机开发工作台使用。 */
@Slf4j
@RestController
@Profile("dev")
@RequiredArgsConstructor
@RequestMapping("/api/v1/ssh")
@CrossOrigin(originPatterns = {"http://localhost:[*]", "http://127.0.0.1:[*]", "http://[::1]:[*]",
        "http://tauri.localhost", "https://tauri.localhost", "tauri://localhost"})
public class SshConnectionController implements ISshConnectionService {
    // 接口还没有登录态；不能把客户端提交的 userId 当作身份凭据。
    private static final String LOCAL_USER = "default";
    private final ISshConnectionDomainService sshConnectionDomainService;

    @ModelAttribute
    void requireLoopback(HttpServletRequest request) {
        // 这些接口尚无登录鉴权；即使有人改了绑定地址，也不接受直接的远端请求。
        try {
            if (InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()) return;
        } catch (UnknownHostException ignored) {
            // 无效地址按非本机处理。
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "SSH 管理仅允许本机访问。");
    }

    @PostMapping("/create_connection")
    @Override
    public Response<SshConnectionResponseDTO> createConnection(@RequestBody SshConnectionRequestDTO request) {
        return handle("创建连接失败，请检查服务日志及 SSH 加密密钥配置。", () -> {
            SshConnectionEntity entity = toEntity(request);
            sshConnectionDomainService.createConnection(entity, toConfig(request, null));
            return detail(entity.getConnectionId());
        });
    }

    @PostMapping("/update_connection")
    @Override
    public Response<SshConnectionResponseDTO> updateConnection(@RequestBody SshConnectionRequestDTO request) {
        return handle("更新连接失败，请检查服务日志及 SSH 加密密钥配置。", () -> {
            SshConnectionEntity entity = toEntity(request);
            var existing = requireConnection(entity.getConnectionId());
            if (entity.getAuthType() != existing.getAuthType()
                    && !hasCredential(entity.getAuthType() == AuthTypeEnum.PASSWORD ? entity.getPassword() : entity.getPrivateKey())) {
                throw new IllegalArgumentException("切换认证方式时，请填写新的凭据。");
            }
            var config = sshConnectionDomainService.getConnectionConfig(LOCAL_USER, entity.getConnectionId());
            sshConnectionDomainService.updateConnection(entity, toConfig(request, config));
            return detail(entity.getConnectionId());
        });
    }

    @PostMapping("/delete_connection")
    @Override
    public Response<Void> deleteConnection(@RequestParam("connectionId") String connectionId) {
        return handle("删除连接失败，请检查服务日志。", () -> {
            requireConnection(connectionId);
            sshConnectionDomainService.deleteConnection(LOCAL_USER, connectionId);
            return null;
        });
    }

    @GetMapping("/get_connection")
    @Override
    public Response<SshConnectionResponseDTO> getConnection(@RequestParam("connectionId") String connectionId) {
        return handle("查询连接失败，请检查服务日志。", () -> detail(connectionId));
    }

    @GetMapping("/connection_list")
    @Override
    public Response<List<SshConnectionResponseDTO>> getConnectionList(
            @RequestParam(value = "userId", defaultValue = LOCAL_USER) String userId) {
        return handle("加载连接列表失败，请检查服务日志和 MySQL 配置。", () -> {
            checkLocalUser(userId);
            return sshConnectionDomainService.getConnectionList(LOCAL_USER).stream().map(this::summary).toList();
        });
    }

    @PostMapping("/connect")
    @Override
    public Response<Void> connect(@RequestParam("connectionId") String connectionId) {
        return handleResponse("连接失败，请检查服务日志及 SSH 加密密钥配置。", () -> {
            validateId(connectionId);
            if (!sshConnectionDomainService.connect(LOCAL_USER, connectionId)) {
                return failure(ResponseCode.UN_ERROR, "连接失败，请检查主机、端口、认证信息及主机密钥。");
            }
            return success(null);
        });
    }

    @PostMapping("/disconnect")
    @Override
    public Response<Void> disconnect(@RequestParam("connectionId") String connectionId) {
        return handle("断开连接失败，请检查服务日志。", () -> {
            requireConnection(connectionId);
            sshConnectionDomainService.disconnect(LOCAL_USER, connectionId);
            return null;
        });
    }

    private SshConnectionEntity requireConnection(String connectionId) {
        validateId(connectionId);
        var entity = sshConnectionDomainService.getConnection(LOCAL_USER, connectionId);
        if (entity == null) throw new IllegalArgumentException("连接不存在。");
        return entity;
    }

    private SshConnectionResponseDTO detail(String connectionId) {
        var dto = summary(requireConnection(connectionId));
        var config = sshConnectionDomainService.getConnectionConfig(LOCAL_USER, connectionId);
        if (config != null) {
            dto.setConnectTimeout(config.getConnectTimeout());
            dto.setKeepaliveInterval(config.getKeepaliveInterval());
            dto.setStartupCommand(config.getStartupCommand());
            dto.setCompression(config.getCompression());
            dto.setStrictHostKeyCheck(config.getStrictHostKeyCheck());
        }
        return dto;
    }

    private SshConnectionResponseDTO summary(SshConnectionEntity entity) {
        var status = entity.getStatus();
        if (status == ConnectionStatusEnum.CONNECTED
                && !sshConnectionDomainService.isConnected(LOCAL_USER, entity.getConnectionId())) {
            status = ConnectionStatusEnum.DISCONNECTED;
        }
        // 只返回界面所需字段，不返回凭据、加密信息或 known_hosts。
        return SshConnectionResponseDTO.builder()
                .connectionId(entity.getConnectionId())
                .connectionName(entity.getConnectionName())
                .host(entity.getHost())
                .port(entity.getPort())
                .username(entity.getUsername())
                .authType(entity.getAuthType().getCode())
                .status(status.getCode())
                .build();
    }

    private SshConnectionEntity toEntity(SshConnectionRequestDTO request) {
        checkLocalUser(request.getUserId());
        if (request.getAuthType() != null && request.getAuthType() != 1 && request.getAuthType() != 2) {
            throw new IllegalArgumentException("认证方式无效。");
        }
        var auth = request.getAuthType() == null ? AuthTypeEnum.PASSWORD : AuthTypeEnum.fromCode(request.getAuthType());
        return SshConnectionEntity.builder()
                .connectionId(request.getConnectionId())
                .connectionName(request.getConnectionName())
                .host(request.getHost())
                .port(request.getPort())
                .username(request.getUsername())
                .authType(auth)
                .password(auth == AuthTypeEnum.PASSWORD ? request.getPassword() : null)
                .privateKey(auth == AuthTypeEnum.PRIVATE_KEY ? request.getPrivateKey() : null)
                .userId(LOCAL_USER)
                .build();
    }

    private SshConnectionConfigEntity toConfig(SshConnectionRequestDTO request, SshConnectionConfigEntity existing) {
        if (request.getConnectTimeout() != null && (request.getConnectTimeout() < 1 || request.getConnectTimeout() > 60)) {
            throw new IllegalArgumentException("连接超时须在 1 到 60 秒之间。");
        }
        if (request.getKeepaliveInterval() != null && (request.getKeepaliveInterval() < 0 || request.getKeepaliveInterval() > 3600)) {
            throw new IllegalArgumentException("保活间隔须在 0 到 3600 秒之间。");
        }
        if (request.getStartupCommand() != null && request.getStartupCommand().length() > 512) {
            throw new IllegalArgumentException("启动命令最多 512 个字符。");
        }
        // 更新按已传字段覆盖，避免一次基本信息编辑清空高级设置或主机信任记录。
        var config = existing == null ? new SshConnectionConfigEntity() : existing;
        if (request.getConnectTimeout() != null) config.setConnectTimeout(request.getConnectTimeout());
        if (request.getKeepaliveInterval() != null) config.setKeepaliveInterval(request.getKeepaliveInterval());
        if (request.getStartupCommand() != null) config.setStartupCommand(request.getStartupCommand());
        if (request.getCompression() != null) config.setCompression(request.getCompression());
        if (request.getStrictHostKeyCheck() != null) config.setStrictHostKeyCheck(request.getStrictHostKeyCheck());
        return config;
    }

    private static boolean hasCredential(String credential) {
        return credential != null && !credential.isEmpty();
    }

    private static void checkLocalUser(String userId) {
        if (userId != null && !userId.isBlank() && !LOCAL_USER.equals(userId)) {
            throw new IllegalArgumentException("当前接口仅支持本机默认用户。");
        }
    }

    private static void validateId(String id) {
        if (id == null || id.isBlank() || id.length() > 64) {
            throw new IllegalArgumentException("连接 ID 无效。");
        }
    }

    private <T> Response<T> handle(String message, Supplier<T> action) {
        return handleResponse(message, () -> success(action.get()));
    }

    private <T> Response<T> handleResponse(String message, Supplier<Response<T>> action) {
        try {
            return action.get();
        } catch (IllegalArgumentException ex) {
            return failure(ResponseCode.ILLEGAL_PARAMETER, ex.getMessage());
        } catch (Exception ex) {
            log.error(message, ex);
            return failure(ResponseCode.UN_ERROR, message);
        }
    }

    private static <T> Response<T> success(T data) {
        return Response.<T>builder().code(ResponseCode.SUCCESS.getCode()).info(ResponseCode.SUCCESS.getInfo()).data(data).build();
    }

    private static <T> Response<T> failure(ResponseCode code, String info) {
        return Response.<T>builder().code(code.getCode()).info(info).build();
    }
}
