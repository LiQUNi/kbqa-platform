package com.kbqa.eval;

import com.kbqa.KbqaPlatformApplication;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.entity.*;
import com.kbqa.kb.repository.DocumentVersionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class S0TransactionalFaultTest {
    @Test void observeOriginalTransactionalFaults()throws Exception {
        try(var ctx=new SpringApplicationBuilder(KbqaPlatformApplication.class).run(
            "--server.address=127.0.0.1","--server.port=0","--spring.config.import=",
            "--spring.datasource.url=jdbc:h2:mem:s0_transactional_fault;DB_CLOSE_DELAY=0",
            "--spring.datasource.driver-class-name=org.h2.Driver","--spring.datasource.username=sa","--spring.datasource.password=",
            "--spring.jpa.hibernate.ddl-auto=create-drop","--spring.ai.openai.api-key=s0-synthetic-key","--spring.ai.openai.base-url=http://127.0.0.1:1",
            "--agent.storage.vector-store=memory","--agent.storage.memory=memory",
            "--spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration",
            "--logging.level.com.kbqa=WARN"
        )){
            var kb=ctx.getBean(KnowledgeBaseService.class);
            var versions=ctx.getBean(DocumentVersionRepository.class);
            KnowledgeSpace space=kb.createSpace("s0-tx-fault","synthetic only","private",null);
            Document doc=kb.uploadDocument(space.getId(),file("合成旧政策"));
            DocumentVersion old=kb.getActiveVersion(doc.getId());
            VectorStore faulty=mock(VectorStore.class);
            doThrow(new IllegalStateException("synthetic add failure")).when(faulty).add(anyList());
            doThrow(new IllegalStateException("synthetic delete failure")).when(faulty).delete(any(org.springframework.ai.vectorstore.filter.Filter.Expression.class));
            Object target=AopTestUtils.getUltimateTargetObject(kb);
            ReflectionTestUtils.setField(target,"vectorStore",faulty);
            kb.uploadDocument(space.getId(),file("合成新政策"));
            DocumentVersion active=kb.getActiveVersion(doc.getId());
            Map<String,Object> metadata=Map.of("space_id",space.getId(),"document_id",doc.getId(),"version_id",old.getId(),"chunk_id","synthetic-stale-id");
            when(faulty.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(new org.springframework.ai.document.Document("合成旧政策",metadata)));
            int stale=kb.searchChunks(space.getId(),"合成旧政策",5).size();
            boolean oldDbActive=versions.findById(old.getId()).orElseThrow().isActive();
            DocumentVersion rolled=kb.rollbackToVersion(doc.getId(),1);
            Map<String,Object> evidence=new LinkedHashMap<>();
            evidence.put("evidenceKind","original Spring-proxied transactional service + real isolated H2/JPA + faulting vector adapter; not MySQL concurrency proof");
            evidence.put("KI-03",Map.of("activeAfterFailedIndex",active.isActive(),"parseStatus",active.getParseStatus(),"invariantPass",!(active.isActive()&&"ready".equals(active.getParseStatus()))));
            evidence.put("KI-04",Map.of("oldDbActiveBeforeRollback",oldDbActive,"staleCandidates",stale,"invariantPass",stale==0));
            evidence.put("KI-05",Map.of("rollbackActiveAfterFailedReindex",rolled.isActive(),"versionNo",rolled.getVersionNo(),"invariantPass",!rolled.isActive()));
            Path out=Path.of(System.getProperty("s0.output"));Files.createDirectories(out);
            Files.writeString(out.resolve("transactional-faults.json"),new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(evidence),StandardCharsets.UTF_8);
        }
    }
    MockMultipartFile file(String text){return new MockMultipartFile("file","s0-tx-policy.txt","text/plain",text.getBytes(StandardCharsets.UTF_8));}
}
