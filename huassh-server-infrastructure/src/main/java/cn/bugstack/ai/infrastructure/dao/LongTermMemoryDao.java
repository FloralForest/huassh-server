package cn.bugstack.ai.infrastructure.dao;

import cn.bugstack.ai.infrastructure.dao.jooq.tables.records.LongTermMemoryRecord;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

import java.util.List;

import static cn.bugstack.ai.infrastructure.dao.jooq.Tables.LONG_TERM_MEMORY;
import static org.jooq.impl.DSL.currentLocalDateTime;

/** 长期记忆 jOOQ DAO，保留 2-8 的先查后插/更新流程。 */
@Repository
public class LongTermMemoryDao {
    private final DSLContext dsl;

    public LongTermMemoryDao(DSLContext dsl) {
        this.dsl = dsl;
    }

    public LongTermMemoryRecord queryByIdentity(String userId, String memoryType, String memoryKey) {
        // 三个条件共同定位唯一键，不能仅按记忆键查询，避免串用户或记忆类型。
        var m = LONG_TERM_MEMORY;
        return dsl.selectFrom(m).where(m.USER_ID.eq(userId)).and(m.MEMORY_TYPE.eq(memoryType))
                .and(m.MEMORY_KEY.eq(memoryKey)).limit(1).fetchOne();
    }

    public void insert(LongTermMemoryRecord record) {
        var m = LONG_TERM_MEMORY;
        Long id = dsl.insertInto(m).set(m.USER_ID, record.getUserId()).set(m.SESSION_ID, record.getSessionId())
                .set(m.MEMORY_TYPE, record.getMemoryType()).set(m.MEMORY_KEY, record.getMemoryKey())
                .set(m.CONTENT, record.getContent()).set(m.KEYWORDS, record.getKeywords())
                .set(m.SOURCE_ROLE, record.getSourceRole()).set(m.CONFIDENCE, record.getConfidence())
                .set(m.HIT_COUNT, record.getHitCount()).returningResult(m.ID).fetchSingle().value1();
        record.setId(id);
    }

    public void update(LongTermMemoryRecord record) {
        var m = LONG_TERM_MEMORY;
        // 不改身份字段或创建时间，更新字段范围与原 Mapper 一致。
        dsl.update(m).set(m.SESSION_ID, record.getSessionId()).set(m.CONTENT, record.getContent())
                .set(m.KEYWORDS, record.getKeywords()).set(m.SOURCE_ROLE, record.getSourceRole())
                .set(m.CONFIDENCE, record.getConfidence()).set(m.HIT_COUNT, record.getHitCount())
                .set(m.UPDATED_AT, currentLocalDateTime()).where(m.ID.eq(record.getId())).execute();
    }

    public List<LongTermMemoryRecord> queryRecentByUserId(String userId, int limit) {
        var m = LONG_TERM_MEMORY;
        return dsl.selectFrom(m).where(m.USER_ID.eq(userId)).orderBy(m.UPDATED_AT.desc(), m.ID.desc())
                .limit(limit).fetch();
    }
}
