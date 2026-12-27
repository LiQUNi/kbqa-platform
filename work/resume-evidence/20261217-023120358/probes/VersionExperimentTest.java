package com.kbqa.experiment;

import com.kbqa.kb.*;
import com.kbqa.kb.entity.*;
import com.kbqa.kb.repository.ChunkRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static com.kbqa.experiment.ProbeContext.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringJUnitConfig(ProbeContext.class)
@TestPropertySource(properties = {"spring.datasource.url=jdbc:h2:mem:version_probe;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"})
class VersionExperimentTest {
    @Autowired KnowledgeBaseService kb;
    @Autowired KbQaService qa;
    @Autowired ChunkRepository chunks;
    @Autowired Index index;
    @Autowired Capture capture;

    record Question(String id, String text, String v1, String v2) {
        String evidence(int version) { return version == 1 ? v1 : v2; }
    }

    List<Question> questions() throws Exception {
        List<Question> questions = new ArrayList<>();
        for (String line : Files.readAllLines(ROOT.resolve("input/version-questions.csv"))) {
            if (line.isBlank()) continue;
            String[] fields = line.split(",", -1);
            if (!"id".equals(fields[0])) questions.add(new Question(fields[0], fields[1], fields[2], fields[3]));
        }
        return questions;
    }

    Document upload(String space, int number) throws Exception {
        return kb.uploadDocument(space, new MockMultipartFile("file", "release-manual.md", "text/markdown",
                Files.readAllBytes(ROOT.resolve("input/release-v" + number + ".md"))));
    }

    @Test void lifecycle() throws Exception {
        List<Question> questions = questions();
        assertEquals(12, questions.size());
        for (int version : List.of(1, 2)) {
            String source = Files.readString(ROOT.resolve("input/release-v" + version + ".md"));
            for (Question question : questions) assertTrue(source.contains(question.evidence(version)));
        }

        for (int run = 1; run <= 3; run++) {
            index.reset();
            String space = kb.createSpace("version-normal-" + run, "", "private", null).getId();
            long start = System.nanoTime();
            String doc = upload(space, 1).getId();
            String v1 = kb.getActiveVersion(doc).getId();
            poll(run, "publish", start, space, doc, questions.getFirst());
            batch(run, "normal", "publish", space, doc, questions);

            start = System.nanoTime();
            String updated = upload(space, 2).getId();
            String v2 = kb.getActiveVersion(doc).getId();
            log("version-identities", row("run", run, "beforeDoc", doc, "afterDoc", updated,
                    "v1", v1, "v2", v2, "sameDoc", doc.equals(updated), "distinctVersion", !v1.equals(v2)));
            assertEquals(doc, updated);
            assertNotEquals(v1, v2);
            poll(run, "update", start, space, doc, questions.getFirst());
            batch(run, "normal", "update", space, doc, questions);

            start = System.nanoTime();
            kb.rollbackToVersion(doc, 1);
            assertEquals(v1, kb.getActiveVersion(doc).getId());
            poll(run, "rollback", start, space, doc, questions.getFirst());
            batch(run, "normal", "rollback", space, doc, questions);
        }

        for (String fault : List.of("delete", "write", "search")) {
            index.reset();
            String space = kb.createSpace("version-" + fault, "", "private", null).getId();
            String doc = upload(space, 1).getId();
            index.fault = fault;
            upload(space, 2);
            batch(1, fault, "update", space, doc, questions);
        }
    }

    void batch(int run, String scenario, String stage, String space, String doc, List<Question> items)
            throws Exception {
        for (Question q : items) {
            long started = System.nanoTime();
            String at = java.time.Instant.now().toString();
            String conversation = UUID.randomUUID().toString();
            capture.last = null;
            String error = null;
            DocumentVersion active = kb.getActiveVersion(doc);
            List<Map<String, Object>> candidates = new ArrayList<>();
            List<String> sent = new ArrayList<>();
            boolean stale = false;
            boolean hit = false;
            try {
                var result = qa.ask(space, q.text(), conversation, "version-probe");
                for (Citation citation : result.citations()) {
                    Chunk chunk = chunks.findById(citation.getChunkId()).orElseThrow();
                    if (doc.equals(citation.getDocumentId())) {
                        boolean current = active.getId().equals(citation.getVersionId());
                        stale |= !current;
                        hit |= current && chunk.getContent().contains(q.evidence(active.getVersionNo()));
                    }
                    int rank = candidates.size() + 1;
                    boolean inPrompt = capture.last != null &&
                            capture.last.userPrompt().contains("[" + rank + "] " + chunk.getContent());
                    if (inPrompt) sent.add(chunk.getId());
                    candidates.add(row("rank", rank, "documentId", citation.getDocumentId(),
                            "versionId", citation.getVersionId(), "chunkId", chunk.getId(),
                            "sha256", hash(chunk.getContent()), "content", chunk.getContent(), "seenInPrompt", inPrompt));
                }
            } catch (Exception failure) {
                error = failure.toString();
            }
            log("version-queries", row("run", run, "scenario", scenario, "stage", stage, "questionId", q.id(),
                    "query", q.text(), "atUtc", at, "latencyMs", millis(started), "spaceId", space,
                    "activeVersion", active.getId(), "activeNo", active.getVersionNo(), "documentId", doc,
                    "conversationId", conversation, "source", index.source, "stale", stale, "evidenceHit", hit,
                    "empty", error == null && candidates.isEmpty(), "error", error,
                    "candidates", candidates, "sentChunkIds", sent,
                    "capturedPrompt", capture.last == null ? null : capture.last.userPrompt()));
        }
    }

    void poll(int run, String stage, long start, String space, String doc, Question q) throws Exception {
        DocumentVersion active = kb.getActiveVersion(doc);
        long deadline = System.nanoTime() + 1_000_000_000L;
        int attempt = 0;
        while (true) {
            attempt++;
            var found = kb.searchChunks(space, q.text(), 5);
            boolean matches = !found.isEmpty()
                    && found.stream().allMatch(c -> c.getDocumentId().equals(doc) && c.getVersionId().equals(active.getId()))
                    && found.stream().anyMatch(c -> c.getContent().contains(q.evidence(active.getVersionNo())));
            boolean timeout = !matches && System.nanoTime() >= deadline;
            log("version-switch", row("run", run, "stage", stage, "attempt", attempt,
                    "intervalMs", 25, "pollBudgetMs", 1000, "msFromAction", millis(start),
                    "matched", matches, "timeout", timeout, "source", index.source, "activeVersion", active.getId(),
                    "versions", found.stream().map(Chunk::getVersionId).toList()));
            if (matches || timeout) return;
            Thread.sleep(25);
        }
    }

    static double millis(long start) { return (System.nanoTime() - start) / 1_000_000.0; }

    static String hash(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}

