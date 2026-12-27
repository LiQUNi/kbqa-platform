package com.kbqa.kb;

import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.Document;
import com.kbqa.kb.entity.DocumentVersion;
import com.kbqa.kb.entity.IndexJob;
import com.kbqa.kb.repository.ChunkRepository;
import com.kbqa.kb.repository.DocumentRepository;
import com.kbqa.kb.repository.DocumentVersionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 崩溃恢复：启动时续跑非终态索引任务。
 *
 * <p>续跑受两道约束：① 目标版本必须仍是最新版本（否则说明已被更新的上传取代）；② 激活仍走 CAS，
 * 已激活的版本按幂等返回，不会重复激活或覆盖更新的 generation。
 */
@Component
@Order(2)
public class IndexRecoveryRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(IndexRecoveryRunner.class);
    static final int MAX_ATTEMPTS = 3;

    private final IndexJobService jobs;
    private final DocumentRepository docRepo;
    private final DocumentVersionRepository versionRepo;
    private final ChunkRepository chunkRepo;
    private final VersionIndexStore indexStore;
    private final VersionIntentCreator intentCreator;
    private final VersionActivationService activation;
    private final boolean enabled;

    public IndexRecoveryRunner(IndexJobService jobs,
                               DocumentRepository docRepo,
                               DocumentVersionRepository versionRepo,
                               ChunkRepository chunkRepo,
                               VersionIndexStore indexStore,
                               VersionIntentCreator intentCreator,
                               VersionActivationService activation,
                               @Value("${agent.kb.recovery-enabled:true}") boolean enabled) {
        this.jobs = jobs;
        this.docRepo = docRepo;
        this.versionRepo = versionRepo;
        this.chunkRepo = chunkRepo;
        this.indexStore = indexStore;
        this.intentCreator = intentCreator;
        this.activation = activation;
        this.enabled = enabled;
    }

    public record RecoveryReport(List<Map<String, Object>> resumed, List<Map<String, Object>> failed) {
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) return;
        RecoveryReport report = recover();
        report.resumed().forEach(row -> log.info("索引任务续跑成功：{}", row));
        report.failed().forEach(row -> log.warn("索引任务未能续跑：{}", row));
    }

    public RecoveryReport recover() {
        List<Map<String, Object>> resumed = new ArrayList<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        for (IndexJob job : jobs.nonTerminalJobs()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("jobId", job.getId());
            row.put("versionId", job.getVersionId());
            if (job.getAttempts() > MAX_ATTEMPTS) {
                jobs.markFailed(job.getId(), "MAX_ATTEMPTS_EXCEEDED");
                row.put("reason", "MAX_ATTEMPTS_EXCEEDED");
                failed.add(row);
                continue;
            }
            DocumentVersion version = job.getVersionId() == null ? null
                    : versionRepo.findById(job.getVersionId()).orElse(null);
            if (version == null) {
                jobs.markFailed(job.getId(), "INTERRUPTED_BEFORE_INTENT_COMMIT");
                row.put("reason", "INTERRUPTED_BEFORE_INTENT_COMMIT");
                failed.add(row);
                continue;
            }
            List<Chunk> chunks = chunkRepo.findByVersionId(version.getId());
            if (chunks.isEmpty()) {
                intentCreator.markFailed(version.getDocumentId(), version.getId(), "INTERRUPTED_NO_CHUNKS");
                jobs.markFailed(job.getId(), "INTERRUPTED_NO_CHUNKS");
                row.put("reason", "INTERRUPTED_NO_CHUNKS");
                failed.add(row);
                continue;
            }
            try {
                VersionIndexStore.Verification verification = indexStore.verify(version.getId(), chunks);
                if (!verification.strictOk() && !VersionIndexStore.RESULT_ACK_ONLY.equals(verification.result())) {
                    jobs.markAttempt(job.getId());
                    Set<String> missingIds = verification.missing();
                    List<Chunk> missing = chunks.stream().filter(c -> missingIds.contains(c.getId())).toList();
                    if (!missing.isEmpty()) indexStore.write(missing);
                    verification = indexStore.verify(version.getId(), chunks);
                }
                if (VersionIndexStore.RESULT_STRICT_FAIL.equals(verification.result())) {
                    intentCreator.markFailed(version.getDocumentId(), version.getId(), "RECOVERY_VERIFY_FAILED");
                    jobs.markFailed(job.getId(), "RECOVERY_VERIFY_FAILED");
                    row.put("reason", "RECOVERY_VERIFY_FAILED");
                    failed.add(row);
                    continue;
                }
                intentCreator.markIndexed(version.getId());
                List<DocumentVersion> all = versionRepo.findByDocumentIdOrderByVersionNoDesc(version.getDocumentId());
                if (all.isEmpty() || !all.get(0).getId().equals(version.getId())) {
                    intentCreator.markFailed(version.getDocumentId(), version.getId(), "SUPERSEDED_NOT_NEWEST");
                    jobs.markFailed(job.getId(), "SUPERSEDED_NOT_NEWEST");
                    row.put("reason", "SUPERSEDED_NOT_NEWEST");
                    failed.add(row);
                    continue;
                }
                long expected = docRepo.findById(version.getDocumentId())
                        .map(Document::getActiveGeneration).orElse(0L);
                activation.activate(version.getDocumentId(), version.getId(), expected, null);
                jobs.markSucceeded(job.getId());
                row.put("reason", "RESUMED_AND_ACTIVATED");
                resumed.add(row);
            } catch (Exception e) {
                jobs.markFailed(job.getId(), "RECOVERY_FAILED:" + e.getClass().getSimpleName());
                row.put("reason", "RECOVERY_FAILED:" + e.getClass().getSimpleName());
                failed.add(row);
            }
        }
        return new RecoveryReport(resumed, failed);
    }
}
