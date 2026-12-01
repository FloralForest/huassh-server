package cn.bugstack.ai.trigger.http;

import cn.bugstack.ai.api.dto.*;
import cn.bugstack.ai.api.response.Response;
import cn.bugstack.ai.domain.ssh.model.entity.TerminalSessionEntity;
import cn.bugstack.ai.domain.ssh.service.ISshTerminalService;
import cn.bugstack.ai.types.enums.ResponseCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.annotation.Resource;
import java.util.Set;

/**
 * SSH终端操作 HTTP 控制器
 * 提供终端会话的打开、原始I/O读写、大小调整、关闭等能力
 */
@Slf4j
@RestController
@Profile("dev")
@RequestMapping("/api/v1/ssh/terminal")
@CrossOrigin(originPatterns = {"http://localhost:[*]", "http://127.0.0.1:[*]", "http://[::1]:[*]",
        "http://tauri.localhost", "https://tauri.localhost", "tauri://localhost"})
public class SshTerminalController implements cn.bugstack.ai.api.ISshTerminalService {
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "::1", "[::1]");
    private static final Set<String> LOOPBACK_ADDRESSES = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");

    @Resource
    private ISshTerminalService sshTerminalDomainService;

    @ModelAttribute
    void requireLoopback(HttpServletRequest request, HttpServletResponse response) {
        // 没有登录鉴权，终端只能经本机访问；同时限制 Host，避免 DNS 重绑定绕过来源检查。
        if (!LOOPBACK_ADDRESSES.contains(request.getRemoteAddr())
                || !LOCAL_HOSTS.contains(request.getServerName().toLowerCase(java.util.Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "SSH 终端仅允许本机访问。");
        }
        response.setHeader("Cache-Control", "no-store");
    }

    @RequestMapping(value = "open", method = RequestMethod.POST)
    public Response<TerminalOpenResponseDTO> openTerminal(@RequestBody TerminalOpenRequestDTO requestDTO) {
        try {
            log.info("打开终端会话 connectionId={}", requestDTO.getConnectionId());

            int cols = requestDTO.getCols() != null ? requestDTO.getCols() : 120;
            int rows = requestDTO.getRows() != null ? requestDTO.getRows() : 24;
            validateSize(cols, rows);
            if (requestDTO.getConnectionId() == null || requestDTO.getConnectionId().isBlank()) {
                throw new IllegalArgumentException("请选择 SSH 连接。");
            }

            TerminalSessionEntity entity = sshTerminalDomainService.openTerminal(
                    requestDTO.getConnectionId(), cols, rows);

            // 只取已到达的输出。登录横幅可能分多次到达，剩余部分由 read 返回。
            String initialOutput = sshTerminalDomainService.readTerminal(entity.getSessionId());

            TerminalOpenResponseDTO response = TerminalOpenResponseDTO.builder()
                    .sessionId(entity.getSessionId())
                    .connectionId(entity.getConnectionId())
                    .initialOutput(initialOutput != null ? initialOutput : "")
                    .build();

            return Response.<TerminalOpenResponseDTO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(response)
                    .build();
        } catch (IllegalStateException | IllegalArgumentException e) {
            log.warn("打开终端会话参数错误: {}", e.getMessage());
            return Response.<TerminalOpenResponseDTO>builder()
                    .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            log.error("打开终端会话失败", e);
            return Response.<TerminalOpenResponseDTO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info("打开终端失败，请检查服务日志。")
                    .build();
        }
    }

    private static void validateSize(Integer cols, Integer rows) {
        if (cols == null || rows == null || cols < 1 || rows < 1 || cols > 1000 || rows > 1000) {
            throw new IllegalArgumentException("终端行列数必须在 1 到 1000 之间。");
        }
    }

    @RequestMapping(value = "exec", method = RequestMethod.POST)
    public Response<TerminalExecResponseDTO> execCommand(@RequestBody TerminalExecRequestDTO requestDTO) {
        try {
            String output = sshTerminalDomainService.executeCommand(
                    requestDTO.getSessionId(), requestDTO.getCommand());

            TerminalExecResponseDTO response = TerminalExecResponseDTO.builder()
                    .output(output)
                    .build();

            return Response.<TerminalExecResponseDTO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(response)
                    .build();
        } catch (IllegalArgumentException e) {
            log.warn("执行命令参数错误: {}", e.getMessage());
            return Response.<TerminalExecResponseDTO>builder()
                    .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            log.error("执行命令失败 sessionId={}", requestDTO.getSessionId(), e);
            return Response.<TerminalExecResponseDTO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info("执行命令失败，请检查服务日志。")
                    .build();
        }
    }

    @RequestMapping(value = "write", method = RequestMethod.POST)
    public Response<Void> writeToTerminal(@RequestBody TerminalWriteRequestDTO requestDTO) {
        try {
            if (requestDTO.getSessionId() == null || requestDTO.getInput() == null
                    || requestDTO.getInput().length() > 65_536) {
                throw new IllegalArgumentException("无效的终端输入。");
            }
            sshTerminalDomainService.writeTerminal(requestDTO.getSessionId(), requestDTO.getInput());
            return Response.<Void>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .build();
        } catch (IllegalArgumentException e) {
            log.warn("写入终端参数错误: {}", e.getMessage());
            return Response.<Void>builder()
                    .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            log.error("写入终端失败 sessionId={}", requestDTO.getSessionId(), e);
            return Response.<Void>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info("写入终端失败，请检查服务日志。")
                    .build();
        }
    }

    @RequestMapping(value = "read", method = RequestMethod.GET)
    public Response<TerminalReadResponseDTO> readFromTerminal(@RequestParam("sessionId") String sessionId) {
        try {
            boolean closed = sshTerminalDomainService.getTerminalSession(sessionId) == null;
            String output = "";
            if (!closed) {
                String chunk = sshTerminalDomainService.readTerminal(sessionId);
                if (chunk != null) output = chunk;
                closed = !sshTerminalDomainService.sessionExists(sessionId);
                if (closed) {
                    // 读线程可能刚在第一次取数据后退出，关闭前再取一次，保留尾部输出。
                    String tail = sshTerminalDomainService.readTerminal(sessionId);
                    if (tail != null) output += tail;
                    sshTerminalDomainService.closeTerminal(sessionId);
                }
            }
            TerminalReadResponseDTO response = TerminalReadResponseDTO.builder()
                    .output(output)
                    .closed(closed)
                    .build();
            return Response.<TerminalReadResponseDTO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(response)
                    .build();
        } catch (IllegalArgumentException e) {
            log.warn("读取终端参数错误: {}", e.getMessage());
            return Response.<TerminalReadResponseDTO>builder()
                    .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            log.error("读取终端失败 sessionId={}", sessionId, e);
            return Response.<TerminalReadResponseDTO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info("读取终端失败，请检查服务日志。")
                    .build();
        }
    }

    @RequestMapping(value = "resize", method = RequestMethod.POST)
    public Response<Void> resizeTerminal(@RequestBody TerminalResizeRequestDTO requestDTO) {
        try {
            validateSize(requestDTO.getCols(), requestDTO.getRows());
            if (requestDTO.getSessionId() == null) throw new IllegalArgumentException("终端会话 ID 不能为空。");
            sshTerminalDomainService.resizeTerminal(
                    requestDTO.getSessionId(), requestDTO.getCols(), requestDTO.getRows());

            return Response.<Void>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .build();
        } catch (IllegalArgumentException e) {
            return Response.<Void>builder()
                    .code(ResponseCode.ILLEGAL_PARAMETER.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            log.error("调整终端大小失败 sessionId={}", requestDTO.getSessionId(), e);
            return Response.<Void>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info("调整终端大小失败，请检查服务日志。")
                    .build();
        }
    }

    @RequestMapping(value = "close", method = RequestMethod.POST)
    public Response<Void> closeTerminal(@RequestParam("sessionId") String sessionId) {
        try {
            log.info("关闭终端会话 sessionId={}", sessionId);
            sshTerminalDomainService.closeTerminal(sessionId);

            return Response.<Void>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .build();
        } catch (Exception e) {
            log.error("关闭终端会话失败 sessionId={}", sessionId, e);
            return Response.<Void>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info("关闭终端会话失败，请检查服务日志。")
                    .build();
        }
    }

}
