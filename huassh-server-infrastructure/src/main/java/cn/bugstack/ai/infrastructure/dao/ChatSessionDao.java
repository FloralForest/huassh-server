package cn.bugstack.ai.infrastructure.dao;

import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.ChatSessionRecord;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

import java.util.List;

import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.CHAT_SESSION;

/** 对话会话 jOOQ DAO，对齐 2-8 的会话 Mapper。 */
@Repository
public class ChatSessionDao {
    private final DSLContext dsl;

    public ChatSessionDao(DSLContext dsl) {
        this.dsl = dsl;
    }

    public void insert(ChatSessionRecord record) {
        // 只写业务字段，创建和更新时间使用数据库默认值。
        var s = CHAT_SESSION;
        dsl.insertInto(s).set(s.ID, record.getId()).set(s.AGENT_ID, record.getAgentId())
                .set(s.USER_ID, record.getUserId()).set(s.TITLE, record.getTitle())
                .set(s.MESSAGE_COUNT, record.getMessageCount()).execute();
    }

    public void updateMessageCount(String sessionId) {
        // 与原 Mapper 一致，在数据库中自增，避免读出后加一造成计数丢失。
        dsl.update(CHAT_SESSION).set(CHAT_SESSION.MESSAGE_COUNT, CHAT_SESSION.MESSAGE_COUNT.plus(1))
                .set(CHAT_SESSION.UPDATED_AT, java.time.LocalDateTime.now())
                .where(CHAT_SESSION.ID.eq(sessionId)).execute();
    }

    public ChatSessionRecord findSession(String agentId, String userId, String sessionId) {
        var s = CHAT_SESSION;
        return dsl.selectFrom(s).where(s.ID.eq(sessionId).and(s.AGENT_ID.eq(agentId)).and(s.USER_ID.eq(userId))).fetchOne();
    }

    public void updateTitle(String sessionId, String title) {
        dsl.update(CHAT_SESSION).set(CHAT_SESSION.TITLE, title)
                .where(CHAT_SESSION.ID.eq(sessionId).and(CHAT_SESSION.TITLE.eq("新会话"))).execute();
    }

    public List<ChatSessionRecord> querySessionList(String agentId, String userId, int limit) {
        var condition = CHAT_SESSION.USER_ID.eq(userId);
        if (agentId != null && !agentId.isEmpty()) condition = condition.and(CHAT_SESSION.AGENT_ID.eq(agentId));
        return dsl.selectFrom(CHAT_SESSION).where(condition).orderBy(CHAT_SESSION.UPDATED_AT.desc())
                .limit(limit).fetch();
    }
}
