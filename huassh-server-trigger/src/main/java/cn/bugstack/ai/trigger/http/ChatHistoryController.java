package cn.bugstack.ai.trigger.http;

import cn.bugstack.ai.api.dto.ChatHistoryResponseDTO;
import cn.bugstack.ai.api.response.Response;
import cn.bugstack.ai.domain.agent.service.chat.ChatHistoryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@RestController
@Profile("dev")
@RequestMapping(value = "/api/v1/chat", produces = org.springframework.http.MediaType.APPLICATION_JSON_VALUE)
@CrossOrigin(originPatterns = {"http://localhost:[*]", "http://127.0.0.1:[*]", "http://[::1]:[*]", "http://tauri.localhost", "https://tauri.localhost", "tauri://localhost"})
public class ChatHistoryController {
    private final ChatHistoryService history;
    public ChatHistoryController(ChatHistoryService history) { this.history = history; }

    @ModelAttribute void local(HttpServletRequest request, HttpServletResponse response) {
        // 当前应用没有登录鉴权，历史先保持本机边界；匿名 userId 不是安全令牌。
        if (!Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1").contains(request.getRemoteAddr())
                || !Set.of("localhost", "127.0.0.1", "::1", "[::1]").contains(request.getServerName().toLowerCase(Locale.ROOT)))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        response.setHeader("Cache-Control", "no-store");
    }
    @GetMapping("/sessions") public Response<List<ChatHistoryResponseDTO.Session>> sessions(
            @RequestParam("agentId") String agentId, @RequestParam("userId") String userId, @RequestParam(value = "limit", defaultValue = "50") int limit) {
        try {
            var rows = history.sessions(agentId, userId, limit).stream().map(row -> new ChatHistoryResponseDTO.Session(
                    row.getId(), row.getTitle(), time(row.getUpdatedAt()), row.getMessageCount() == null ? 0 : row.getMessageCount())).toList();
            return Response.<List<ChatHistoryResponseDTO.Session>>builder().code("0000").data(rows).build();
        } catch (IllegalArgumentException error) { return Response.<List<ChatHistoryResponseDTO.Session>>builder().code("0002").info(error.getMessage()).build(); }
        catch (Exception error) { return Response.<List<ChatHistoryResponseDTO.Session>>builder().code("0001").info("读取聊天历史失败，请检查数据库服务。").build(); }
    }
    @GetMapping("/messages") public Response<ChatHistoryResponseDTO.Page> messages(
            @RequestParam("agentId") String agentId, @RequestParam("userId") String userId, @RequestParam("sessionId") String sessionId,
            @RequestParam(value = "beforeId", required = false) Long beforeId, @RequestParam(value = "limit", defaultValue = "100") int limit) {
        try {
            var page = history.messages(agentId, userId, sessionId, beforeId, limit);
            var rows = page.messages().stream().map(row -> new ChatHistoryResponseDTO.Message(row.getId().toString(),
                    row.getRole(), row.getContent(), time(row.getCreatedAt()))).toList();
            return Response.<ChatHistoryResponseDTO.Page>builder().code("0000")
                    .data(new ChatHistoryResponseDTO.Page(rows, page.hasMore(), page.nextBeforeId())).build();
        } catch (IllegalArgumentException error) { return Response.<ChatHistoryResponseDTO.Page>builder().code("0002").info(error.getMessage()).build(); }
        catch (Exception error) { return Response.<ChatHistoryResponseDTO.Page>builder().code("0001").info("读取聊天消息失败，请检查数据库服务。").build(); }
    }
    private static long time(Date value) { return value == null ? 0 : value.getTime(); }
}
