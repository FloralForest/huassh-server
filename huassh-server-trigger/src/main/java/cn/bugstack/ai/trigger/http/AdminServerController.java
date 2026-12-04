package cn.bugstack.ai.trigger.http;

import cn.bugstack.ai.api.response.Response;
import cn.bugstack.ai.domain.account.AccountPolicy;
import cn.bugstack.ai.domain.ssh.adapter.repository.ISshConnectionRepository;
import cn.bugstack.ai.domain.ssh.model.valobj.ServerOverview;
import cn.bugstack.ai.types.security.Access;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@Profile("dev")
@RequestMapping(value = "/api/v1/admin/servers", produces = "application/json")
public class AdminServerController {
    private final ISshConnectionRepository connections;
    public AdminServerController(ISshConnectionRepository connections) { this.connections = connections; }

    @GetMapping public Response<List<ServerOverview>> servers() {
        var actor = Access.require();
        // 安全过滤链之外再限定唯一管理员；不接受 userId/role 参数决定是否全量读取。
        if (!"ADMIN".equals(actor.role()) || !AccountPolicy.ADMIN_USERNAME.equals(actor.name()))
            throw new SecurityException("仅管理员可查看服务器概览");
        return Response.<List<ServerOverview>>builder().code("0000").info("成功")
                .data(connections.queryServerOverview()).build();
    }
}
