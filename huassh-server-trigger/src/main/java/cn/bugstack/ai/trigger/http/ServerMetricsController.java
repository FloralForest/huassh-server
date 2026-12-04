package cn.bugstack.ai.trigger.http;

import cn.bugstack.ai.api.dto.ServerMetricsResponseDTO;
import cn.bugstack.ai.api.dto.ServerDetailsResponseDTO;
import cn.bugstack.ai.api.response.Response;
import cn.bugstack.ai.domain.ssh.service.monitor.ServerMetricsService;
import cn.bugstack.ai.types.enums.ResponseCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.Set;

@Slf4j
@RestController
@Profile("dev")
@RequestMapping("/api/v1/ssh/metrics")
@CrossOrigin(originPatterns = {"http://localhost:[*]", "http://127.0.0.1:[*]", "http://[::1]:[*]",
        "http://tauri.localhost", "https://tauri.localhost", "tauri://localhost"})
public class ServerMetricsController {
    private final ServerMetricsService service;

    public ServerMetricsController(ServerMetricsService service) { this.service = service; }

    @ModelAttribute
    void requireLocal(HttpServletRequest request, HttpServletResponse response) {
        // 与现有 SSH/SFTP 接口保持相同边界；新增监控不能绕开本机访问限制。
        if (!Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1").contains(request.getRemoteAddr())
                || !Set.of("localhost", "127.0.0.1", "::1", "[::1]")
                .contains(request.getServerName().toLowerCase(Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "服务器监控仅允许本机访问。");
        }
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public Response<ServerMetricsResponseDTO> collect(@RequestParam("connectionId") String connectionId) {
        try {
            var value = service.collect("default", connectionId);
            var disk = value.disk();
            var dto = new ServerMetricsResponseDTO(value.sampledAt(), value.hostname(), value.system(), value.cpuCores(),
                    value.cpuUsage(), new ServerMetricsResponseDTO.Memory(value.memory().totalBytes(), value.memory().usedBytes()),
                    new ServerMetricsResponseDTO.Memory(value.swap().totalBytes(), value.swap().usedBytes()),
                    disk == null ? null : new ServerMetricsResponseDTO.Disk(disk.totalBytes(), disk.usedBytes(), disk.availableBytes(), disk.usagePercent()),
                    value.loadAverage(), value.uptimeSeconds(), value.networks().stream()
                    .map(item -> new ServerMetricsResponseDTO.Network(item.name(), item.receivedBytes(), item.transmittedBytes())).toList());
            return Response.<ServerMetricsResponseDTO>builder().code(ResponseCode.SUCCESS.getCode()).data(dto).build();
        } catch (IllegalArgumentException | IllegalStateException exception) {
            return Response.<ServerMetricsResponseDTO>builder().code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(exception.getMessage()).build();
        } catch (Exception exception) {
            log.warn("读取服务器指标失败 connectionId={}", connectionId, exception);
            return Response.<ServerMetricsResponseDTO>builder().code(ResponseCode.UN_ERROR.getCode())
                    .info("读取服务器指标失败，请检查服务日志。").build();
        }
    }

    @GetMapping(value = "/details", produces = MediaType.APPLICATION_JSON_VALUE)
    public Response<ServerDetailsResponseDTO> details(@RequestParam("connectionId") String connectionId) {
        try {
            var value = service.collectDetails("default", connectionId);
            // 与基础接口一样显式映射，不能直接序列化原始进程数据或连接实体。
            var mounts = value.mounts().stream().map(item -> {
                var space = item.space();
                var inodes = item.inodes();
                return new ServerDetailsResponseDTO.Mount(item.mountPoint(), item.fileSystem(),
                        space == null ? null : new ServerMetricsResponseDTO.Disk(space.totalBytes(), space.usedBytes(), space.availableBytes(), space.usagePercent()),
                        inodes == null ? null : new ServerDetailsResponseDTO.Inodes(inodes.total(), inodes.used(), inodes.usagePercent()));
            }).toList();
            var dto = new ServerDetailsResponseDTO(value.sampledAt(), value.uptimeSeconds(), mounts, value.mountsTruncated(),
                    value.disks().stream().map(item -> new ServerDetailsResponseDTO.DiskIo(item.name(), item.readBytes(), item.writtenBytes(), item.readOperations(), item.writeOperations())).toList(),
                    value.cpuProcesses().stream().map(item -> new ServerDetailsResponseDTO.Process(item.pid(), item.name(), item.cpuPercent(), item.memoryBytes())).toList(),
                    value.memoryProcesses().stream().map(item -> new ServerDetailsResponseDTO.Process(item.pid(), item.name(), item.cpuPercent(), item.memoryBytes())).toList(),
                    value.visibleProcesses(), value.processesTruncated(), value.warnings());
            return Response.<ServerDetailsResponseDTO>builder().code(ResponseCode.SUCCESS.getCode()).data(dto).build();
        } catch (IllegalArgumentException | IllegalStateException exception) {
            return Response.<ServerDetailsResponseDTO>builder().code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(exception.getMessage()).build();
        } catch (Exception exception) {
            log.warn("读取扩展监控失败 connectionId={}", connectionId, exception);
            return Response.<ServerDetailsResponseDTO>builder().code(ResponseCode.UN_ERROR.getCode())
                    .info("读取扩展监控失败，请检查服务日志。").build();
        }
    }
}
