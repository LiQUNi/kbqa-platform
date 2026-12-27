package com.kbqa.gateway;

import com.kbqa.gateway.entity.LlmUsageRecord;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 用量对账：把"实际/估算/未知"与"主模型/备用/缓存/降级"分开汇总。
 *
 * <p>为什么必须分开：把估算 token 当账单、把未知单价当 0 元，都会让成本看板变成"看起来很美"的假数字。
 * 这里只做算术，不改写任何记录；重复记录由 {@link UsageRecorder} 的幂等键挡在入库前。
 */
public class UsageReconciliationService {

    public Summary summarize(List<LlmUsageRecord> records) {
        Map<String, Long> costByRoute = new TreeMap<>();
        Map<String, Integer> tokensByRoute = new TreeMap<>();
        Map<String, Integer> countByOutcome = new TreeMap<>();
        Map<String, Integer> tokensBySource = new TreeMap<>();
        long costKnown = 0L;
        int unknownCost = 0;
        int success = 0;
        int totalTokens = 0;

        for (LlmUsageRecord record : records) {
            String route = record.getRouteType() == null ? "UNKNOWN" : record.getRouteType();
            String outcome = record.getOutcome() == null ? "UNKNOWN" : record.getOutcome();
            String source = record.getUsageSource() == null ? "UNKNOWN" : record.getUsageSource();
            costByRoute.merge(route, record.getCostMicros(), Long::sum);
            tokensByRoute.merge(route, record.getTotalTokens(), Integer::sum);
            countByOutcome.merge(outcome, 1, Integer::sum);
            tokensBySource.merge(source, record.getTotalTokens(), Integer::sum);
            totalTokens += record.getTotalTokens();
            if (Boolean.TRUE.equals(record.getCostUnknown())) {
                unknownCost++;
            } else {
                costKnown += record.getCostMicros();
            }
            if ("SUCCESS".equals(outcome)) {
                success++;
            }
        }
        return new Summary("CNY", records.size(), success, totalTokens, costKnown, unknownCost,
                costByRoute, tokensByRoute, countByOutcome, tokensBySource);
    }

    public record Summary(String currency,
                          int records,
                          int successRecords,
                          long totalTokens,
                          long costMicrosKnown,
                          int unknownCostRecords,
                          Map<String, Long> costMicrosByRoute,
                          Map<String, Integer> tokensByRoute,
                          Map<String, Integer> countByOutcome,
                          Map<String, Integer> tokensByUsageSource) {
    }
}
