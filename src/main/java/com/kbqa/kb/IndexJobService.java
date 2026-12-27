package com.kbqa.kb;

import com.kbqa.kb.entity.IndexJob;
import com.kbqa.kb.repository.IndexJobRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 索引任务的生命周期（独立事务）。
 *
 * <p>为什么必须 REQUIRES_NEW：任务记录要在“意图事务回滚/进程退出”之后仍然可见，
 * 否则恢复与幂等就无从判断。业务失败时外层的版本/文档改动可以回滚，但 job 的失败记录要留下。
 */
@Service
public class IndexJobService {

    private static final Logger log = LoggerFactory.getLogger(IndexJobService.class);

    private final IndexJobRepository repository;
    private final ObjectProvider<MeterRegistry> meterProvider;

    @Autowired
    public IndexJobService(IndexJobRepository repository, ObjectProvider<MeterRegistry> meterProvider) {
        this.repository = repository;
        this.meterProvider = meterProvider;
    }

    public IndexJobService(IndexJobRepository repository) {
        this(repository, null);
    }

    /** S7-A：索引任务状态计数（仅有限枚举标签 status=created/succeeded/failed/retry）。 */
    private void countIndexJob(String status) {
        if (meterProvider == null) {
            return;
        }
        try {
            MeterRegistry registry = meterProvider.getIfAvailable();
            if (registry != null) {
                registry.counter("kb_index_job_total", "status", status).increment();
            }
        } catch (RuntimeException ignored) {
            // 指标失败不影响索引任务
        }
    }

    public Optional<IndexJob> findByIdempotencyKey(String key) {
        if (key == null || key.isBlank()) return Optional.empty();
        return repository.findByIdempotencyKey(key);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public IndexJob create(String spaceId, String documentId, String inputHash, String idempotencyKey) {
        IndexJob job = new IndexJob(spaceId, documentId, inputHash,
                idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey);
        job.setStatus(IndexJob.RUNNING);
        job.setAttempts(1);
        try {
            IndexJob saved = repository.saveAndFlush(job);
            countIndexJob("created");
            return saved;
        } catch (org.springframework.dao.DataIntegrityViolationException duplicateKey) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "同一幂等键的索引任务已存在");
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void bindVersion(String jobId, String documentId, String versionId) {
        repository.findById(jobId).ifPresent(job -> {
            job.setDocumentId(documentId);
            job.setVersionId(versionId);
            job.setUpdatedAt(Instant.now());
            repository.save(job);
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSucceeded(String jobId) {
        repository.findById(jobId).ifPresent(job -> {
            job.setStatus(IndexJob.SUCCEEDED);
            job.setLastError(null);
            job.setUpdatedAt(Instant.now());
            job.setFinishedAt(Instant.now());
            repository.save(job);
            countIndexJob("succeeded");
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(String jobId, String reason) {
        repository.findById(jobId).ifPresent(job -> {
            job.setStatus(IndexJob.FAILED);
            job.setLastError(truncate(reason));
            job.setUpdatedAt(Instant.now());
            job.setFinishedAt(Instant.now());
            repository.save(job);
            countIndexJob("failed");
            log.warn("索引任务 {} 失败：{}", jobId, job.getLastError());
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAttempt(String jobId) {
        repository.findById(jobId).ifPresent(job -> {
            job.setAttempts(job.getAttempts() + 1);
            job.setUpdatedAt(Instant.now());
            repository.save(job);
            countIndexJob("retry");
        });
    }

    public List<IndexJob> nonTerminalJobs() {
        return repository.findByStatusIn(List.of(IndexJob.PENDING, IndexJob.RUNNING));
    }

    private String truncate(String reason) {
        if (reason == null) return null;
        return reason.length() > 480 ? reason.substring(0, 480) : reason;
    }
}
