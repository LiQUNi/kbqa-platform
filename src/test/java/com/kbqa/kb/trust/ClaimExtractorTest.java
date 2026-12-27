package com.kbqa.kb.trust;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ClaimExtractorTest {

    private final ClaimExtractor extractor = new ClaimExtractor();

    @Test
    void extractsNumbersWithUnitsAndConditions() {
        List<ClaimExtractor.ExtractedClaim> claims = extractor.extract(
                "出发前 72 小时及以上提出退改，免收平台服务费。出发前 48 小时至不足 72 小时收取 10% 的平台服务费。");

        assertThat(claims).hasSize(2);
        assertThat(claims.get(0).numbers()).contains("72小时");
        assertThat(claims.get(1).numbers()).contains("48小时", "72小时", "10%");
    }

    @Test
    void extractsClockTimeTokens() {
        List<ClaimExtractor.ExtractedClaim> claims = extractor.extract("变更冻结期从每周五 18:00 开始，20:00 后不再接受提交。");
        assertThat(claims).hasSize(1);
        assertThat(claims.get(0).numbers()).contains("18:00", "20:00");
    }

    @Test
    void skipsRefusalAndFailureText() {
        assertThat(extractor.extract("抱歉，当前知识空间中没有找到相关内容。")).isEmpty();
        assertThat(extractor.extract("回答生成失败，请稍后重试。")).isEmpty();
        assertThat(extractor.extract("AI 返回了空回复，请重试。")).isEmpty();
    }

    @Test
    void skipsPureNarrativeWithoutNumbersOrConditions() {
        assertThat(extractor.extract("退改政策以订单页和签署合同为准。")).isEmpty();
    }

    @Test
    void keepsConclusionSentencesEvenWithoutNumbers() {
        List<ClaimExtractor.ExtractedClaim> claims = extractor.extract("另行赔付全部住宿费。");
        assertThat(claims).hasSize(1);
        assertThat(claims.get(0).numbers()).isEmpty();
    }

    @Test
    void detectsAbsoluteAndTieredMarkers() {
        assertThat(ClaimExtractor.hasAbsoluteMarker("任何情况下退改都免收平台服务费")).isTrue();
        assertThat(ClaimExtractor.hasTieredMarker("出发前 48 小时至不足 72 小时")).isTrue();
        assertThat(ClaimExtractor.hasTieredMarker("金卡及以上会员可优先升级")).isTrue();
        assertThat(ClaimExtractor.hasAbsoluteMarker("出发前 72 小时以上退改免服务费")).isFalse();
    }

    @Test
    void normalizesWhitespaceAndFullWidthSymbols() {
        assertThat(ClaimExtractor.normalize("出发前 72 小时　收取 10％")).isEqualTo("出发前72小时收取10%");
        Set<String> numbers = ClaimExtractor.numbersIn("收取 10％ 服务费");
        assertThat(numbers).contains("10%");
    }
}
