package com.kbqa.experiment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.kbqa.config.VectorStoreConfig;
import com.kbqa.gateway.*;
import com.kbqa.kb.*;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.*;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import java.nio.file.*;
import java.util.*;

@Configuration
@ImportAutoConfiguration({DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class})
@EnableJpaRepositories(basePackages = {"com.kbqa.kb.repository", "com.kbqa.gateway.repository"})
@EntityScan(basePackages = {"com.kbqa.kb.entity", "com.kbqa.gateway.entity", "com.kbqa.user"})
@EnableTransactionManagement
@Import({KnowledgeBaseService.class, KbQaService.class, PromptTemplateService.class, UsageRecorder.class,
        PermissionService.class, KnowledgeBaseController.class, KbQaController.class})
class ProbeContext {
    @Bean GatewayProperties probeProperties() {
        GatewayProperties props = new GatewayProperties();
        props.getCache().setEnabled(false);
        props.setPromptStoreEnabled(false);
        return props;
    }

    @Bean Index index() { return new Index(); }
    @Bean Capture capture() { return new Capture(); }

    static class Index implements VectorStore {
        VectorStore delegate;
        String fault = "";
        String source;

        void reset() {
            delegate = new VectorStoreConfig().inMemoryVectorStore();
            fault = "";
        }

        @Override public void add(List<Document> documents) {
            if ("write".equals(fault)) throw new IllegalStateException("probe:index-write");
            delegate.add(documents);
        }
        @Override public void delete(List<String> ids) { delegate.delete(ids); }
        @Override public void delete(Filter.Expression filter) {
            if ("delete".equals(fault)) throw new IllegalStateException("probe:index-delete");
            delegate.delete(filter);
        }
        @Override public List<Document> similaritySearch(SearchRequest request) {
            source = "db";
            if ("search".equals(fault)) throw new IllegalStateException("probe:index-search");
            List<Document> found = delegate.similaritySearch(request);
            if (found != null && !found.isEmpty()) source = "vector";
            return found;
        }
    }

    static class Capture implements ModelGateway {
        GatewayRequest last;
        ModelGateway forward;
        @Override public GatewayResponse call(GatewayRequest request) {
            last = request;
            if (forward != null) return forward.call(request);
            return new GatewayResponse("context-observed", "probe", GatewayResponse.ROUTE_PRIMARY, false,
                    "ESTIMATED", 0, 0, 0L, 0L, request.promptKey(), request.promptVersion());
        }
        @Override public reactor.core.publisher.Flux<String> stream(GatewayRequest request) {
            throw new UnsupportedOperationException();
        }
        @Override public <T> T callEntity(GatewayRequest request, Class<T> type) {
            throw new UnsupportedOperationException();
        }
    }

    static final Path ROOT = Path.of(System.getProperty("probe.root"));
    static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());

    static Map<String, Object> row(Object... pairs) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) values.put((String) pairs[i], pairs[i+1]);
        return values;
    }

    static synchronized void log(String file, Object row) throws Exception {
        Files.writeString(ROOT.resolve("raw").resolve(file + ".jsonl"), JSON.writeValueAsString(row) + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}

