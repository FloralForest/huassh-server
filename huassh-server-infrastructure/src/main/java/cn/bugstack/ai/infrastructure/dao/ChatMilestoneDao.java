package cn.bugstack.ai.infrastructure.dao;

import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.ChatMilestoneRecord;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

import java.util.List;

import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.CHAT_MILESTONE;

/** 对话里程碑 jOOQ DAO，返回最新事件在前的列表。 */
@Repository
public class ChatMilestoneDao {
    private final DSLContext dsl;

    public ChatMilestoneDao(DSLContext dsl) {
        this.dsl = dsl;
    }

    public void insert(ChatMilestoneRecord record) {
        var m = CHAT_MILESTONE;
        Long id = dsl.insertInto(m).set(m.SESSION_ID, record.getSessionId())
                .set(m.TYPE, record.getType()).set(m.CONTENT, record.getContent())
                .returningResult(m.ID).fetchSingle().value1();
        record.setId(id);
    }

    public List<ChatMilestoneRecord> queryRecentBySessionId(String sessionId, int limit) {
        return dsl.selectFrom(CHAT_MILESTONE).where(CHAT_MILESTONE.SESSION_ID.eq(sessionId))
                .orderBy(CHAT_MILESTONE.ID.desc()).limit(limit).fetch();
    }
}
