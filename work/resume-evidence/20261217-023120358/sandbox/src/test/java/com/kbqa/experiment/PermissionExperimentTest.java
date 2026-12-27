package com.kbqa.experiment;

import com.kbqa.kb.*;
import com.kbqa.user.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.mock.web.MockMultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.kbqa.experiment.ProbeContext.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringJUnitConfig(ProbeContext.class)
@TestPropertySource(properties = {"spring.datasource.url=jdbc:h2:mem:auth_probe;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"})
class PermissionExperimentTest {
    @Autowired KnowledgeBaseService kb;
    @Autowired PermissionService permission;
    @Autowired KnowledgeBaseController documents;
    @Autowired KbQaController qa;
    @Autowired Index index;
    @Autowired Capture capture;

    final JwtUtil jwt = new JwtUtil(UUID.randomUUID().toString() + UUID.randomUUID(), 60000L);
    MockMvc mvc;

    @Test void authorizationMatrix() throws Exception {
        mvc = MockMvcBuilders.standaloneSetup(documents, qa).addFilters(new JwtAuthFilter(jwt)).build();
        index.reset();
        String a = kb.createSpace("auth-a", "", "private", null).getId();
        String b = kb.createSpace("auth-b", "", "private", null).getId();
        permission.addMember(a, "admin", "admin");
        permission.addMember(a, "writer", "writer");
        permission.addMember(a, "reader", "reader");
        permission.addMember(b, "admin-b", "admin");
        var doc = kb.uploadDocument(a, file("auth-a.txt", "权限回归问题 旧版授权资料 A_SCOPE_MARKER"));
        kb.uploadDocument(a, file("auth-a.txt", "权限回归问题 本版授权资料 A_SCOPE_MARKER"));
        kb.uploadDocument(b, file("auth-b.txt", "权限回归问题 另一空间资料 B_SCOPE_MARKER"));
        check("admin-b-fixture", "admin-b", true, ask(b, "own-b", "权限回归问题"), b, doc.getId());
        Map<String, String> ids = new HashMap<>();
        for (String actor : List.of("admin", "writer", "reader")) {
            var seeded = check("initial-ask", actor, true, ask(a, "own-" + actor, "权限回归问题"), a, doc.getId());
            ids.put(actor, JSON.readTree(seeded).path("messageId").asText());
        }
        int matched = 0;
        int planned = 0;
        for (String actor : List.of("admin", "writer", "reader", "nonmember", "revoked")) {
            if ("revoked".equals(actor)) permission.removeMember(a, "writer");
            String account = "revoked".equals(actor) ? "writer" : actor;
            String path = "/api/kb/spaces/" + a;
            boolean read = List.of("admin", "writer", "reader").contains(actor);
            boolean write = List.of("admin", "writer").contains(actor);
            String conversation = "own-" + account;
            String message = ids.getOrDefault(account, ids.get("admin"));
            Map<String, RequestBuilder> cases = new LinkedHashMap<>();
            cases.put("upload", MockMvcRequestBuilders.multipart(path + "/documents")
                    .file(file("additional-" + actor + ".txt", "授权夹具额外文档 A_SCOPE_MARKER")));
            cases.put("read", MockMvcRequestBuilders.get(path + "/documents"));
            cases.put("ask", ask(a, conversation, "权限回归问题"));
            cases.put("history", MockMvcRequestBuilders.get(path + "/conversations/" + conversation + "/messages"));
            cases.put("citation", MockMvcRequestBuilders.get("/api/kb/messages/" + message + "/citations"));
            cases.put("rollback", MockMvcRequestBuilders.post("/api/kb/documents/" + doc.getId() + "/rollback/1"));
            for (var entry : cases.entrySet()) {
                String operation = entry.getKey();
                boolean expected = operation.equals("upload") || operation.equals("rollback") ? write : read;
                check(operation, actor, account, expected, entry.getValue(), a, doc.getId());
                planned++;
            }
            check("other-private-space-read", actor, account, false,
                    MockMvcRequestBuilders.get("/api/kb/spaces/" + b + "/documents"), b, doc.getId());
            planned++;
        }
        assertEquals(35, planned);
    }

    static MockMultipartFile file(String filename, String body) {
        return new MockMultipartFile("file", filename, "text/plain", body.getBytes(StandardCharsets.UTF_8));
    }

    static RequestBuilder ask(String space, String conversation, String text) throws Exception {
        return MockMvcRequestBuilders.post("/api/kb/spaces/" + space + "/ask")
                .contentType("application/json")
                .content(JSON.writeValueAsString(row("conversationId", conversation, "question", text)));
    }

    String check(String operation, String actor, boolean allowed, RequestBuilder request, String space, String doc)
            throws Exception {
        return check(operation, actor, actor, allowed, request, space, doc);
    }

    String check(String operation, String actor, String account, boolean allowed,
                 RequestBuilder request, String space, String doc) throws Exception {
        capture.last = null;
        int expected = allowed ? 200 : 403;
        int actual = 0;
        String response = "";
        String error = null;
        String path;
        try {
            var prepared = request.buildRequest(new org.springframework.mock.web.MockServletContext());
            path = prepared.getRequestURI();
            RequestBuilder withAuth = context -> {
                var built = request.buildRequest(context);
                built.addHeader("Authorization", "Bearer " + jwt.generateToken(account, account, "user"));
                return built;
            };
            var result = mvc.perform(withAuth).andReturn();
            actual = result.getResponse().getStatus();
            response = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        } catch (Exception failure) {
            path = "";
            error = failure.toString();
        } finally {
            SecurityContextHolder.clearContext();
        }
        String prompt = capture.last == null ? null : capture.last.userPrompt();
        boolean aScope = prompt != null && prompt.contains("A_SCOPE_MARKER") && !prompt.contains("B_SCOPE_MARKER");
        boolean historyScope = allowed && operation.equals("history") && response.contains("权限回归问题")
                && !response.contains("B_SCOPE_MARKER");
        Boolean scopeMatches = null;
        if (allowed && ("ask".equals(operation) || "initial-ask".equals(operation))) scopeMatches = aScope;
        if (allowed && "history".equals(operation)) scopeMatches = historyScope;
        log("permissions", row("operation", operation, "actor", actor, "spaceId", space, "path", path,
                "expected", expected, "status", actual, "statusMatches", actual == expected,
                "scopeMatches", scopeMatches, "response", response, "capturedPrompt", prompt, "exception", error));
        return response;
    }
}

