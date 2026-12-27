package com.kbqa.kb;

import com.kbqa.config.VectorStoreConfig;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.Document;
import com.kbqa.kb.entity.DocumentVersion;
import com.kbqa.kb.repository.ChunkRepository;
import com.kbqa.kb.retrieval.ChunkingStrategy;
import com.kbqa.kb.retrieval.PageSpan;
import com.kbqa.kb.retrieval.StructuralChunker;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S3-AC-01 的补缺口：真实多页 PDF 的端到端分页。
 *
 * <p>用 PDFBox 生成三页合成 PDF（不含真实客户资料），经与生产相同的
 * {@link org.springframework.ai.reader.pdf.PagePdfDocumentReader} 抽取 → 结构化切分 → 入库，
 * 再逐块核对：内容逐字等于抽取文本的 [charStart, charEnd)、contentHash 正确、页码等于
 * “区间与页重叠最多者”（冻结规则，不编造）。页信息缺失时必须是 null，本用例三页都有文本，因此不得为 null。
 */
@DataJpaTest(properties = {"agent.kb.chunking=structural"})
@Import({KnowledgeBaseService.class, VersionIndexStore.class, IndexJobService.class,
        VersionIntentCreator.class, VersionActivationService.class, IndexReconciler.class,
        KnowledgeScopeService.class, ChunkEligibility.class,
        com.kbqa.kb.retrieval.Bm25Retriever.class, com.kbqa.kb.retrieval.LocalLexicalReranker.class,
        S3PdfPaginationTest.InMemoryVectorStoreConfig.class})
class S3PdfPaginationTest {

    @TestConfiguration
    static class InMemoryVectorStoreConfig {

        @Bean
        VectorStore vectorStore() {
            return new VectorStoreConfig.InMemoryVectorStore();
        }

        @Bean
        ChunkingStrategy structuralChunkingStrategy() {
            return new StructuralChunker();
        }
    }

    @Autowired private KnowledgeBaseService kbService;
    @Autowired private ChunkRepository chunkRepo;

    @Test
    void multiPagePdfChunksKeepPageAndOriginalSpanMapping() throws Exception {
        byte[] pdf = syntheticPdf();
        Recorded recorded = extract(pdf);
        assertThat(recorded.pageSpans()).hasSize(3);
        // PDFBox 抽取会保留版式空白（"PAGE    ONE"），对齐时按归一化空白比较
        String normalized = recorded.text().replaceAll("\\s+", " ");
        assertThat(normalized).contains("PAGE ONE", "PAGE TWO", "PAGE THREE");

        String spaceId = kbService.createSpace("s3-pdf-" + java.util.UUID.randomUUID(), "synthetic pdf", "private", null).getId();
        Document document = kbService.uploadDocument(spaceId, new MockMultipartFile(
                "file", "synthetic-policy.pdf", "application/pdf", pdf));
        DocumentVersion version = kbService.getActiveVersion(document.getId());
        List<Chunk> chunks = chunkRepo.findByVersionId(version.getId());

        assertThat(chunks).isNotEmpty();
        Set<Integer> pages = new LinkedHashSet<>();
        int previousStart = -1;
        for (Chunk chunk : chunks) {
            assertThat(chunk.getCharStart()).as("chunk %d charStart", chunk.getChunkIndex()).isNotNull();
            assertThat(chunk.getCharEnd()).isNotNull();
            assertThat(chunk.getCharStart()).isGreaterThanOrEqualTo(previousStart);
            previousStart = chunk.getCharStart();
            assertThat(chunk.getContent()).isEqualTo(
                    recorded.text().substring(chunk.getCharStart(), chunk.getCharEnd()));
            assertThat(chunk.getContentHash()).isEqualTo(sha256Hex(chunk.getContent()));
            assertThat(chunk.getPageNumber()).as("有页信息时不得为 null").isNotNull();
            assertThat(chunk.getPageNumber()).isEqualTo(expectedPage(recorded.pageSpans(),
                    chunk.getCharStart(), chunk.getCharEnd()));
            pages.add(chunk.getPageNumber());
        }
        // 三页正文都要被覆盖到，页码不能只落在第一页
        assertThat(pages).containsExactlyInAnyOrder(1, 2, 3);

        // 每页的页首标记必须出现在页码正确的 chunk 里（可定位到具体页）
        for (String marker : List.of("PAGE ONE", "PAGE TWO", "PAGE THREE")) {
            int pageNumber = marker.endsWith("ONE") ? 1 : marker.endsWith("TWO") ? 2 : 3;
            assertThat(chunks.stream().anyMatch(chunk -> normalized(chunk.getContent()).contains(marker)
                    && pageNumber == chunk.getPageNumber()))
                    .as("%s 应落在第 %d 页的 chunk", marker, pageNumber)
                    .isTrue();
        }

        // 版本事实与 chunk 计数一致（分页字段不绕过 S2 的索引核对）
        assertThat(version.getChunkCount()).isEqualTo(chunks.size());
        assertThat(chunks).allMatch(Chunk::isEnabled);
    }

    private record Recorded(String text, List<PageSpan> pageSpans) {
    }

    /** 与 {@link KnowledgeBaseService#extract} 相同的抽取与页区间口径，用于独立对照。 */
    private Recorded extract(byte[] pdf) throws Exception {
        List<org.springframework.ai.document.Document> pages =
                new PagePdfDocumentReader(new ByteArrayResource(pdf)).get();
        StringBuilder text = new StringBuilder();
        List<PageSpan> spans = new ArrayList<>();
        int pageNumber = 1;
        for (org.springframework.ai.document.Document page : pages) {
            String pageText = page.getText();
            if (pageText == null || pageText.isBlank()) {
                pageNumber++;
                continue;
            }
            if (!text.isEmpty()) text.append("\n\n");
            int start = text.length();
            text.append(pageText);
            spans.add(new PageSpan(pageNumber, start, text.length()));
            pageNumber++;
        }
        return new Recorded(text.toString(), spans);
    }

    /** 冻结规则：取与 [start, end) 重叠最多的页；无重叠返回 null。 */
    private Integer expectedPage(List<PageSpan> pages, int start, int end) {
        Integer bestPage = null;
        int bestOverlap = 0;
        for (PageSpan page : pages) {
            int overlap = Math.min(end, page.charEnd()) - Math.max(start, page.charStart());
            if (overlap > bestOverlap) {
                bestOverlap = overlap;
                bestPage = page.pageNumber();
            }
        }
        return bestPage;
    }

    /** 三页合成 PDF：每页 12 行 ASCII 文本，页首带唯一标记。 */
    private byte[] syntheticPdf() throws Exception {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int page = 1; page <= 3; page++) {
                PDPage pdfPage = new PDPage();
                document.addPage(pdfPage);
                try (PDPageContentStream stream = new PDPageContentStream(document, pdfPage)) {
                    stream.beginText();
                    stream.setFont(font, 10);
                    stream.newLineAtOffset(50, 760);
                    stream.setLeading(14);
                    String[] markers = {"ONE", "TWO", "THREE"};
                    stream.showText("PAGE " + markers[page - 1] + " SYNTHETIC POLICY SECTION");
                    stream.newLine();
                    for (int line = 1; line <= 12; line++) {
                        stream.showText("Synthetic policy line " + page + "-" + line
                                + ": refund change baggage invoice rules and conditions apply.");
                        stream.newLine();
                    }
                    stream.endText();
                }
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private static String sha256Hex(String value) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static String normalized(String value) {
        return value == null ? "" : value.replaceAll("\\s+", " ");
    }
}
