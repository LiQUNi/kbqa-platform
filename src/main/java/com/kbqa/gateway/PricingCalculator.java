package com.kbqa.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 成本计算：单价单位统一为「微元 / 百万 token」，全程整数运算。
 *
 * <p>为什么不用 double：单条记录看起来没问题，但按天聚合几千条之后，
 * 浮点累加误差会让总额和逐条相加对不上，对账就废了。
 */
@Component
public class PricingCalculator {

    private static final Logger log = LoggerFactory.getLogger(PricingCalculator.class);
    private static final long TOKENS_PER_UNIT = 1_000_000L;

    private final GatewayProperties properties;
    private final Set<String> warnedModels = ConcurrentHashMap.newKeySet();

    public PricingCalculator(GatewayProperties properties) {
        this.properties = properties;
    }

    /** 单价快照。未配置单价的模型返回 known=false，不再用 0 冒充"已知成本"。 */
    public UnitPrice priceOf(String modelId) {
        GatewayProperties.Price price = properties.getPricing().getModels().get(modelId);
        if (price == null) {
            if (modelId != null && warnedModels.add(modelId)) {
                log.warn("模型 {} 没有配置单价：成本将记为 unknown（不写 0）。"
                        + "请在 agent.gateway.pricing.models 里补上。", modelId);
            }
            return new UnitPrice(0L, 0L, false);
        }
        return new UnitPrice(price.getPromptPerMillion(), price.getCompletionPerMillion(), true);
    }

    public long costMicros(String modelId, int promptTokens, int completionTokens) {
        return costMicros(priceOf(modelId), promptTokens, completionTokens);
    }

    public long costMicros(UnitPrice price, int promptTokens, int completionTokens) {
        long promptCost = promptTokens * price.promptPerMillion() / TOKENS_PER_UNIT;
        long completionCost = completionTokens * price.completionPerMillion() / TOKENS_PER_UNIT;
        return promptCost + completionCost;
    }

    /** 成本估计：金额 + 是否已知单价。未知单价必须由调用方标记 cost_unknown，而不是写 0。 */
    public CostEstimate estimate(String modelId, int promptTokens, int completionTokens) {
        UnitPrice price = priceOf(modelId);
        return new CostEstimate(costMicros(price, promptTokens, completionTokens), price.known());
    }

    public record UnitPrice(long promptPerMillion, long completionPerMillion, boolean known) {
    }

    public record CostEstimate(long micros, boolean known) {
    }
}
