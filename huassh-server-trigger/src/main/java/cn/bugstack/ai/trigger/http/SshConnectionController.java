package cn.bugstack.ai.trigger.http;

import cn.bugstack.ai.types.security.Access;

import cn.bugstack.ai.api.dto.SshConnectionRequestDTO;
import cn.bugstack.ai.api.dto.SshConnectionResponseDTO;
import cn.bugstack.ai.api.response.Response;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionConfigEntity;
import cn.bugstack.ai.domain.ssh.model.entity.SshConnectionEntity;
import cn.bugstack.ai.domain.ssh.model.valobj.AuthTypeEnum;
import cn.bugstack.ai.domain.ssh.model.valobj.ConnectionStatusEnum;
import cn.bugstack.ai.domain.ssh.service.ISshConnectionService;
import cn.bugstack.ai.types.enums.ResponseCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

/**
 * SSH连接管理 HTTP控制器
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/ssh")
public class SshConnectionController implements cn.bugstack.ai.api.ISshConnectionService {

    // 现有 HTTP 接口未携带用户身份，沿用本机工作台的默认用户。
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Resource
    private ISshConnectionService sshConnectionDomainService;

    @RequestMapping(value = "create_connection", method = RequestMethod.POST)
    @Override
    public Response<SshConnectionResponseDTO> createConnection(@RequestBody SshConnectionRequestDTO requestDTO) {
        try {
            log.info("创建SSH连接 name={} host={}", requestDTO.getConnectionName(), requestDTO.getHost());

            SshConnectionEntity entity = toEntity(requestDTO);
            SshConnectionConfigEntity configEntity = toConfigEntity(requestDTO);

            sshConnectionDomainService.createConnection(entity, configEntity);

            return Response.<SshConnectionResponseDTO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(toResponseDTO(entity))
                    .build();
        } catch (IllegalArgumentException e) {
            log.warn("创建SSH连接参数错误: {}", e.getMessage());
            return Response.<SshConnectionResponseDTO>builder()
                    .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            log.error("创建SSH连接失败", e);
            return Response.<SshConnectionResponseDTO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(ResponseCode.UN_ERROR.getInfo())
                    .build();
        }
    }

    @RequestMapping(value = "update_connection", method = RequestMethod.POST)
    @Override
    public Response<SshConnectionResponseDTO> updateConnection(@RequestBody SshConnectionRequestDTO requestDTO) {
        try {
            log.info("更新SSH连接 connectionId={}", requestDTO.getConnectionId());

            SshConnectionEntity entity = toEntity(requestDTO);
            SshConnectionConfigEntity configEntity = toConfigEntity(requestDTO);

            sshConnectionDomainService.updateConnection(entity, configEntity);

            // 查询更新后的完整数据返回
            SshConnectionEntity updated = sshConnectionDomainService.getConnection(entity.getUserId(), entity.getConnectionId());

            return Response.<SshConnectionResponseDTO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(toResponseDTO(updated))
                    .build();
        } catch (IllegalArgumentException e) {
            log.warn("更新SSH连接参数错误: {}", e.getMessage());
            return Response.<SshConnectionResponseDTO>builder()
                    .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            log.error("更新SSH连接失败 connectionId={}", requestDTO.getConnectionId(), e);
            return Response.<SshConnectionResponseDTO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(ResponseCode.UN_ERROR.getInfo())
                    .build();
        }
    }

    @RequestMapping(value = "delete_connection", method = RequestMethod.POST)
    @Override
    public Response<Void> deleteConnection(@RequestParam("connectionId") String connectionId) {
        try {
            log.info("删除SSH连接 connectionId={}", connectionId);
            sshConnectionDomainService.deleteConnection(Access.userId(), connectionId);

            return Response.<Void>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .build();
        } catch (IllegalArgumentException e) {
            log.warn("删除SSH连接参数错误: {}", e.getMessage());
            return Response.<Void>builder()
                    .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            log.error("删除SSH连接失败 connectionId={}", connectionId, e);
            return Response.<Void>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(ResponseCode.UN_ERROR.getInfo())
                    .build();
        }
    }

    @RequestMapping(value = "get_connection", method = RequestMethod.GET)
    @Override
    public Response<SshConnectionResponseDTO> getConnection(@RequestParam("connectionId") String connectionId) {
        try {
            log.info("查询SSH连接 connectionId={}", connectionId);
            SshConnectionEntity entity = sshConnectionDomainService.getConnection(Access.userId(), connectionId);

            if (entity == null) {
                return Response.<SshConnectionResponseDTO>builder()
                        .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                        .info("连接不存在")
                        .build();
            }

            return Response.<SshConnectionResponseDTO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(toResponseDTO(entity))
                    .build();
        } catch (Exception e) {
            log.error("查询SSH连接失败 connectionId={}", connectionId, e);
            return Response.<SshConnectionResponseDTO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(ResponseCode.UN_ERROR.getInfo())
                    .build();
        }
    }

    @RequestMapping(value = "connection_list", method = RequestMethod.GET)
    @Override
    public Response<List<SshConnectionResponseDTO>> getConnectionList(@RequestParam(value = "userId", defaultValue = "default") String userId) {
        try {
            log.info("查询SSH连接列表 userId={}", userId);
            String owner = Access.userId(); // 请求参数不能决定数据归属。
            List<SshConnectionEntity> entities = sshConnectionDomainService.getConnectionList(owner);

            // 同步实际的连接状态
            List<SshConnectionResponseDTO> dtoList = entities.stream()
                    .map(entity -> {
                        // 检查实际的 SSH 连接状态
                        boolean actuallyConnected = sshConnectionDomainService.isConnected(owner, entity.getConnectionId());
                        if (actuallyConnected && entity.getStatus() != ConnectionStatusEnum.CONNECTED) {
                            entity.setStatus(ConnectionStatusEnum.CONNECTED);
                        } else if (!actuallyConnected && entity.getStatus() == ConnectionStatusEnum.CONNECTED) {
                            entity.setStatus(ConnectionStatusEnum.DISCONNECTED);
                        }
                        return toResponseDTO(entity);
                    })
                    .collect(Collectors.toList());

            return Response.<List<SshConnectionResponseDTO>>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(dtoList)
                    .build();
        } catch (Exception e) {
            log.error("查询SSH连接列表失败 userId={}", userId, e);
            return Response.<List<SshConnectionResponseDTO>>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(ResponseCode.UN_ERROR.getInfo())
                    .build();
        }
    }

    @RequestMapping(value = "connect", method = RequestMethod.POST)
    @Override
    public Response<Void> connect(@RequestParam("connectionId") String connectionId) {
        try {
            log.info("建立SSH连接 connectionId={}", connectionId);
            boolean success = sshConnectionDomainService.connect(Access.userId(), connectionId);

            if (success) {
                return Response.<Void>builder()
                        .code(ResponseCode.SUCCESS.getCode())
                        .info("连接成功")
                        .build();
            } else {
                return Response.<Void>builder()
                        .code(ResponseCode.UN_ERROR.getCode())
                        .info("连接失败，请检查主机地址、端口和认证信息")
                        .build();
            }
        } catch (IllegalArgumentException e) {
            log.warn("建立SSH连接参数错误: {}", e.getMessage());
            return Response.<Void>builder()
                    .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            log.error("建立SSH连接失败 connectionId={}", connectionId, e);
            return Response.<Void>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info("连接失败: " + e.getMessage())
                    .build();
        }
    }

    @RequestMapping(value = "disconnect", method = RequestMethod.POST)
    @Override
    public Response<Void> disconnect(@RequestParam("connectionId") String connectionId) {
        try {
            log.info("断开SSH连接 connectionId={}", connectionId);
            sshConnectionDomainService.disconnect(Access.userId(), connectionId);

            return Response.<Void>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info("已断开连接")
                    .build();
        } catch (Exception e) {
            log.error("断开SSH连接失败 connectionId={}", connectionId, e);
            return Response.<Void>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info("断开连接失败: " + e.getMessage())
                    .build();
        }
    }

    /**
     * 检查 SSH 连接真实状态（探活并纠正 DB 状态）
     * <p>
     * 供前端心跳/重连前主动调用，返回纠正后的最新状态码：
     * 0-未连接, 1-已连接, 2-连接中, 3-连接失败。
     *
     * @param connectionId 连接ID
     * @return 连接状态码（data 为 Integer）
     */
    @RequestMapping(value = "check_connection", method = RequestMethod.GET)
    public Response<Integer> checkConnection(@RequestParam("connectionId") String connectionId) {
        try {
            ConnectionStatusEnum status = sshConnectionDomainService.checkAndRefreshStatus(Access.userId(), connectionId);
            return Response.<Integer>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(status.getCode())
                    .build();
        } catch (Exception e) {
            log.error("检查SSH连接状态失败 connectionId={}", connectionId, e);
            return Response.<Integer>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info("检查连接状态失败: " + e.getMessage())
                    .data(ConnectionStatusEnum.DISCONNECTED.getCode())
                    .build();
        }
    }

    // ========== DTO <-> Entity 转换 ==========

    private SshConnectionEntity toEntity(SshConnectionRequestDTO dto) {
        return SshConnectionEntity.builder()
                .connectionId(dto.getConnectionId())
                .connectionName(dto.getConnectionName())
                .host(dto.getHost())
                .port(dto.getPort())
                .username(dto.getUsername())
                .authType(dto.getAuthType() != null ? AuthTypeEnum.fromCode(dto.getAuthType()) : AuthTypeEnum.PASSWORD)
                .password(dto.getPassword())
                .privateKey(dto.getPrivateKey())
                .userId(Access.userId())
                .build();
    }

    private SshConnectionConfigEntity toConfigEntity(SshConnectionRequestDTO dto) {
        return SshConnectionConfigEntity.builder()
                .connectTimeout(dto.getConnectTimeout())
                .keepaliveInterval(dto.getKeepaliveInterval())
                .startupCommand(dto.getStartupCommand())
                .compression(dto.getCompression())
                .strictHostKeyCheck(dto.getStrictHostKeyCheck())
                .build();
    }

    private SshConnectionResponseDTO toResponseDTO(SshConnectionEntity entity) {
        // 补齐 wali 的响应元数据，密码和私钥仍不进入响应 DTO。
        return SshConnectionResponseDTO.builder()
                .connectionId(entity.getConnectionId())
                .connectionName(entity.getConnectionName())
                .host(entity.getHost())
                .port(entity.getPort())
                .username(entity.getUsername())
                .authType(entity.getAuthType() != null ? entity.getAuthType().getCode() : null)
                .status(entity.getStatus() != null ? entity.getStatus().getCode() : null)
                .encrypted(entity.getEncrypted())
                .userId(entity.getUserId())
                .createdAt(entity.getCreatedAt() != null ? entity.getCreatedAt().format(FMT) : null)
                .updatedAt(entity.getUpdatedAt() != null ? entity.getUpdatedAt().format(FMT) : null)
                .build();
    }

}
