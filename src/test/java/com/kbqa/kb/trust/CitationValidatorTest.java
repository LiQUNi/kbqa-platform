package com.kbqa.kb.trust;

import com.kbqa.kb.ChunkEligibility;
import com.kbqa.kb.PermissionService;
import com.kbqa.kb.RetrievedChunk;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.repository.ChunkRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CitationValidatorTest {

    private ChunkRepository chunkRepo;
    private ChunkEligibility eligibility;
    private PermissionService permissions;
    private CitationValidator validator;

    @BeforeEach
    void setUp() {
        chunkRepo = mock(ChunkRepository.class);
        eligibility = mock(ChunkEligibility.class);
        permissions = mock(PermissionService.class);
        validator = new CitationValidator(chunkRepo, eligibility, permissions);
        when(permissions.canRead("space-1", "user-1")).thenReturn(true);
    }

    @Test
    void validCurrentChunkWithPermissionPasses() {
        Chunk stored = chunk("chunk-1", "ver-1", "doc-1", "space-1");
        when(chunkRepo.findById("chunk-1")).thenReturn(Optional.of(stored));
        when(eligibility.isCurrent(stored, "space-1")).thenReturn(true);

        CitationValidation result = validator.validateForUser("space-1", "user-1", retrieved(stored));

        assertThat(result.valid()).isTrue();
        assertThat(result.validation()).isEqualTo(CitationValidation.PASS);
        assertThat(result.failureCode()).isNull();
    }

    @Test
    void missingChunkFailsClosed() {
        when(chunkRepo.findById("chunk-x")).thenReturn(Optional.empty());

        CitationValidation result = validator.validateForUser("space-1", "user-1", retrieved(chunk("chunk-x", "ver-1", "doc-1", "space-1")));

        assertThat(result.valid()).isFalse();
        assertThat(result.failureCode()).isEqualTo(ClaimEdge.FAIL_CHUNK_NOT_FOUND);
    }

    @Test
    void spaceMismatchFails() {
        Chunk stored = chunk("chunk-1", "ver-1", "doc-1", "space-other");
        when(chunkRepo.findById("chunk-1")).thenReturn(Optional.of(stored));

        CitationValidation result = validator.validateForUser("space-1", "user-1", retrieved(stored));

        assertThat(result.valid()).isFalse();
        assertThat(result.failureCode()).isEqualTo(ClaimEdge.FAIL_SPACE_MISMATCH);
    }

    @Test
    void staleVersionFails() {
        Chunk stored = chunk("chunk-1", "ver-old", "doc-1", "space-1");
        when(chunkRepo.findById("chunk-1")).thenReturn(Optional.of(stored));
        when(eligibility.isCurrent(stored, "space-1")).thenReturn(false);

        CitationValidation result = validator.validateForUser("space-1", "user-1", retrieved(stored));

        assertThat(result.valid()).isFalse();
        assertThat(result.failureCode()).isEqualTo(ClaimEdge.FAIL_VERSION_NOT_CURRENT);
        assertThat(result.versionId()).isEqualTo("ver-old");
    }

    @Test
    void readPermissionIsRecheckedForCitationDetails() {
        Chunk stored = chunk("chunk-1", "ver-1", "doc-1", "space-1");
        when(chunkRepo.findById("chunk-1")).thenReturn(Optional.of(stored));
        when(eligibility.isCurrent(stored, "space-1")).thenReturn(true);
        when(permissions.canRead("space-1", "intruder")).thenReturn(false);

        CitationValidation result = validator.validateForUser("space-1", "intruder", retrieved(stored));

        assertThat(result.valid()).isFalse();
        assertThat(result.failureCode()).isEqualTo(AnswerStatus.REASON_PERMISSION_DENIED);
    }

    private static RetrievedChunk retrieved(Chunk chunk) {
        return RetrievedChunk.fromDatabase(chunk, 0.5);
    }

    private static Chunk chunk(String id, String versionId, String documentId, String spaceId) {
        Chunk chunk = new Chunk(versionId, spaceId, documentId, "内容", 0);
        ReflectionTestUtils.setField(chunk, "id", id);
        return chunk;
    }
}
