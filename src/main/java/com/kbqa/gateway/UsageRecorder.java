package com.kbqa.gateway;

import com.kbqa.gateway.entity.LlmUsageRecord;
import com.kbqa.gateway.repository.LlmUsageRecordRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 用量落库。
 *
 * <p>三条纪律：
 * <ol>
 *   <li><b>独立事务</b>（{@code REQUIRES_NEW}）：业务事务回滚了，这条"钱已经真花掉了"的记录也应该留下。</li>
 *   <li><b>幂等</b>：以 {@code (trace_id, attempt_no)} 为键，重复持久化（重放/重试）只留一条；
 *       真实多次尝试的 attempt_no 不同，不会互相覆盖，也不会漏计。</li>
 *   <li><b>吞异常</b>：计量失败绝不能让用户拿不到答案。宁可少一条记录，也不能让问答接口报错。</li>
 * </ol>
 */
@Service
public class UsageRecorder {

    private static final Logger log = LoggerFactory.getLogger(UsageRecorder.class);

    private final LlmUsageRecordRepository repository;
    private final GatewayProperties properties;

    public UsageRecorder(LlmUsageRecordRepository repository, GatewayProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(LlmUsageRecord record) {
        if (!properties.isMeteringEnabled()) {
            return;
        }
        try {
            if (record.getTraceId() != null && record.getAttemptNo() != null
                    && repository.existsByTraceIdAndAttemptNo(record.getTraceId(), record.getAttemptNo())) {
                log.debug("用量记录已存在，按幂等跳过：trace={}, attempt={}",
                        record.getTraceId(), record.getAttemptNo());
                return;
            }
            repository.save(record);
        } catch (DataIntegrityViolationException e) {
            // 并发下两个线程同时通过上面的检查时，唯一键会挡住第二条：这是幂等生效，不是故障
            log.warn("用量记录重复（唯一键冲突，按幂等忽略）：trace={}, attempt={}",
                    record.getTraceId(), record.getAttemptNo());
        } catch (Exception e) {
            log.error("写入用量记录失败（不影响本次回答）：model={}, scene={}",
                    record.getModelId(), record.getScene(), e);
        }
    }
}
