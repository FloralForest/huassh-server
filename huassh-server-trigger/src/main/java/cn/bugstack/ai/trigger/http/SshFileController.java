package cn.bugstack.ai.trigger.http;

import cn.bugstack.ai.api.dto.RemoteDirectoryResponseDTO;
import cn.bugstack.ai.api.response.Response;
import cn.bugstack.ai.domain.ssh.service.file.SshFileService;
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
@RequestMapping("/api/v1/ssh/files")
@CrossOrigin(originPatterns = {"http://localhost:[*]", "http://127.0.0.1:[*]", "http://[::1]:[*]",
        "http://tauri.localhost", "https://tauri.localhost", "tauri://localhost"})
public class SshFileController {
    private final SshFileService service;

    public SshFileController(SshFileService service) { this.service = service; }

    @ModelAttribute
    void requireLocal(HttpServletRequest request, HttpServletResponse response) {
        // 沿用现有终端的本机工作台边界；客户端不能提交 userId 选择别人的连接。
        if (!Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1").contains(request.getRemoteAddr())
                || !Set.of("localhost", "127.0.0.1", "::1", "[::1]")
                .contains(request.getServerName().toLowerCase(Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "远程目录仅允许本机访问。");
        }
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public Response<RemoteDirectoryResponseDTO> list(@RequestParam("connectionId") String connectionId,
                                                    @RequestParam(value = "path", defaultValue = ".") String path) {
        try {
            var directory = service.list("default", connectionId, path);
            var dto = new RemoteDirectoryResponseDTO(directory.path(), directory.parent(), directory.entries().stream()
                    .map(entry -> new RemoteDirectoryResponseDTO.Entry(entry.name(), entry.kind(), entry.size())).toList(),
                    directory.truncated());
            return Response.<RemoteDirectoryResponseDTO>builder().code(ResponseCode.SUCCESS.getCode()).data(dto).build();
        } catch (IllegalArgumentException | IllegalStateException exception) {
            return Response.<RemoteDirectoryResponseDTO>builder().code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(exception.getMessage()).build();
        } catch (Exception exception) {
            log.warn("读取远程目录失败 connectionId={}", connectionId, exception);
            return Response.<RemoteDirectoryResponseDTO>builder().code(ResponseCode.UN_ERROR.getCode())
                    .info("读取目录失败，请检查服务日志。").build();
        }
    }
}
