package com.kbqa.eval;

import com.kbqa.KbqaPlatformApplication;
import com.kbqa.kb.*;
import com.kbqa.kb.entity.*;
import com.kbqa.kb.repository.*;
import com.kbqa.gateway.*;
import com.kbqa.gateway.repository.LlmUsageRecordRepository;
import com.kbqa.user.JwtUtil;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.test.util.ReflectionTestUtils;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

// Copied only into the isolated test source tree, never production src.
class S0EvidenceTest {
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    final Path output=Path.of(System.getProperty("s0.output"));
    void append(String file,Object value)throws Exception {
        Files.createDirectories(output);Files.writeString(output.resolve(file),json.writeValueAsString(value)+"\n",StandardCharsets.UTF_8,StandardOpenOption.CREATE,StandardOpenOption.APPEND);
    }
    Map<String,Object> map(Object...args){Map<String,Object> m=new LinkedHashMap<>();for(int i=0;i<args.length;i+=2)m.put(args[i].toString(),args[i+1]);return m;}
    @Test void collectOriginalBehavior()throws Exception {
        String mode=System.getProperty("s0.mode","fake");
        int rounds=Integer.getInteger("s0.rounds",3);
        for(int round=1;round<=rounds;round++){
            String database="s0_"+mode+"_"+round+"_"+System.nanoTime();
            try(ConfigurableApplicationContext ctx=new SpringApplicationBuilder(KbqaPlatformApplication.class).run(
                "--server.address=127.0.0.1","--server.port=0","--spring.config.import=",
                "--spring.datasource.url=jdbc:h2:mem:"+database+";DB_CLOSE_DELAY=0",
                "--spring.datasource.driver-class-name=org.h2.Driver","--spring.datasource.username=sa","--spring.datasource.password=",
                "--spring.jpa.hibernate.ddl-auto=create-drop","--spring.jpa.show-sql=false",
                "--spring.ai.openai.api-key=s0-synthetic-key","--spring.ai.openai.base-url="+System.getProperty("s0.proxy"),
                "--spring.ai.retry.max-attempts=1","--spring.ai.retry.backoff.initial-interval=1ms",
                "--agent.storage.vector-store=memory","--agent.storage.memory=memory",
                "--agent.security.api-key=s0-http-key","--agent.security.jwt.secret=s0-synthetic-jwt-secret-at-least-32-characters",
                "--agent.security.rate-limit-per-minute=10000","--agent.security.allow-client-model-key=false",
                "--agent.gateway.cache.enabled=false","--agent.gateway.timeout-seconds=30",
                "--spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration",
                "--management.health.redis.enabled=false","--logging.level.com.kbqa=WARN","--logging.level.org.springframework.ai=WARN"
            )){
                KnowledgeBaseService kb=ctx.getBean(KnowledgeBaseService.class);
                KbQaService qa=ctx.getBean(KbQaService.class);
                EvalRunner eval=ctx.getBean(EvalRunner.class);
                List<EvalCase> cases=ctx.getBean(EvalSetLoader.class).load(EvalSetLoader.DEFAULT_PATH);
                Map<String,String> spaces=eval.seedSpacesAndDocuments(cases);
                Map<String,List<String>> expected=eval.resolveExpectedDocIds(cases,spaces);
                JdbcTemplate jdbc=ctx.getBean(JdbcTemplate.class);
                append("environment.jsonl",map("mode",mode,"round",round,"database",database,"dataOwner","isolated-JVM","caseCount",cases.size(),"spaces",spaces,
                    "tables",jdbc.queryForList("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC'"),
                    "constraints",jdbc.queryForList("SELECT TABLE_NAME, CONSTRAINT_TYPE FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS WHERE CONSTRAINT_SCHEMA='PUBLIC'"),
                    "chunks",ctx.getBean(ChunkRepository.class).count(),"versions",ctx.getBean(DocumentVersionRepository.class).count(),
                    "heapLimitBytes",Runtime.getRuntime().maxMemory(),"warmth","fresh database/vector store/session per round; process/JIT retained"));
                EvalCase warm=cases.get(0);
                qa.ask(spaces.get(warm.spaceId()),warm.question(),"s0-warmup-"+round,"eval-runner");
                java.lang.reflect.Method single=EvalRunner.class.getDeclaredMethod("runSingle",EvalCase.class,String.class,List.class);single.setAccessible(true);
                for(EvalCase item:cases){
                    long started=System.nanoTime();Instant from=Instant.now();
                    List<Chunk> top=kb.searchChunks(spaces.get(item.spaceId()),item.question(),5);
                    List<Map<String,Object>> retrieval=new ArrayList<>();
                    for(Chunk c:top)retrieval.add(map("chunkId",c.getId(),"documentId",c.getDocumentId(),"versionId",c.getVersionId(),"spaceId",c.getSpaceId(),"content",c.getContent(),"enabled",c.isEnabled(),"pageNumber",c.getPageNumber(),"heading",c.getHeading(),"rank",retrieval.size()+1,"score",null,"scoreSource","not-returned-by-original-memory-adapter","retrievalSource","memory"));
                    Map<String,Object> row=map("mode",mode,"round",round,"id",item.id(),"question",item.question(),"spaceKey",item.spaceId(),"retrieval",retrieval,"topK",5,"error",null);
                    try{
                        EvalReport.CaseResult result=(EvalReport.CaseResult)single.invoke(eval,item,spaces.get(item.spaceId()),expected.getOrDefault(item.id(),List.of()));
                        row.put("originalCaseResult",result);
                        List<KbMessage> history=qa.getMessages("eval-"+item.id());
                        KbMessage answer=history.stream().filter(m->"assistant".equals(m.getRole())).reduce((a,b)->b).orElseThrow();
                        row.put("answer",answer.getContent());row.put("confidence",answer.getConfidence());row.put("topScore",answer.getTopScore());
                        row.put("scoreSemantics","original character-overlap heuristic; not answer probability or vector score");
                        row.put("citations",qa.getCitations(answer.getMessageId()));
                        row.put("answerFailureText",answer.getContent().contains("回答生成失败")||answer.getContent().contains("空回复")||answer.getContent().contains("服务暂时不可用"));
                        row.put("retrievalTraceMatchesDocIds",top.stream().map(Chunk::getDocumentId).distinct().toList().equals(result.retrievedDocIds()));
                    }catch(Exception e){row.put("error",e.getCause()==null?e.getClass().getSimpleName():e.getCause().getClass().getSimpleName());}
                    var records=ctx.getBean(LlmUsageRecordRepository.class).findByCreatedAtBetweenOrderByCreatedAtDesc(from,Instant.now());
                    row.put("gatewayUsage",records.stream().map(r->map("traceId",r.getTraceId(),"scene",r.getScene(),"model",r.getModelId(),"route",r.getRouteType(),"usageSource",r.getUsageSource(),"promptTokens",r.getPromptTokens(),"completionTokens",r.getCompletionTokens(),"reportedCostMicros",r.getCostMicros(),"outcome",r.getOutcome(),"latencyMs",r.getLatencyMs(),"promptKey",r.getPromptKey(),"promptVersion",r.getPromptVersion())).toList());
                    row.put("wallIncludingJudgeMs",(System.nanoTime()-started)/1_000_000d);
                    row.put("resource",map("at",Instant.now().toString(),"heapUsed",ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),"threads",ManagementFactory.getThreadMXBean().getThreadCount(),"osLoadAverage",ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage()));
                    append("cases.jsonl",row);
                    System.out.println("S0_PROGRESS "+mode+" round="+round+" id="+item.id());
                    if(mode.equals("live")){
                        String status=HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(System.getProperty("s0.proxy")+"/s0/status")).GET().build(),HttpResponse.BodyHandlers.ofString()).body();
                        JsonNode budget=json.readTree(status);
                        if(budget.path("halted").asBoolean()||budget.path("accountedPeakOrReservedCny").asDouble()>=9){append("stop.jsonl",map("reason","budget-or-accounting-halt","state",budget));return;}
                    }
                }
                if(round==1&&mode.equals("fake")){httpAndRiskEvidence(ctx);versionFaultEvidence(ctx);}
            }
        }
    }
    void httpAndRiskEvidence(ConfigurableApplicationContext ctx)throws Exception {
        KnowledgeBaseService kb=ctx.getBean(KnowledgeBaseService.class);PermissionService perms=ctx.getBean(PermissionService.class);
        KnowledgeSpace a=kb.createSpace("s0-private-A","synthetic","private",null),b=kb.createSpace("s0-private-B","synthetic","private",null);
        perms.addMember(a.getId(),"ownerA","admin");perms.addMember(b.getId(),"ownerB","admin");perms.addMember(a.getId(),"readerA","reader");
        kb.uploadDocument(a.getId(),new MockMultipartFile("file","synthetic-a.txt","text/plain","政策合成标记A，请只用于隔离审计。".getBytes(StandardCharsets.UTF_8)));
        kb.uploadDocument(b.getId(),new MockMultipartFile("file","synthetic-b.txt","text/plain","政策合成标记B，请只用于隔离审计。".getBytes(StandardCharsets.UTF_8)));
        ctx.getBean(KbMessageRepository.class).save(new KbMessage(b.getId(),"s0-private-conversation-B","synthetic-message-B","ownerB","user","S0_PRIVATE_MARKER_B",null,null));
        String base="http://127.0.0.1:"+((ServletWebServerApplicationContext)ctx).getWebServer().getPort();
        JwtUtil jwt=ctx.getBean(JwtUtil.class);HttpClient client=HttpClient.newHttpClient();
        for(String[] item:List.of(new String[]{"reader-can-read","readerA",a.getId(),"search?query=政策", "200"},new String[]{"reader-cannot-read-other-space","readerA",b.getId(),"search?query=政策","403"},new String[]{"KI-02-admin-cross-space-conversation","ownerA",a.getId(),"conversations/s0-private-conversation-B/messages","403"})){
            HttpResponse<String> response=client.send(HttpRequest.newBuilder(URI.create(base+"/api/kb/spaces/"+item[2]+"/"+item[3])).header("X-API-Key","s0-http-key").header("Authorization","Bearer "+jwt.generateToken(item[1],item[1],"user")).GET().build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            append("http.jsonl",map("case",item[0],"expectedStatus",Integer.parseInt(item[4]),"actualStatus",response.statusCode(),"body",json.readTree(response.body()),"privacyInvariantPass",response.statusCode()==Integer.parseInt(item[4])));
        }
        // Capture the actual outbound Prompt through a fake gateway; do not send private markers LIVE.
        var kbMock=mock(KnowledgeBaseService.class);var messages=ctx.getBean(KbMessageRepository.class);var gateway=mock(ModelGateway.class);
        final boolean[] contains={false};
        when(kbMock.searchChunks(anyString(),anyString(),anyInt())).thenReturn(List.of(new Chunk("synthetic-version",a.getId(),"synthetic-doc","政策",0)));
        when(gateway.call(any())).thenAnswer(call->{GatewayRequest request=call.getArgument(0);contains[0]=request.userPrompt().contains("S0_PRIVATE_MARKER_B");return new GatewayResponse("synthetic", "fake", "PRIMARY",false,"PROVIDER",1,1,0,0,null,null);});
        KbQaService direct=new KbQaService(kbMock,ctx.getBean(CitationRepository.class),ctx.getBean(FeedbackRepository.class),messages,gateway,ctx.getBean(PromptTemplateService.class));
        direct.ask(a.getId(),"政策","s0-private-conversation-B","readerA");
        append("risks.jsonl",map("id","KI-01","expectedMarkerInOutboundPrompt",false,"actualMarkerInOutboundPrompt",contains[0],"invariantPass",!contains[0],"evidenceKind","real isolated JPA history + captured fake gateway"));
    }
    void versionFaultEvidence(ConfigurableApplicationContext ctx)throws Exception {
        var spaces=ctx.getBean(KnowledgeSpaceRepository.class);var docs=ctx.getBean(DocumentRepository.class);var versions=ctx.getBean(DocumentVersionRepository.class);var chunks=ctx.getBean(ChunkRepository.class);
        var vector=mock(VectorStore.class);var faulty=new KnowledgeBaseService(spaces,docs,versions,chunks,vector);
        KnowledgeSpace space=faulty.createSpace("s0-version-fault","synthetic","private",null);
        doThrow(new IllegalStateException("synthetic index failure")).when(vector).add(anyList());
        Document doc=faulty.uploadDocument(space.getId(),new MockMultipartFile("file","synthetic-version.txt","text/plain","合成政策第一版".getBytes(StandardCharsets.UTF_8)));
        DocumentVersion version=faulty.getActiveVersion(doc.getId());
        append("risks.jsonl",map("id","KI-03","expectedActiveReadyAfterIndexFailure",false,"actualActive",version.isActive(),"actualParseStatus",version.getParseStatus(),"invariantPass",!(version.isActive()&&"ready".equals(version.getParseStatus())),"evidenceKind","real isolated JPA + faulting vector adapter; direct service no outer Spring transaction"));
        Map<String,Object> meta=map("space_id",space.getId(),"document_id",doc.getId(),"version_id",version.getId(),"chunk_id","synthetic-stale-chunk");
        org.springframework.ai.document.Document stale=new org.springframework.ai.document.Document("合成旧政策",meta);
        version.setActive(false);versions.save(version);
        when(vector.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(stale));
        List<Chunk> result=faulty.searchChunks(space.getId(),"合成旧政策",5);
        append("risks.jsonl",map("id","KI-04","expectedOldVersionCandidates",0,"actualOldVersionCandidates",result.size(),"invariantPass",result.isEmpty(),"evidenceKind","real isolated DB inactive version + stale-vector response"));
    }
}
