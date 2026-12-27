package com.kbqa.kb;

import com.kbqa.config.VectorStoreConfig;
import com.kbqa.kb.entity.Chunk;
import io.qdrant.client.ConditionFactory;
import io.qdrant.client.PointIdFactory;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Points;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * 版本级向量索引读写与核对。
 *
 * <p>“索引成功”不能等于“add() 没抛异常”：Qdrant 可能只写入一部分、也可能丢确认。这里把
 * <b>DB 的 chunk ID 集合</b>与<b>索引里该版本的 ID 集合</b>逐项比对，只有完全一致才算就绪（D-03）。
 *
 * <p>可枚举的后端只有两种：内存实现（本项目自己的 {@code InMemoryVectorStore}）与 Qdrant
 * （count + retrieve）。其它实现（例如单元测试里的 mock）无法枚举，只能返回 ack-only 结论，
 * 不会被当成“已核对通过”。
 */
@Component
public class VersionIndexStore {

    private static final Logger log = LoggerFactory.getLogger(VersionIndexStore.class);

    public static final String RESULT_STRICT_OK = "STRICT_OK";
    public static final String RESULT_STRICT_FAIL = "STRICT_FAIL";
    public static final String RESULT_ACK_ONLY = "ACK_ONLY";

    private final VectorStore vectorStore;
    private final ObjectProvider<QdrantClient> qdrantClient;
    private final String collectionName;
    private final String probe;

    public VersionIndexStore(VectorStore vectorStore,
                             ObjectProvider<QdrantClient> qdrantClient,
                             @Value("${spring.ai.vectorstore.qdrant.collection-name:kb_chunks}") String collectionName,
                             @Value("${agent.kb.index-probe:auto}") String probe) {
        this.vectorStore = vectorStore;
        this.qdrantClient = qdrantClient;
        this.collectionName = collectionName;
        this.probe = probe;
    }

    /** 幂等写入：point id 就是 chunk id，重复写入是覆盖，不会膨胀。 */
    public void write(List<Chunk> chunks) {
        if (chunks.isEmpty()) return;
        List<org.springframework.ai.document.Document> documents = new ArrayList<>();
        for (Chunk c : chunks) {
            Map<String, Object> meta = new HashMap<>();
            meta.put("space_id", c.getSpaceId());
            meta.put("document_id", c.getDocumentId());
            meta.put("version_id", c.getVersionId());
            meta.put("chunk_id", c.getId());
            meta.put("chunk_index", c.getChunkIndex());
            if (c.getHeading() != null) meta.put("heading", c.getHeading());
            // S3：索引载荷也带定位信息，引用/重排可追溯；历史 chunk 为 null 时不写入
            if (c.getCharStart() != null) meta.put("char_start", c.getCharStart());
            if (c.getCharEnd() != null) meta.put("char_end", c.getCharEnd());
            if (c.getContentHash() != null) meta.put("content_hash", c.getContentHash());
            if (c.getPageNumber() != null) meta.put("page_number", c.getPageNumber());
            documents.add(new org.springframework.ai.document.Document(c.getId(), c.getContent(), meta));
        }
        try {
            vectorStore.add(documents);
        } catch (Exception e) {
            log.warn("版本 {} 索引写入失败：{}", chunks.get(0).getVersionId(), e.getClass().getSimpleName());
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "索引写入失败，版本未切换");
        }
    }

    /** 索引里该版本实际存在的 chunk id 集合；后端不可枚举时返回 empty。 */
    public Optional<Set<String>> idsOf(String versionId) {
        if ("memory".equals(probe) && vectorStore instanceof VectorStoreConfig.InMemoryVectorStore memory) {
            return Optional.of(memoryIds(memory, versionId));
        }
        if (vectorStore instanceof VectorStoreConfig.InMemoryVectorStore memory) {
            return Optional.of(memoryIds(memory, versionId));
        }
        QdrantClient client = qdrantClient.getIfAvailable();
        if (client != null && ("qdrant".equals(probe) || vectorStore.getClass().getSimpleName().contains("Qdrant"))) {
            return Optional.of(qdrantIds(client, versionId));
        }
        return Optional.empty();
    }

    private Set<String> memoryIds(VectorStoreConfig.InMemoryVectorStore memory, String versionId) {
        Set<String> ids = new HashSet<>();
        for (org.springframework.ai.document.Document document : memory.snapshot()) {
            Object metaVersion = document.getMetadata().get("version_id");
            if (versionId.equals(String.valueOf(metaVersion))) {
                Object chunkId = document.getMetadata().get("chunk_id");
                if (chunkId != null) ids.add(String.valueOf(chunkId));
            }
        }
        return ids;
    }

    /** 索引里属于该空间的全部 chunk id（用于发现“不属于任何 DB chunk”的孤儿投影）。 */
    public Optional<Set<String>> idsOfSpace(String spaceId) {
        if (vectorStore instanceof VectorStoreConfig.InMemoryVectorStore memory) {
            Set<String> ids = new HashSet<>();
            for (org.springframework.ai.document.Document document : memory.snapshot()) {
                if (spaceId.equals(String.valueOf(document.getMetadata().get("space_id")))
                        && document.getMetadata().get("chunk_id") != null) {
                    ids.add(String.valueOf(document.getMetadata().get("chunk_id")));
                }
            }
            return Optional.of(ids);
        }
        QdrantClient client = qdrantClient.getIfAvailable();
        if (client == null) return Optional.empty();
        if (!"qdrant".equals(probe) && !vectorStore.getClass().getSimpleName().contains("Qdrant")) return Optional.empty();
        try {
            List<Points.RetrievedPoint> points = client.scrollAsync(Points.ScrollPoints.newBuilder()
                            .setCollectionName(collectionName)
                            .setFilter(Points.Filter.newBuilder()
                                    .addMust(ConditionFactory.matchKeyword("space_id", spaceId)).build())
                            .setLimit(100000)
                            .build())
                    .get(30, TimeUnit.SECONDS)
                    .getResultList();
            Set<String> ids = new HashSet<>();
            for (Points.RetrievedPoint point : points) {
                io.qdrant.client.grpc.JsonWithInt.Value chunkId = point.getPayloadMap().get("chunk_id");
                if (chunkId != null && !chunkId.getStringValue().isBlank()) {
                    ids.add(chunkId.getStringValue());
                }
            }
            return Optional.of(ids);
        } catch (Exception e) {
            log.warn("读取空间 {} 的索引 ID 失败：{}", spaceId, e.toString());
            return Optional.empty();
        }
    }

    private Set<String> qdrantIds(QdrantClient client, String versionId) {
        try {
            List<Points.PointId> pointIds = client.scrollAsync(Points.ScrollPoints.newBuilder()
                            .setCollectionName(collectionName)
                            .setFilter(Points.Filter.newBuilder()
                                    .addMust(ConditionFactory.matchKeyword("version_id", versionId)).build())
                            .setLimit(100000)
                            .build())
                    .get(30, TimeUnit.SECONDS)
                    .getResultList().stream()
                    .map(Points.RetrievedPoint::getId)
                    .toList();
            Set<String> ids = new HashSet<>();
            for (Points.PointId id : pointIds) {
                ids.add(id.getUuid());
            }
            return ids;
        } catch (Exception e) {
            log.warn("读取版本 {} 的索引 ID 失败：{}", versionId, e.toString());
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "索引核对失败");
        }
    }

    /** 与 DB 期望集合逐项比对；返回核对结论供版本状态使用。 */
    public Verification verify(String versionId, Collection<Chunk> expectedChunks) {
        Set<String> expected = new LinkedHashSet<>();
        for (Chunk c : expectedChunks) expected.add(c.getId());
        Optional<Set<String>> actual = idsOf(versionId);
        if (actual.isEmpty()) {
            return new Verification(RESULT_ACK_ONLY, expected.size(), -1, Set.of(), Set.of());
        }
        Set<String> missing = new LinkedHashSet<>(expected);
        missing.removeAll(actual.get());
        Set<String> extra = new LinkedHashSet<>(actual.get());
        extra.removeAll(expected);
        String result = missing.isEmpty() && extra.isEmpty() ? RESULT_STRICT_OK : RESULT_STRICT_FAIL;
        return new Verification(result, expected.size(), actual.get().size(), missing, extra);
    }

    public void deleteVersion(String versionId) {
        try {
            Filter.Expression expression = new Filter.Expression(
                    Filter.ExpressionType.EQ, new Filter.Key("version_id"), new Filter.Value(versionId));
            vectorStore.delete(expression);
        } catch (Exception e) {
            log.warn("旧版本 {} 向量清理失败；DB 活动版本仍是权威", versionId);
        }
    }

    public void deleteIds(Collection<String> ids) {
        if (ids.isEmpty()) return;
        try {
            // 一律按 payload 的 chunk_id 删除：外部写入的孤儿条目其 point id 未必等于 chunk_id，
            // 直接 delete(point ids) 会因为非法 UUID 失败，而 filter 删除对两种来源都成立。
            for (String id : ids) {
                vectorStore.delete(new Filter.Expression(Filter.ExpressionType.EQ,
                        new Filter.Key("chunk_id"), new Filter.Value(id)));
            }
        } catch (Exception e) {
            log.warn("按 ID 删除向量失败（{} 条）：{}", ids.size(), e.getClass().getSimpleName());
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "向量删除失败");
        }
    }

    /** Qdrant 的精确 count（用于发现重复投影）；后端不支持时返回 -1。 */
    public long rawCount(String versionId) {
        QdrantClient client = qdrantClient.getIfAvailable();
        if (client == null) return -1;
        if (!"qdrant".equals(probe) && !vectorStore.getClass().getSimpleName().contains("Qdrant")) return -1;
        try {
            return client.countAsync(collectionName, Points.Filter.newBuilder()
                    .addMust(ConditionFactory.matchKeyword("version_id", versionId)).build(), true)
                    .get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            return -1;
        }
    }

    public Optional<QdrantClient> qdrant() {
        return Optional.ofNullable(qdrantClient.getIfAvailable());
    }

    public String collectionName() {
        return collectionName;
    }

    public record Verification(String result, int expectedCount, int actualCount,
                               Set<String> missing, Set<String> extra) {
        public boolean strictOk() {
            return RESULT_STRICT_OK.equals(result);
        }
    }

    static Points.PointId pointId(String uuid) {
        return PointIdFactory.id(UUID.fromString(uuid));
    }
}
