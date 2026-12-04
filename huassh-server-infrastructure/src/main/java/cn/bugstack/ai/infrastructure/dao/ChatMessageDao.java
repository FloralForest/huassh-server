package cn.bugstack.ai.infrastructure.dao;

import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.ChatMessageRecord;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

import java.util.List;

import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.CHAT_MESSAGE;

/** 聊天消息 jOOQ DAO，最近消息的排序与 2-8 保持一致。 */
@Repository
public class ChatMessageDao {
    private final DSLContext dsl;

    public ChatMessageDao(DSLContext dsl) {
        this.dsl = dsl;
    }

    public void insert(ChatMessageRecord record) {
        var m = CHAT_MESSAGE;
        // 自增主键回填 Record；不显式插入 created_at，保留数据库默认时间。
        Long id = dsl.insertInto(m).set(m.SESSION_ID, record.getSessionId()).set(m.ROLE, record.getRole())
                .set(m.CONTENT, record.getContent()).set(m.TOOL_NAME, record.getToolName())
                .set(m.TOOL_CALL_ID, record.getToolCallId()).set(m.PRIORITY, record.getPriority())
                .set(m.TOKEN_COUNT, record.getTokenCount()).returningResult(m.ID).fetchSingle().value1();
        record.setId(id);
    }

    public List<ChatMessageRecord> queryRecentBySessionId(String sessionId, int limit) {
        // 先倒序取最近 N 条，仓储负责反转为对话顺序，不能先升序再 LIMIT。
        return dsl.selectFrom(CHAT_MESSAGE).where(CHAT_MESSAGE.SESSION_ID.eq(sessionId))
                .orderBy(CHAT_MESSAGE.ID.desc()).limit(limit).fetch();
    }

    public List<ChatMessageRecord> queryDisplayMessages(String sessionId, Long beforeId, int limit) {
        var m = CHAT_MESSAGE;
        var condition = m.SESSION_ID.eq(sessionId).and(m.ROLE.in("user", "assistant"));
        if (beforeId != null) condition = condition.and(m.ID.lt(beforeId));
        return dsl.selectFrom(m).where(condition).orderBy(m.ID.desc()).limit(limit).fetch();
    }
}
