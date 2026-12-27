package com.kbqa.gateway;

import java.util.Optional;

/**
 * 语义缓存的抽象。放在网关包里、用接口注入，是因为两个现实原因：
 *
 * <ol>
 *   <li>缓存依赖 {@code EmbeddingModel}，而它只在 {@code VECTOR_STORE_TYPE=qdrant} 时才存在。
 *       默认 {@code memory} 模式下没有这个 Bean，网关必须能在"没有缓存"的情况下正常工作；</li>
 *   <li>缓存只是加速手段：任何异常都必须退化成"未命中"，不能影响正常问答。</li>
 * </ol>
 *
 * <p>S2 起命中条件额外要求 {@code promptKey/promptVersion} 与 {@code cacheScope} 完全一致。
 * {@code cacheScope} 是服务端算出来的知识版本+权限指纹（见 D-06），知识切换/回滚/权限变化后自然 miss。
 */
public interface SemanticCache {

    Optional<CachedAnswer> lookup(String spaceId, String question, String modelId,
                                  String promptKey, Integer promptVersion, String cacheScope);

    void store(String spaceId, String question, String modelId, String answer,
               String promptKey, Integer promptVersion, String cacheScope);

    /** 知识空间内容变更时的主动清理（派生数据，失败可忽略）。 */
    default void evictSpace(String spaceId) {
    }

    /** 兼容旧调用（不带 Prompt/scope）：等价于“不约束这些维度”，仅供历史测试使用。 */
    default Optional<CachedAnswer> lookup(String spaceId, String question, String modelId) {
        return lookup(spaceId, question, modelId, null, null, null);
    }

    default void store(String spaceId, String question, String modelId, String answer,
                       String promptKey, Integer promptVersion) {
        store(spaceId, question, modelId, answer, promptKey, promptVersion, null);
    }

    /** 缓存条目。key 里带空间、Prompt 版本与上下文指纹，避免跨空间串答案、避免旧上下文被复用。 */
    record CachedAnswer(String answer, String modelId, String promptKey, Integer promptVersion) {
    }
}
