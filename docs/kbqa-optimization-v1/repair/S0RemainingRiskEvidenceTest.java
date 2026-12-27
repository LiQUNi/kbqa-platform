package com.kbqa.kb;

import com.kbqa.gateway.*;
import com.kbqa.kb.entity.*;
import com.kbqa.kb.repository.*;
import com.kbqa.user.JwtUtil;
import org.junit.jupiter.api.*;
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
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.ai.embedding.*;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * S0 KI-06/07/08/09 counterexample observer. Copied only into the isolated test tree.
 * Records current behavior; it does not fix or relax any assertion. Synthetic data only.
 */
@SpringBootTest(properties={
    "spring.config.import=", "spring.ai.openai.api-key=s0-fake", "spring.ai.openai.base-url=http://127.0.0.1:1",
    "agent.storage.vector-store=memory", "agent.storage.memory=memory", "agent.security.api-key=s0-risk-key",
    "agent.security.rate-limit-per-minute=10000", "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S0RemainingRiskEvidenceTest {
    static QdrantClient realClient;
    static QdrantVectorStore cacheVectors;
    @BeforeAll static void vectorComponent()throws Exception {
        String port=System.getProperty("s0.qdrant.port");if(port==null)return;
        realClient=new QdrantClient(QdrantGrpcClient.newBuilder("127.0.0.1",Integer.parseInt(port),false).build());
        cacheVectors=QdrantVectorStore.builder(realClient,new SyntheticEmbedding()).collectionName("s0_ki06_cache").initializeSchema(true).build();cacheVectors.afterPropertiesSet();
    }
    @AfterAll static void closeVectorComponent(){if(realClient!=null)realClient.close();}
    static class SyntheticEmbedding implements EmbeddingModel {
        float[] vector(String text){float[] v=new float[64];for(char c:text.toCharArray())v[c%64]+=1;return v;}
        public EmbeddingResponse call(EmbeddingRequest r){List<Embedding> all=new ArrayList<>();for(int i=0;i<r.getInstructions().size();i++)all.add(new Embedding(vector(r.getInstructions().get(i)),i));return new EmbeddingResponse(all);}
        public float[] embed(org.springframework.ai.document.Document d){return vector(d.getText());}
        public int dimensions(){return 64;}
    }
    @DynamicPropertySource static void database(DynamicPropertyRegistry props){
        props.add("spring.datasource.url",()->System.getProperty("s0.db.url","jdbc:h2:mem:s0-risk;DB_CLOSE_DELAY=-1"));
        props.add("spring.datasource.driver-class-name",()->System.getProperty("s0.db.driver","org.h2.Driver"));
        props.add("spring.datasource.username",()->System.getProperty("s0.db.user","sa"));
        props.add("spring.datasource.password",()->System.getProperty("s0.db.password",""));
    }
    @Autowired KnowledgeBaseService kb;
    @Autowired KbQaService qa;
    @Autowired PermissionService permissions;
    @Autowired DocumentRepository documents;
    @Autowired DocumentVersionRepository versions;
    @Autowired ChunkRepository chunks;
    @Autowired JwtUtil jwt;
    @Autowired MockMvc http;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @MockitoBean(name="inMemoryVectorStore") VectorStore vector;
    @MockitoBean ModelGateway gateway;
    final java.nio.file.Path out=java.nio.file.Path.of(System.getProperty("s0.output","target"));
    void append(String file,Object value)throws Exception {
        java.nio.file.Files.createDirectories(out);
        java.nio.file.Files.writeString(out.resolve(file),json.writeValueAsString(value)+"\n",StandardCharsets.UTF_8,
            java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.APPEND);
    }
    Map<String,Object> map(Object...args){Map<String,Object> m=new LinkedHashMap<>();for(int i=0;i<args.length;i+=2)m.put(args[i].toString(),args[i+1]);return m;}
    MockMultipartFile file(String name,String text){return new MockMultipartFile("file",name,"text/plain",text.getBytes(StandardCharsets.UTF_8));}
    String token(String user){return jwt.generateToken(user,user,"user");}
    org.springframework.ai.document.Document projected(Chunk c){return new org.springframework.ai.document.Document(c.getId(),c.getContent(),Map.of("space_id",c.getSpaceId(),"document_id",c.getDocumentId(),"version_id",c.getVersionId(),"chunk_id",c.getId()));}

    @Test void reproduceRemainingRisks()throws Exception {
        // KI-06: semantic cache lookup has no prompt-version/permission/knowledge-version dimension.
        if(cacheVectors==null){append("counterexamples.jsonl",map("id","KI-06","status","not_measured","reason","real Qdrant not provided"));}
        else{
            GatewayProperties props=new GatewayProperties();props.getCache().setEnabled(true);props.getCache().setSimilarityThreshold(0.92);
            SemanticCacheService cache=new SemanticCacheService(cacheVectors,props);
            KnowledgeSpace space=kb.createSpace("s0-ki06-space","synthetic","private",null);
            String question="合成退改政策问题";
            cache.store(space.getId(),question,"deepseek-v4-flash","旧PromptV1答案","kb_qa_plain",1);
            Optional<SemanticCache.CachedAnswer> hit=cache.lookup(space.getId(),question,"deepseek-v4-flash");
            List<String> lookupParams=Arrays.stream(SemanticCacheService.class.getMethod("lookup",String.class,String.class,String.class).getParameters()).map(java.lang.reflect.Parameter::getName).toList();
            append("counterexamples.jsonl",map("id","KI-06a","question","prompt v2 生效后是否仍命中 v1 答案","actualCacheHit",hit.isPresent(),
                "returnedAnswer",hit.map(SemanticCache.CachedAnswer::answer).orElse(null),
                "returnedPromptVersion",hit.map(SemanticCache.CachedAnswer::promptVersion).orElse(null),
                "lookupParameters",lookupParams,"expectedPromptVersionAtRequest",2,
                "invariantPass",!(hit.isPresent()&&Integer.valueOf(1).equals(hit.get().promptVersion())),
                "evidenceKind","real Qdrant semantic cache + deterministic synthetic embedding","sourceVariant","post-KI01-KI05"));
            kb.uploadDocument(space.getId(),file("s0-ki06-policy.txt","【明确模拟】合成政策第一版：24小时。"));
            kb.uploadDocument(space.getId(),file("s0-ki06-policy.txt","【明确模拟】合成政策第二版：48小时。"));
            Optional<SemanticCache.CachedAnswer> afterChange=cache.lookup(space.getId(),question,"deepseek-v4-flash");
            append("counterexamples.jsonl",map("id","KI-06b","question","知识库新版本上传后是否主动失效缓存","cacheHitAfterKnowledgeChange",afterChange.isPresent(),
                "returnedAnswer",afterChange.map(SemanticCache.CachedAnswer::answer).orElse(null),
                "evictSpaceCallSites","none outside SemanticCacheService",
                "invariantPass",!afterChange.isPresent(),
                "evidenceKind","real isolated JPA version change + real Qdrant cache entry","sourceVariant","post-KI01-KI05"));
        }

        // KI-07: concurrent first-time uploads of the same filename have no row to lock.
        KnowledgeSpace space7=kb.createSpace("s0-ki07-space","synthetic","private",null);
        doNothing().when(vector).add(anyList());
        int threads=8;CountDownLatch start=new CountDownLatch(1);
        List<Map<String,Object>> outcomes=new CopyOnWriteArrayList<>();
        try(var pool=Executors.newFixedThreadPool(threads)){
            List<Future<?>> futures=new ArrayList<>();
            for(int i=0;i<threads;i++){
                final int index=i;
                futures.add(pool.submit(()->{
                    try{start.await();kb.uploadDocument(space7.getId(),file("s0-ki07-concurrent.txt","合成并发内容 "+index));outcomes.add(map("thread",index,"outcome","success"));}
                    catch(Throwable e){Throwable cause=e.getCause()==null?e:e.getCause();outcomes.add(map("thread",index,"outcome",cause.getClass().getSimpleName(),"message",String.valueOf(cause.getMessage()).substring(0,Math.min(160,String.valueOf(cause.getMessage()).length()))));}
                    return null;
                }));
            }
            start.countDown();
            for(Future<?> f:futures)f.get(30,TimeUnit.SECONDS);
        }
        List<Document> sameName=documents.findBySpaceId(space7.getId()).stream().filter(d->"s0-ki07-concurrent.txt".equals(d.getFilename())).toList();
        long activeVersions=sameName.stream().flatMap(d->versions.findByDocumentIdOrderByVersionNoDesc(d.getId()).stream()).filter(DocumentVersion::isActive).count();
        long successes=outcomes.stream().filter(o->"success".equals(o.get("outcome"))).count();
        List<String> failureKinds=outcomes.stream().filter(o->!"success".equals(o.get("outcome"))).map(o->String.valueOf(o.get("outcome"))).distinct().toList();
        append("counterexamples.jsonl",map("id","KI-07","threads",threads,"successes",successes,"failureKinds",failureKinds,"documentRows",sameName.size(),"activeVersions",activeVersions,
            "expectation","至多一个完整活动版本，冲突可解释（409/明确重试）",
            "invariantPass",sameName.size()==1&&activeVersions==1&&successes+failureKinds.size()>=1&&failureKinds.stream().allMatch(k->k.equals("ResponseStatusException")),
            "evidenceKind","real isolated JPA concurrent first upload; row lock cannot cover a not-yet-created document","sourceVariant","post-KI01-KI05","outcomes",outcomes));

        // KI-08: model failure is returned as an HTTP-success answer with citations and confidence.
        KnowledgeSpace space8=kb.createSpace("s0-ki08-space","synthetic","private",null);
        permissions.addMember(space8.getId(),"reader-ki08","reader");
        Document doc8=kb.uploadDocument(space8.getId(),file("s0-ki08-policy.txt","【明确模拟】合成政策：退改需在出发前24小时提出。"));
        Chunk chunk8=chunks.findByVersionId(kb.getActiveVersion(doc8.getId()).getId()).getFirst();
        when(vector.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(projected(chunk8)));
        doThrow(new IllegalStateException("synthetic model outage")).when(gateway).call(any());
        String body=http.perform(post("/api/kb/spaces/"+space8.getId()+"/ask").header("X-API-Key","s0-risk-key")
                .header("Authorization","Bearer "+token("reader-ki08")).contentType("application/json")
                .content("{\"question\":\"合成政策退改规则？\",\"conversationId\":\"s0-ki08\"}"))
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var node=json.readTree(body);
        append("counterexamples.jsonl",map("id","KI-08","httpStatus",200,"answer",node.path("answer").asText(),"citationCount",node.path("citations").size(),
            "confidence",node.path("confidence").asText(),"hasMachineReadableFailureField",node.has("error")||node.has("degraded")||node.has("outcome"),
            "expectation","依赖失败应可机器判定，不能以200+引用/置信度呈现成功",
            "invariantPass",!(node.path("answer").asText().contains("回答生成失败")&&node.path("citations").size()>0),
            "evidenceKind","real Spring MVC HTTP + throwing mock gateway + real JPA chunk","sourceVariant","post-KI01-KI05"));

        // KI-09: denied member of a public space is still allowed to read.
        KnowledgeSpace publicSpace=kb.createSpace("s0-ki09-public","synthetic","public",null);
        permissions.addMember(publicSpace.getId(),"denied-ki09","denied");
        boolean canRead=permissions.canRead(publicSpace.getId(),"denied-ki09");
        int status=http.perform(get("/api/kb/spaces/"+publicSpace.getId()+"/search").param("query","政策")
                .header("X-API-Key","s0-risk-key").header("Authorization","Bearer "+token("denied-ki09")))
            .andReturn().getResponse().getStatus();
        append("counterexamples.jsonl",map("id","KI-09","policyDecision","D-06未冻结","role","denied","spaceVisibility","public","canRead",canRead,"httpStatus",status,
            "expectation","denied 角色是否可读public空间须由D-06明确；现状为直接放行",
            "invariantPass",!canRead&&status!=200,
            "evidenceKind","real isolated JPA member row + real HTTP","sourceVariant","post-KI01-KI05"));
    }
}
