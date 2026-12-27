package com.kbqa.kb;

import com.kbqa.gateway.*;
import com.kbqa.kb.entity.*;
import com.kbqa.kb.repository.*;
import com.kbqa.user.JwtUtil;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.SearchRequest;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.ai.embedding.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Synthetic-only regression for the five explicitly authorized S0 repairs. */
@SpringBootTest(properties={
    "spring.config.import=", "spring.ai.openai.api-key=s0-fake", "spring.ai.openai.base-url=http://127.0.0.1:1",
    "agent.storage.vector-store=memory", "agent.storage.memory=memory", "agent.security.api-key=s0-repair-key",
    "agent.security.rate-limit-per-minute=10000", "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S0MinimalRepairTest {
    static QdrantClient realClient;
    static QdrantVectorStore realVectors;
    @BeforeAll static void vectorComponent()throws Exception {
        String port=System.getProperty("s0.qdrant.port");if(port==null)return;
        realClient=new QdrantClient(QdrantGrpcClient.newBuilder("127.0.0.1",Integer.parseInt(port),false).build());
        realVectors=QdrantVectorStore.builder(realClient,new SyntheticEmbedding()).collectionName("s0_repair_chunks").initializeSchema(true).build();realVectors.afterPropertiesSet();
    }
    @AfterAll static void closeVectorComponent(){if(realClient!=null)realClient.close();}
    static class SyntheticEmbedding implements EmbeddingModel {
        float[] vector(String text){float[] v=new float[64];for(char c:text.toCharArray())v[c%64]+=1;return v;}
        public EmbeddingResponse call(EmbeddingRequest r){List<Embedding> all=new ArrayList<>();for(int i=0;i<r.getInstructions().size();i++)all.add(new Embedding(vector(r.getInstructions().get(i)),i));return new EmbeddingResponse(all);}
        public float[] embed(org.springframework.ai.document.Document d){return vector(d.getText());}
        public int dimensions(){return 64;}
    }
    @DynamicPropertySource static void database(DynamicPropertyRegistry props){
        props.add("spring.datasource.url",()->System.getProperty("s0.db.url","jdbc:h2:mem:s0-repair;DB_CLOSE_DELAY=-1"));
        props.add("spring.datasource.driver-class-name",()->System.getProperty("s0.db.driver","org.h2.Driver"));
        props.add("spring.datasource.username",()->System.getProperty("s0.db.user","sa"));
        props.add("spring.datasource.password",()->System.getProperty("s0.db.password",""));
    }
    @Autowired KnowledgeBaseService kb;
    @Autowired KbQaService qa;
    @Autowired PermissionService permissions;
    @Autowired DocumentVersionRepository versions;
    @Autowired ChunkRepository chunks;
    @Autowired KbMessageRepository messages;
    @Autowired JwtUtil jwt;
    @Autowired MockMvc http;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @MockitoBean(name="inMemoryVectorStore") VectorStore vector;
    @MockitoBean ModelGateway gateway;
    String a,b,conversation;
    @AfterAll void databaseFacts()throws Exception {
        String evidence=System.getProperty("s0.evidence");
        if(evidence==null || !System.getProperty("s0.db.driver","").contains("mysql"))return;
        Map<String,Object> facts=new LinkedHashMap<>();
        facts.put("connection",jdbc.queryForList("SELECT DATABASE() AS db, CURRENT_USER() AS account, VERSION() AS serverVersion, @@transaction_isolation AS isolationLevel"));
        facts.put("tables",jdbc.queryForList("SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE()"));
        facts.put("constraints",jdbc.queryForList("SELECT TABLE_NAME, CONSTRAINT_TYPE, CONSTRAINT_NAME FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA=DATABASE()"));
        facts.put("duplicateActiveDocuments",jdbc.queryForList("SELECT document_id, COUNT(*) AS active_count FROM kb_document_version WHERE active=true GROUP BY document_id HAVING COUNT(*)>1"));
        facts.put("liveModels","none; mocked gateway and deterministic synthetic embedding");
        java.nio.file.Path directory=java.nio.file.Path.of(evidence);java.nio.file.Files.createDirectories(directory);
        java.nio.file.Files.writeString(directory.resolve("mysql-facts.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(facts),StandardCharsets.UTF_8);
    }
    @BeforeEach void fixture(){
        if(realVectors!=null){
            doAnswer(c->{realVectors.add(c.getArgument(0));return null;}).when(vector).add(anyList());
            doAnswer(c->{realVectors.delete((org.springframework.ai.vectorstore.filter.Filter.Expression)c.getArgument(0));return null;}).when(vector).delete(any(org.springframework.ai.vectorstore.filter.Filter.Expression.class));
            when(vector.similaritySearch(any(SearchRequest.class))).thenAnswer(c->realVectors.similaritySearch((SearchRequest)c.getArgument(0)));
        }
        a=kb.createSpace("S0 synthetic A","synthetic only","private",null).getId();
        b=kb.createSpace("S0 synthetic B","synthetic only","private",null).getId();
        permissions.addMember(a,"owner-a","admin");permissions.addMember(a,"reader-a","reader");
        permissions.addMember(b,"owner-b","admin");conversation="s0-"+UUID.randomUUID();
        when(gateway.call(any())).thenReturn(new GatewayResponse("S0 synthetic answer [1]","fake","PRIMARY",false,"ESTIMATED",1,1,0,0,null,null));
    }
    MockMultipartFile file(String value){return new MockMultipartFile("file","s0-policy.txt","text/plain",value.getBytes(StandardCharsets.UTF_8));}
    Document upload(String content)throws Exception{return kb.uploadDocument(a,file(content));}
    String token(String user){return jwt.generateToken(user,user,"user");}
    void prior(String space,String owner,String text){messages.save(new KbMessage(space,conversation,UUID.randomUUID().toString(),owner,"user",text,null,null));}
    void ask(String user,int expected)throws Exception{
        http.perform(post("/api/kb/spaces/"+a+"/ask").header("X-API-Key","s0-repair-key").header("Authorization","Bearer "+token(user))
            .contentType("application/json").content("{\"question\":\"synthetic policy\",\"conversationId\":\""+conversation+"\"}"))
            .andExpect(status().is(expected));
    }
    org.springframework.ai.document.Document projected(Chunk c){return new org.springframework.ai.document.Document(c.getId(),c.getContent(),Map.of("space_id",c.getSpaceId(),"document_id",c.getDocumentId(),"version_id",c.getVersionId(),"chunk_id",c.getId()));}
    @Test void foreignHistoryRejectedBeforeAnyWriteOrModelCall()throws Exception{
        upload("synthetic policy A");prior(b,"owner-b","S0_PRIVATE_B");long before=messages.count();
        ask("reader-a",403);assertEquals(before,messages.count());verifyNoInteractions(gateway);
    }
    @Test void sameOwnerCannotReuseConversationFromAnotherSpace()throws Exception{
        permissions.addMember(b,"reader-a","reader");prior(b,"reader-a","S0_OTHER_SPACE");ask("reader-a",403);verifyNoInteractions(gateway);
    }
    @Test void anotherOwnerInSameSpaceCannotReuseConversation()throws Exception{
        prior(a,"owner-a","S0_OTHER_OWNER");ask("reader-a",403);verifyNoInteractions(gateway);
    }
    @Test void spaceAdminCannotReadOtherSpaceConversation()throws Exception{
        prior(b,"owner-b","S0_PRIVATE_B");
        http.perform(get("/api/kb/spaces/"+a+"/conversations/"+conversation+"/messages").header("X-API-Key","s0-repair-key").header("Authorization","Bearer "+token("owner-a"))).andExpect(status().isForbidden());
    }
    @Test void readerKeepsOwnHistoryAndAdminKeepsSameSpaceRead()throws Exception{
        upload("synthetic policy A");prior(a,"reader-a","S0_OWN_HISTORY");ask("reader-a",200);
        var capture=ArgumentCaptor.forClass(GatewayRequest.class);verify(gateway).call(capture.capture());assertTrue(capture.getValue().userPrompt().contains("S0_OWN_HISTORY"));
        http.perform(get("/api/kb/spaces/"+a+"/conversations/"+conversation+"/messages").header("X-API-Key","s0-repair-key").header("Authorization","Bearer "+token("owner-a"))).andExpect(status().isOk());
        http.perform(get("/api/kb/spaces/"+a+"/conversations/"+conversation+"/messages").header("X-API-Key","s0-repair-key").header("Authorization","Bearer "+token("owner-b"))).andExpect(status().isForbidden());
    }
    @Test void indexFailureRollsBackAndPreservesOldActiveVersion()throws Exception{
        Document doc=upload("synthetic policy old");String old=kb.getActiveVersion(doc.getId()).getId();
        doThrow(new IllegalStateException("synthetic index failure")).when(vector).add(anyList());
        http.perform(multipart("/api/kb/spaces/"+a+"/documents").file(file("synthetic policy new")).header("X-API-Key","s0-repair-key").header("Authorization","Bearer "+token("owner-a"))).andExpect(status().isServiceUnavailable());
        assertEquals(old,kb.getActiveVersion(doc.getId()).getId());
        // S2 起失败尝试保留为 FAILED 版本记录（可恢复/可审计），但绝不可用；活动版本不变
        var all=kb.getDocumentVersions(doc.getId());
        assertEquals(2,all.size());
        assertEquals(1,all.stream().filter(DocumentVersion::isActive).count());
        assertTrue(all.stream().anyMatch(v->VersionStatus.FAILED.equals(v.getParseStatus())&&!v.isActive()));
        assertTrue(chunks.findByVersionId(old).stream().allMatch(Chunk::isEnabled));
    }
    @Test void activationWaitsForSuccessfulIndex()throws Exception{
        Document doc=upload("synthetic policy old");String old=kb.getActiveVersion(doc.getId()).getId();
        doAnswer(call->{assertEquals(old,kb.getActiveVersion(doc.getId()).getId());assertTrue(chunks.findByVersionId(old).stream().allMatch(Chunk::isEnabled));return null;}).when(vector).add(anyList());
        upload("synthetic policy new");assertEquals(2,kb.getActiveVersion(doc.getId()).getVersionNo());assertEquals(1,kb.getDocumentVersions(doc.getId()).stream().filter(DocumentVersion::isActive).count());
    }
    @Test void staleVectorsCannotOverrideDbVersionEvenWhenDeletionFails()throws Exception{
        Document doc=upload("synthetic policy old");Chunk old=chunks.findByVersionId(kb.getActiveVersion(doc.getId()).getId()).getFirst();
        doThrow(new IllegalStateException("synthetic delete failure")).when(vector).delete(any(org.springframework.ai.vectorstore.filter.Filter.Expression.class));upload("synthetic policy new");
        when(vector.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(projected(old)));
        var result=kb.searchChunks(a,"synthetic policy",5);assertFalse(result.isEmpty());assertTrue(result.stream().allMatch(c->!c.getVersionId().equals(old.getVersionId())));
    }
    @Test void forgedSpaceAndUnknownChunkCannotBecomeEvidence()throws Exception{
        upload("synthetic policy A");Document foreign=kb.uploadDocument(b,file("S0_PRIVATE_B synthetic policy"));Chunk other=chunks.findByVersionId(kb.getActiveVersion(foreign.getId()).getId()).getFirst();
        var forged=new org.springframework.ai.document.Document("S0_PRIVATE_B",Map.of("space_id",a,"document_id",other.getDocumentId(),"version_id",other.getVersionId(),"chunk_id",other.getId()));
        var missing=new org.springframework.ai.document.Document("S0_UNKNOWN",Map.of("space_id",a,"document_id","unknown","version_id","unknown"));
        when(vector.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(forged,missing));
        var found=kb.searchChunks(a,"synthetic policy",5);assertTrue(found.stream().allMatch(c->a.equals(c.getSpaceId())&&!c.getContent().contains("PRIVATE_B")&&!c.getContent().contains("UNKNOWN")));
    }
    @Test void dbFallbackAlsoRejectsInactiveButEnabledLegacyChunks()throws Exception{
        Document doc=upload("synthetic policy old");DocumentVersion old=kb.getActiveVersion(doc.getId());old.setActive(false);versions.save(old);
        assertTrue(kb.searchChunks(a,"synthetic policy",5).isEmpty());
    }
    @Test void failedRollbackPreservesCurrentVersion()throws Exception{
        Document doc=upload("synthetic policy old");upload("synthetic policy new");String active=kb.getActiveVersion(doc.getId()).getId();
        doThrow(new IllegalStateException("synthetic rollback index failure")).when(vector).add(anyList());
        http.perform(post("/api/kb/documents/"+doc.getId()+"/rollback/1").header("X-API-Key","s0-repair-key").header("Authorization","Bearer "+token("owner-a"))).andExpect(status().isServiceUnavailable());
        assertEquals(active,kb.getActiveVersion(doc.getId()).getId());assertTrue(chunks.findByVersionId(active).stream().allMatch(Chunk::isEnabled));
    }
    @Test void incompleteRollbackTargetRejectedWithoutSwitching()throws Exception{
        Document doc=upload("synthetic policy old");String old=kb.getActiveVersion(doc.getId()).getId();upload("synthetic policy new");String active=kb.getActiveVersion(doc.getId()).getId();chunks.deleteAll(chunks.findByVersionId(old));
        http.perform(post("/api/kb/documents/"+doc.getId()+"/rollback/1").header("X-API-Key","s0-repair-key").header("Authorization","Bearer "+token("owner-a"))).andExpect(status().isConflict());assertEquals(active,kb.getActiveVersion(doc.getId()).getId());
    }
    @Test void concurrentExistingDocumentUploadsRemainSingleActive()throws Exception{
        Document doc=upload("synthetic policy initial");CountDownLatch start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var first=pool.submit(()->{start.await();return upload("synthetic policy concurrent A");});var second=pool.submit(()->{start.await();return upload("synthetic policy concurrent B");});start.countDown();first.get(20,TimeUnit.SECONDS);second.get(20,TimeUnit.SECONDS);
        }
        var all=kb.getDocumentVersions(doc.getId());assertEquals(3,all.size());assertEquals(1,all.stream().filter(DocumentVersion::isActive).count());assertEquals(List.of(3,2,1),all.stream().map(DocumentVersion::getVersionNo).toList());
    }
    @Test void partialExternalWriteCannotExposeRolledBackVersion()throws Exception{
        Document doc=upload("synthetic policy old");String active=kb.getActiveVersion(doc.getId()).getId();
        List<org.springframework.ai.document.Document> orphan=new ArrayList<>();
        doAnswer(c->{List<org.springframework.ai.document.Document> batch=c.getArgument(0);orphan.addAll(batch);if(realVectors!=null)realVectors.add(batch);throw new IllegalStateException("synthetic lost acknowledgement");}).when(vector).add(anyList());
        http.perform(multipart("/api/kb/spaces/"+a+"/documents").file(file("synthetic policy orphan")).header("X-API-Key","s0-repair-key").header("Authorization","Bearer "+token("owner-a"))).andExpect(status().isServiceUnavailable());
        when(vector.similaritySearch(any(SearchRequest.class))).thenReturn(orphan);
        var found=kb.searchChunks(a,"synthetic policy",5);assertFalse(found.isEmpty());assertTrue(found.stream().allMatch(c->active.equals(c.getVersionId())));
        // S2 起“意图事务”先提交 chunk，所以丢确认的向量对应的是失败版本的真实 chunk；
        // 关键不变量是：它们不进入检索（只有活动版本可服务），并可由对账清理（IndexReconciler）。
        assertTrue(orphan.stream().allMatch(d->chunks.findById(d.getMetadata().get("chunk_id").toString())
                .map(c->!c.getVersionId().equals(active)).orElse(true)));
        assertTrue(kb.searchChunks(a,"synthetic policy",5).stream().allMatch(c->active.equals(c.getVersionId())));
    }
    @Test void indexingUsesStableChunkIdsAndCurrentRollbackIsIdempotent()throws Exception{
        Document doc=upload("synthetic policy current");var capture=ArgumentCaptor.forClass(List.class);verify(vector).add(capture.capture());
        for(Object item:capture.getValue()){var d=(org.springframework.ai.document.Document)item;assertEquals(d.getMetadata().get("chunk_id"),d.getId());}
        clearInvocations(vector);kb.rollbackToVersion(doc.getId(),1);verify(vector,never()).add(anyList());verify(vector,never()).delete(any(org.springframework.ai.vectorstore.filter.Filter.Expression.class));
    }
    @Test void firstUploadFailureLeavesNoReadyDocument()throws Exception{
        doThrow(new IllegalStateException("synthetic first upload failure")).when(vector).add(anyList());
        http.perform(multipart("/api/kb/spaces/"+a+"/documents").file(file("synthetic first policy")).header("X-API-Key","s0-repair-key").header("Authorization","Bearer "+token("owner-a"))).andExpect(status().isServiceUnavailable());
        // S2 起首次上传失败会留下“失败文档 + FAILED 版本”用于恢复/审计，但不得有 ready/active 版本
        var docs=kb.listDocuments(a);
        assertEquals(1,docs.size());
        assertEquals("failed",docs.getFirst().getStatus());
        assertNull(docs.getFirst().getActiveVersionId());
        var all=kb.getDocumentVersions(docs.getFirst().getId());
        assertTrue(all.stream().allMatch(v->VersionStatus.FAILED.equals(v.getParseStatus())&&!v.isActive()));
        assertTrue(kb.searchChunks(a,"synthetic first policy",5).isEmpty());
    }
    @Test void vectorPayloadCannotReplaceCanonicalText()throws Exception{
        Document doc=upload("synthetic policy canonical");Chunk original=chunks.findByVersionId(kb.getActiveVersion(doc.getId()).getId()).getFirst();
        var tampered=new org.springframework.ai.document.Document(original.getId(),"S0_UNTRUSTED_PAYLOAD",projected(original).getMetadata());
        when(vector.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(tampered));
        var found=kb.searchChunks(a,"synthetic policy",5);assertEquals(1,found.size());assertEquals(original.getContent(),found.getFirst().getContent());
    }
    @Test void uploadAndRollbackShareTheSameDocumentLock()throws Exception{
        Document doc=upload("synthetic policy first");upload("synthetic policy second");CountDownLatch start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var upload=pool.submit(()->{start.await();return upload("synthetic policy third");});
            var rollback=pool.submit(()->{start.await();return kb.rollbackToVersion(doc.getId(),1);});
            start.countDown();upload.get(20,TimeUnit.SECONDS);rollback.get(20,TimeUnit.SECONDS);
        }
        var all=kb.getDocumentVersions(doc.getId());assertEquals(3,all.size());assertEquals(1,all.stream().filter(DocumentVersion::isActive).count());
        String current=kb.getActiveVersion(doc.getId()).getId();assertTrue(kb.searchChunks(a,"synthetic policy",5).stream().allMatch(c->current.equals(c.getVersionId())));
    }
    @Test void ambiguousLegacyActiveVersionsFailClosedWithoutDeletingRows()throws Exception{
        Document doc=upload("synthetic policy old");DocumentVersion duplicate=new DocumentVersion(doc.getId(),a,2);duplicate.setParseStatus("ready");duplicate=versions.save(duplicate);
        try{
            assertTrue(kb.searchChunks(a,"synthetic policy",5).isEmpty());assertEquals(2,kb.getDocumentVersions(doc.getId()).size());
            kb.rollbackToVersion(doc.getId(),1);
            assertEquals(1,kb.getDocumentVersions(doc.getId()).stream().filter(DocumentVersion::isActive).count());
            assertFalse(kb.searchChunks(a,"synthetic policy",5).isEmpty());
        }
        finally{duplicate.setActive(false);versions.save(duplicate);}
    }
}
