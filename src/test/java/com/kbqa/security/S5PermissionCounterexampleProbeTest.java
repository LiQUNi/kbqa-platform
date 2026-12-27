package com.kbqa.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.kb.KnowledgeBaseController;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.PermissionService;
import com.kbqa.kb.entity.KnowledgeSpace;
import com.kbqa.kb.entity.SpaceMember;
import com.kbqa.kb.repository.KnowledgeSpaceRepository;
import com.kbqa.kb.repository.SpaceMemberRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * S5 反例翻转：D-06 收紧后，public+denied、denied 发现、未知文档泄漏三个反例必须被拦住。
 *
 * <p>改造前证据保留在 evidence/s5-a/counterexamples-before.json；本类只断言修复后的行为。
 */
class S5PermissionCounterexampleProbeTest {

    private static final List<Map<String, Object>> OBSERVATIONS = new ArrayList<>();

    @AfterAll
    static void writeEvidence() throws java.io.IOException {
        String dir = System.getProperty("s5.evidence");
        if (dir == null) return;
        Path path = Path.of(dir);
        Files.createDirectories(path);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "s5-counterexamples-after");
        payload.put("observations", OBSERVATIONS);
        Files.writeString(path.resolve("counterexamples-after.json"),
                new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(payload),
                StandardCharsets.UTF_8);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void deniedMemberOfPublicSpaceIsBlocked() {
        KnowledgeSpace space = new KnowledgeSpace("Public", "test");
        space.setVisibility("public");
        ReflectionTestUtils.setField(space, "id", "space-1");
        PermissionService service = permissionService(space, new SpaceMember("space-1", "user-1", "denied"));

        assertThat(service.canRead("space-1", "user-1")).isFalse();
        assertThat(service.canDiscover("space-1", "user-1")).isFalse();

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", "public+denied");
        row.put("canRead", service.canRead("space-1", "user-1"));
        row.put("canDiscover", service.canDiscover("space-1", "user-1"));
        OBSERVATIONS.add(row);
    }

    @Test
    void deniedMemberCannotDiscoverSpace() {
        KnowledgeSpace space = new KnowledgeSpace("Team", "test");
        space.setVisibility("team");
        ReflectionTestUtils.setField(space, "id", "space-1");
        PermissionService service = permissionService(space, new SpaceMember("space-1", "user-1", "denied"));

        assertThat(service.canDiscover("space-1", "user-1")).isFalse();

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", "denied-discover");
        row.put("canDiscover", service.canDiscover("space-1", "user-1"));
        OBSERVATIONS.add(row);
    }

    @Test
    void unknownDocumentIsUniformForbidden() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user-1", "n/a", List.of()));
        KnowledgeBaseService kbService = mock(KnowledgeBaseService.class);
        when(kbService.findDocumentSpaceId("doc-missing")).thenReturn(Optional.empty());
        KnowledgeBaseController controller = new KnowledgeBaseController(kbService,
                mock(PermissionService.class), mock(com.kbqa.audit.SecurityAuditService.class));

        assertThatThrownBy(() -> controller.getVersions("doc-missing"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode())
                        .isEqualTo(HttpStatus.FORBIDDEN))
                .hasMessageContaining("无权访问该文档");

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", "unknown-document");
        row.put("status", 403);
        row.put("message", "无权访问该文档");
        OBSERVATIONS.add(row);
    }

    private PermissionService permissionService(KnowledgeSpace space, SpaceMember member) {
        KnowledgeSpaceRepository spaceRepo = mock(KnowledgeSpaceRepository.class);
        SpaceMemberRepository memberRepo = mock(SpaceMemberRepository.class);
        when(spaceRepo.findById(any())).thenReturn(Optional.of(space));
        when(memberRepo.findBySpaceIdAndUserId(any(), any())).thenReturn(Optional.ofNullable(member));
        return new PermissionService(spaceRepo, memberRepo);
    }
}
