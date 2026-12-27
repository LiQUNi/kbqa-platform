package com.kbqa.kb;

import com.kbqa.kb.entity.Document;
import com.kbqa.kb.entity.DocumentVersion;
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
import java.util.List;

/**
 * 迁移回填（S2 结构扩展后的第一步）：把历史状态映射到新枚举，并把“唯一一个活动版本”回填成显式活动指针。
 *
 * <p>原则：历史 {@code ready} 只映射为 {@link VersionStatus#UNVERIFIED}（待核对），不直接当 {@code INDEXED}；
 * 0 个或多个活动版本只记录异常，不猜、不删任何行。
 */
@Component
@Order(1)
public class VersionStateBackfill implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(VersionStateBackfill.class);

    private final DocumentRepository docRepo;
    private final DocumentVersionRepository versionRepo;
    private final boolean enabled;

    public VersionStateBackfill(DocumentRepository docRepo,
                                DocumentVersionRepository versionRepo,
                                @Value("${agent.kb.backfill-enabled:true}") boolean enabled) {
        this.docRepo = docRepo;
        this.versionRepo = versionRepo;
        this.enabled = enabled;
    }

    public record Report(int mappedStatuses, int backfilledPointers, List<String> anomalies) {
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) return;
        Report report = backfill();
        if (report.mappedStatuses() > 0 || report.backfilledPointers() > 0) {
            log.info("版本状态回填完成：status 映射 {} 行，活动指针回填 {} 个文档", report.mappedStatuses(), report.backfilledPointers());
        }
        report.anomalies().forEach(anomaly -> log.warn("回填异常（保留现场，不自动修复）：{}", anomaly));
    }

    public Report backfill() {
        int mapped = 0;
        for (DocumentVersion version : versionRepo.findAll()) {
            String status = version.getParseStatus();
            String mappedStatus = VersionStatus.fromLegacy(status);
            if (!mappedStatus.equals(status)) {
                version.setParseStatus(mappedStatus);
                versionRepo.save(version);
                mapped++;
            }
        }
        int pointers = 0;
        List<String> anomalies = new ArrayList<>();
        for (Document document : docRepo.findAll()) {
            if (document.getActiveVersionId() != null) {
                boolean valid = versionRepo.findById(document.getActiveVersionId())
                        .map(v -> document.getId().equals(v.getDocumentId())
                                && document.getSpaceId().equals(v.getSpaceId()))
                        .orElse(false);
                if (!valid) {
                    anomalies.add("document " + document.getId() + " 的活动指针与版本归属不一致");
                }
                continue;
            }
            List<DocumentVersion> active = versionRepo.findByDocumentIdOrderByVersionNoDesc(document.getId()).stream()
                    .filter(DocumentVersion::isActive).toList();
            if (active.size() == 1) {
                DocumentVersion only = active.get(0);
                if (!document.getSpaceId().equals(only.getSpaceId())) {
                    anomalies.add("document " + document.getId() + " 唯一活动版本的空间归属不一致");
                    continue;
                }
                document.setActiveVersionId(only.getId());
                document.setActiveGeneration(1);
                docRepo.save(document);
                only.setGeneration(1);
                versionRepo.save(only);
                pointers++;
            } else if (active.isEmpty()) {
                anomalies.add("document " + document.getId() + " 没有活动版本（检索按空结果处理）");
            } else {
                anomalies.add("document " + document.getId() + " 存在 " + active.size() + " 个 active 版本（fail-closed，需人工裁定）");
            }
        }
        return new Report(mapped, pointers, anomalies);
    }
}
