package cn.bugstack.ai.test.infrastructure.dao;

import cn.bugstack.ai.domain.agent.model.entity.ChatMessageEntity;
import cn.bugstack.ai.domain.agent.model.entity.ChatSessionEntity;
import cn.bugstack.ai.domain.agent.model.entity.LongTermMemoryEntity;
import cn.bugstack.ai.domain.agent.model.valobj.prompt.MilestoneVO;
import cn.bugstack.ai.domain.agent.service.memory.LongTermMemoryService;
import cn.bugstack.ai.infrastructure.adapter.repository.ChatHistoryRepository;
import cn.bugstack.ai.infrastructure.adapter.repository.LongTermMemoryRepository;
import cn.bugstack.ai.infrastructure.dao.ChatMessageDao;
import cn.bugstack.ai.infrastructure.dao.ChatMilestoneDao;
import cn.bugstack.ai.infrastructure.dao.ChatSessionDao;
import cn.bugstack.ai.infrastructure.dao.LongTermMemoryDao;
import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.ChatMessageRecord;
import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.ChatMilestoneRecord;
import org.junit.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jooq.JooqAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

/** 2-8 聊天与长期记忆持久层回归：真实入库保留中文样例，不加载模型或 SSH 服务。 */
public class ChatPersistenceTest {
    private final String userId = "持久层回归-" + UUID.randomUUID().toString().replace("-", "");

    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class,
                        FlywayAutoConfiguration.class, JooqAutoConfiguration.class))
                .withUserConfiguration(ChatSessionDao.class, ChatMessageDao.class, ChatMilestoneDao.class,
                        LongTermMemoryDao.class, ChatHistoryRepository.class, LongTermMemoryRepository.class,
                        LongTermMemoryService.class)
                .withPropertyValues("spring.profiles.active=dev");
    }

    @Test
    public void testMessages() {
        context().run(app -> {
            assertNull(app.getStartupFailure());
            var history = app.getBean(ChatHistoryRepository.class);
            String id = saveSession(history, "测试智能体", userId);
            for (String content : List.of("第一条用户消息", "第二条助手消息", "第三条工具消息")) {
                history.saveMessage(ChatMessageEntity.builder().sessionId(id).role("user").content(content)
                        .priority("MEDIUM").tokenCount(3).build());
            }
            // 必须取最新两条，再恢复为正序；不能误取最早两条。
            var recent = history.getRecentMessages(id, 2);
            assertEquals(List.of("第二条助手消息", "第三条工具消息"),
                    recent.stream().map(ChatMessageEntity::getContent).toList());
            assertTrue(recent.get(0).getId() < recent.get(1).getId());
            assertNotNull(recent.get(0).getCreatedAt());
            assertEquals(3, history.queryMessageList(id, 100).size());
            assertEquals(3, history.querySessionList("测试智能体", userId, 10).get(0).getMessageCount().intValue());
            assertEquals("第三条工具消息", history.getMessagesWithBudget(id, 4).get(0).getContent());
            assertEquals(1, history.getMessagesWithBudget(id, 4).size());
            assertTrue(history.getRecentMessages(id, 0).isEmpty());
            assertTrue(history.getRecentMessages(UUID.randomUUID().toString(), 10).isEmpty());
            System.out.println("消息与计数入库成功，sessionId=" + id);
        });
    }

    @Test
    public void testSessionFilters() {
        context().run(app -> {
            assertNull(app.getStartupFailure());
            var history = app.getBean(ChatHistoryRepository.class);
            String id = saveSession(history, "智能体甲", userId);
            saveSession(history, "智能体乙", userId);
            saveSession(history, "智能体甲", userId + "乙");
            assertEquals(id, history.querySessionList("智能体甲", userId, 10).get(0).getId());
            assertEquals(1, history.querySessionList("智能体甲", userId, 10).size());
            assertEquals(2, history.querySessionList(null, userId, 10).size());
            assertEquals(2, history.querySessionList("", userId, 10).size());
            assertEquals(1, history.querySessionList(null, userId, 1).size());
            assertTrue(history.querySessionList("不存在的智能体", userId, 10).isEmpty());
            var session = history.querySessionList("智能体甲", userId, 10).get(0);
            assertNotNull(session.getCreatedAt());
            assertNotNull(session.getUpdatedAt());
        });
    }

    @Test
    public void testMilestones() {
        context().run(app -> {
            assertNull(app.getStartupFailure());
            var history = app.getBean(ChatHistoryRepository.class);
            String id = saveSession(history, "里程碑测试智能体", userId);
            history.saveMilestone(id, MilestoneVO.builder().type(MilestoneVO.Type.TASK_CHANGE)
                    .content("切换到服务器诊断任务").build());
            history.saveMilestone(id, MilestoneVO.builder().type(MilestoneVO.Type.ERROR)
                    .content("发现测试错误信号").build());
            var milestones = history.getRecentMilestones(id, 2);
            assertEquals(List.of("发现测试错误信号", "切换到服务器诊断任务"),
                    milestones.stream().map(MilestoneVO::getContent).toList());
            assertEquals(MilestoneVO.Type.ERROR, milestones.get(0).getType());
            assertTrue(milestones.get(0).getTimestamp() > 0);
            assertEquals(1, history.getRecentMilestones(id, 1).size());
            assertTrue(history.getRecentMilestones(UUID.randomUUID().toString(), 10).isEmpty());
        });
    }

    @Test
    public void testMemory() {
        context().run(app -> {
            assertNull(app.getStartupFailure());
            var repository = app.getBean(LongTermMemoryRepository.class);
            var dao = app.getBean(LongTermMemoryDao.class);
            var memory = LongTermMemoryEntity.builder().userId(userId).sessionId(UUID.randomUUID().toString())
                    .memoryType("USER_PREFERENCE").memoryKey("操作偏好").content("默认使用中文回答")
                    .keywords("中文,回答").sourceRole("user").confidence(0.85).hitCount(1).build();
            repository.saveOrUpdate(memory);
            var original = dao.queryByIdentity(userId, "USER_PREFERENCE", "操作偏好");
            assertNotNull(original);
            assertTrue(original.getId() > 0);
            assertNotNull(original.getCreatedAt());
            // 第二次写同一身份只更新内容并命中次数加一，不再插入新行。
            memory.setContent("默认使用中文，优先给出结论");
            memory.setKeywords(null);
            memory.setConfidence(0.78);
            memory.setSessionId(UUID.randomUUID().toString());
            repository.saveOrUpdate(memory);
            var updated = repository.queryRecentByUserId(userId, 10);
            assertEquals(1, updated.size());
            assertEquals(original.getId(), updated.get(0).getId());
            assertEquals(2, updated.get(0).getHitCount().intValue());
            assertEquals(0.78, updated.get(0).getConfidence(), 0.00001);
            assertEquals(memory.getContent(), updated.get(0).getContent());
            assertNull(updated.get(0).getKeywords());
            assertEquals(original.getCreatedAt(), dao.queryByIdentity(userId, "USER_PREFERENCE", "操作偏好").getCreatedAt());
            // 同键但不同用户或类型是不同记忆，不能误更新原记录。
            memory.setUserId(userId + "乙");
            repository.saveOrUpdate(memory);
            assertEquals(1, repository.queryRecentByUserId(userId + "乙", 10).get(0).getHitCount().intValue());
            memory.setUserId(userId);
            memory.setMemoryType("ENVIRONMENT_FACT");
            repository.saveOrUpdate(memory);
            assertEquals(2, repository.queryRecentByUserId(userId, 10).size());
            assertEquals(1, repository.queryRecentByUserId(userId, 1).size());
            assertNull(dao.queryByIdentity(userId, "USER_PREFERENCE", "不存在的记忆键"));
            assertTrue(repository.queryRecentByUserId(UUID.randomUUID().toString(), 10).isEmpty());
            System.out.println("长期记忆新增、更新与用户隔离验证成功，userId=" + userId);
        });
    }

    @Test
    public void testGeneratedIds() {
        context().run(app -> {
            assertNull(app.getStartupFailure());
            String id = saveSession(app.getBean(ChatHistoryRepository.class), "主键回填测试智能体", userId);
            var message = new ChatMessageRecord();
            message.setSessionId(id);
            message.setRole("tool");
            message.setContent("测试工具输出");
            message.setToolName("executeCommand");
            message.setToolCallId("测试工具调用");
            message.setPriority("HIGH");
            message.setTokenCount(6);
            app.getBean(ChatMessageDao.class).insert(message);
            assertTrue(message.getId() > 0);
            var loaded = app.getBean(ChatMessageDao.class).queryRecentBySessionId(id, 1).get(0);
            assertEquals("executeCommand", loaded.getToolName());
            assertEquals("测试工具调用", loaded.getToolCallId());
            var milestone = new ChatMilestoneRecord();
            milestone.setSessionId(id);
            milestone.setType("DECISION");
            milestone.setContent("验证数据库主键回填");
            app.getBean(ChatMilestoneDao.class).insert(milestone);
            assertTrue(milestone.getId() > 0);
        });
    }

    @Test
    public void testRecall() {
        context().run(app -> {
            assertNull(app.getStartupFailure());
            var history = app.getBean(ChatHistoryRepository.class);
            var service = app.getBean(LongTermMemoryService.class);
            String id = saveSession(history, "长期记忆召回测试智能体", userId);
            service.saveUserMessage(userId, id, "以后默认使用中文回答", "用户偏好", true);
            // 只传入模拟工具结果以验证落库与提取，不会连接或执行真实 SSH。
            service.saveToolMessage(userId, id, "executeCommand", "召回测试工具调用",
                    "Debian GNU/Linux 12\nredis_version:7.0.11", true);
            service.saveAssistantMessage(userId, id, "结论：已识别测试环境和 Redis 版本");
            assertEquals(List.of("user", "tool", "assistant"), history.getRecentMessages(id, 10)
                    .stream().map(ChatMessageEntity::getRole).toList());
            assertEquals(3, history.querySessionList(null, userId, 10).get(0).getMessageCount().intValue());
            var memories = service.queryRelevantMemories(userId, "redis", 10);
            assertTrue(memories.stream().anyMatch(memory -> "USER_PREFERENCE".equals(memory.getMemoryType())));
            assertTrue(memories.stream().anyMatch(memory -> "SOFTWARE_FACT".equals(memory.getMemoryType())
                    && memory.getContent().contains("7.0.11")));
            assertTrue(service.buildMemorySummary(userId, "redis", 10).contains("7.0.11"));
            assertTrue(service.queryRelevantMemories(userId + "乙", "redis", 10).isEmpty());
        });
    }

    private static String saveSession(ChatHistoryRepository history, String agentId, String userId) {
        String id = UUID.randomUUID().toString();
        history.saveSession(ChatSessionEntity.builder().id(id).agentId(agentId).userId(userId)
                .title("聊天持久层回归会话").messageCount(0).build());
        return id;
    }
}
