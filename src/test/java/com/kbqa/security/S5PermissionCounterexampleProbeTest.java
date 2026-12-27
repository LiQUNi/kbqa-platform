package com.kbqa.security;

import com.kbqa.kb.KnowledgeBaseController;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.PermissionService;
import com.kbqa.kb.entity.KnowledgeSpace;
import com.kbqa.kb.entity.SpaceMember;
import com.kbqa.kb.repository.KnowledgeSpaceRepository;
import com.kbqa.kb.repository.SpaceMemberRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * S5-A 反例探针：记录 D-06 收紧之前的真实行为（不修产品代码）。
 *
 * <p>三个反例：
 * <ol>
 *   <li>public 空间里被显式 denied 的成员仍可读；</li>
 *   <li>被 denied 的成员仍可在空间列表中“发现”该空间；</li>
 *   <li>直接传不存在的 documentId 时抛 IllegalArgumentException（400/500 语义），
 *       与“无权限 403”不一致，可被用来枚举文档是否存在。</li>
 * </ol>
 *
 * <p>修复后（S5-B）本类断言翻转。修复前证据见 evidence/s5-a/counterexamples-before.json。
 */
class S5PermissionCounterexampleProbeTest {

    private static final java.util.List<java.util.Map<String, Object>> OBSERVATIONS = new java.util.ArrayList<>();

    @org.junit.jupiter.api.AfterAll
    static void writeEvidence() throws java.io.IOException {
        String dir = System.getProperty("s5.evidence");
        if (dir == null) return;
        java.nio.file.Path path = java.nio.file.Path.of(dir);
        java.nio.file.Files.createDirectories(path);
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("kind", "s5-counterexamples-before");
        payload.put("observations", OBSERVATIONS);
        java.nio.file.Files.writeString(path.resolve("counterexamples-before.json"),
                new com.fasterxml.jackson.databind.ObjectMapper()
                        .writerWithDefaultPrettyPrinter().writeValueAsString(payload),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    private PermissionService permissionService(KnowledgeSpace space, SpaceMember member) {
        KnowledgeSpaceRepository spaceRepo = mock(KnowledgeSpaceRepository.class);
        SpaceMemberRepository memberRepo = mock(SpaceMemberRepository.class);
        when(spaceRepo.findById(any())).thenReturn(Optional.of(space));
        when(memberRepo.findBySpaceIdAndUserId(any(), any())).thenReturn(Optional.ofNullable(member));
        return new PermissionService(spaceRepo, memberRepo);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void deniedMemberOfPublicSpaceCanStillReadBeforeFix() {
        KnowledgeSpace space = new KnowledgeSpace("Public", "test");
        space.setVisibility("public");
        ReflectionTestUtils.setField(space, "id", "space-1");
        SpaceMember denied = new SpaceMember("space-1", "user-1", "denied");

        PermissionService service = permissionService(space, denied);

        assertThat(service.canRead("space-1", "user-1"))
                .as("改造前：public 先于 denied 判断，被拒绝的成员仍可读")
                .isTrue();
        assertThat(service.canDiscover("space-1", "user-1")).isTrue();
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("case", "public+denied");
        row.put("canRead", service.canRead("space-1", "user-1"));
        row.put("canDiscover", service.canDiscover("space-1", "user-1"));
        OBSERVATIONS.add(row);
    }

    @Test
    void deniedMemberCanStillDiscoverSpaceBeforeFix() {
        KnowledgeSpace space = new KnowledgeSpace("Team", "test");
        space.setVisibility("team");
        ReflectionTestUtils.setField(space, "id", "space-1");
        SpaceMember denied = new SpaceMember("space-1", "user-1", "denied");

        PermissionService service = permissionService(space, denied);

        assertThat(service.canDiscover("space-1", "user-1"))
                .as("改造前：只要存在成员记录就能发现空间，denied 也算")
                .isTrue();
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("case", "denied-discover");
        row.put("canDiscover", service.canDiscover("space-1", "user-1"));
        OBSERVATIONS.add(row);
    }

    @Test
    void unknownDocumentLeaksExistenceThroughIllegalArgument() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user-1", "n/a", List.of()));
        KnowledgeBaseService kbService = mock(KnowledgeBaseService.class);
        when(kbService.getDocumentSpaceId("doc-missing"))
                .thenThrow(new IllegalArgumentException("文档不存在: doc-missing"));
        KnowledgeBaseController controller = new KnowledgeBaseController(kbService, mock(PermissionService.class));

        assertThatThrownBy(() -> controller.getVersions("doc-missing"))
                .as("改造前：不存在文档抛 IllegalArgumentException（与无权限 403 不一致）")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("文档不存在");
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("case", "unknown-document");
        row.put("exception", "IllegalArgumentException");
        row.put("message", "文档不存在: doc-missing");
        OBSERVATIONS.add(row);
    }
}
