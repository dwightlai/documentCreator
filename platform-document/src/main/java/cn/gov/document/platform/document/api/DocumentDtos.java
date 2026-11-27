package cn.gov.document.platform.document.api;

import cn.gov.document.platform.document.application.RichContent;
import cn.gov.document.platform.document.domain.DocumentEntity;
import cn.gov.document.platform.document.domain.DocumentParagraphEntity;
import cn.gov.document.platform.document.domain.DocumentVersionEntity;
import cn.gov.document.platform.document.domain.GenerationRecordEntity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;

public final class DocumentDtos {
    private DocumentDtos() {}

    public record GenerateSectionRequest(@NotBlank String outlineNodeId, @Size(max = 1000) String instruction) {}

    public record RebuildRequest(boolean confirmed) {}

    public record KnowledgeDraftRequest(@NotBlank String selectionId, @Size(max = 1000) String instruction) {}

    public record KnowledgeDraftResponse(String text, String selectionId, String status) {}

    public record KnowledgeInsertionRequest(
            @NotBlank String selectionId,
            @NotBlank String mode,
            @NotBlank @Size(max = 10000) String text,
            String afterParagraphId,
            boolean confirmed) {}

    public record TransformRequest(
            @NotBlank String paragraphId,
            @Size(max = 1000) String instruction,
            @Min(20) Integer targetWordCount,
            @NotNull Integer lockVersion) {}

    public record UpdateParagraphRequest(
            @NotBlank @Size(max = 30000) String plainText,
            @NotNull Integer lockVersion,
            @Size(max = 500) String changeDescription,
            Integer baseVersion,
            @Size(max = RichContent.MAX_LENGTH) String richContent,
            @Size(max = 20) List<String> adoptedGenerationIds) {
        public UpdateParagraphRequest(String plainText, Integer lockVersion, String changeDescription) {
            this(plainText, lockVersion, changeDescription, null, null, null);
        }
    }

    /**
     * 划词改写：只生成候选、不修改正文。用户采用候选后随段落保存提交 adoptedGenerationIds，段落据此标记为 AI 改写（§33）。
     *
     * @param operation 改写、润色、扩写、缩写
     * @param count 候选数量，1–3 个；相同的候选会去重，实际返回可能更少
     */
    public record SelectionCandidatesRequest(
            @NotBlank String paragraphId,
            @NotBlank @Pattern(regexp = "改写|润色|扩写|缩写") String operation,
            @NotBlank @Size(max = 1000) String selectedText,
            @Size(max = 500) String instruction,
            @Min(1) @Max(3) Integer count) {}

    public record SelectionCandidate(String generationId, String style, String text, String modelVersion) {}

    public record SelectionCandidatesResponse(
            String paragraphId, String operation, String selectedText, List<SelectionCandidate> candidates) {}

    public record VersionProtectionRequest(boolean protectedVersion) {}

    /** 段落编辑租约：持有期间其他用户不能保存该段落。 */
    public record EditLeaseResponse(String paragraphId, String holderId, java.time.Instant expiresAt) {}

    /**
     * @param sourceComments DOCX 中为 AI 参与生成的段落添加来源批注（默认开启）
     * @param aiDisclosure 在正文末尾追加“AI 辅助生成说明”段落（默认关闭，对外发布场景应开启，§33）
     */
    public record ExportRequest(String format, Boolean retainCitations, Boolean sourceComments, Boolean aiDisclosure) {
        public ExportRequest(String format, Boolean retainCitations) {
            this(format, retainCitations, null, null);
        }
    }

    public record ParagraphResponse(
            String id,
            String outlineNodeId,
            int paragraphOrder,
            String contentSourceLevel,
            List<String> sourceMaterialIds,
            List<String> sourceKnowledgeIds,
            boolean locked,
            String plainText,
            int lockVersion,
            String contentOrigin,
            String richContent) {
        static ParagraphResponse from(DocumentParagraphEntity entity) {
            return new ParagraphResponse(
                    entity.getId(),
                    entity.getOutlineNodeId(),
                    entity.getParagraphOrder(),
                    entity.getContentSourceLevel(),
                    parseIds(entity.getSourceMaterialIds()),
                    parseIds(entity.getSourceKnowledgeIds()),
                    Boolean.TRUE.equals(entity.getIsLocked()),
                    entity.getPlainText(),
                    entity.getLockVersion(),
                    entity.getContentOrigin(),
                    entity.getRichContent());
        }
    }

    public record VersionResponse(
            int versionNumber,
            String versionType,
            String changeSource,
            String changeDescription,
            int wordCount,
            OffsetDateTime createdAt,
            boolean retained,
            boolean protectedVersion,
            boolean contentPurged) {
        public static VersionResponse from(DocumentVersionEntity entity) {
            return new VersionResponse(
                    entity.getVersionNumber(),
                    entity.getVersionType(),
                    entity.getChangeSource(),
                    entity.getChangeDescription(),
                    entity.getWordCount(),
                    entity.getCreatedAt(),
                    !Boolean.FALSE.equals(entity.getIsRetained()),
                    Boolean.TRUE.equals(entity.getIsProtected()),
                    entity.getContentPurgedAt() != null);
        }
    }

    public record GenerationRecordResponse(
            String id,
            String taskId,
            String documentId,
            String paragraphId,
            String generationType,
            String promptTemplateId,
            int promptTemplateVersion,
            String modelConfigId,
            String modelVersion,
            Integer materialSnapshotVersion,
            String inputContextHash,
            String outputHash,
            int durationMs,
            int tokenCountInput,
            int tokenCountOutput,
            boolean streaming,
            int retryCount,
            OffsetDateTime createdAt) {
        public static GenerationRecordResponse from(GenerationRecordEntity e) {
            return new GenerationRecordResponse(
                    e.getId(),
                    e.getTaskId(),
                    e.getDocumentId(),
                    e.getParagraphId(),
                    e.getGenerationType(),
                    e.getPromptTemplateId(),
                    e.getPromptTemplateVersion(),
                    e.getModelConfigId(),
                    e.getModelVersion(),
                    e.getMaterialSnapshotVersion(),
                    e.getInputContextHash(),
                    e.getOutputHash(),
                    e.getDurationMs(),
                    e.getTokenCountInput(),
                    e.getTokenCountOutput(),
                    Boolean.TRUE.equals(e.getIsStreaming()),
                    e.getRetryCount(),
                    e.getCreatedAt());
        }
    }

    public record DocumentResponse(
            String id,
            String taskId,
            String title,
            String contentType,
            int totalWordCount,
            String securityLevel,
            int currentVersion,
            String status,
            List<ParagraphResponse> paragraphs,
            OffsetDateTime updatedAt) {
        public static DocumentResponse from(DocumentEntity entity, List<DocumentParagraphEntity> paragraphs) {
            return new DocumentResponse(
                    entity.getId(),
                    entity.getTaskId(),
                    entity.getTitle(),
                    entity.getContentType(),
                    entity.getTotalWordCount(),
                    entity.getSecurityLevel(),
                    entity.getCurrentVersion(),
                    entity.getStatus(),
                    paragraphs.stream().map(ParagraphResponse::from).toList(),
                    entity.getUpdatedAt());
        }
    }

    public record SummaryResponse(String brief, List<String> points, String modelVersion) {}

    public record SummaryInsertRequest(@NotBlank @Size(max = 4000) String text) {}

    public record AssistPreviewRequest(
            @NotBlank @Pattern(regexp = "润色|扩写|风格") String operation,
            @NotBlank @Pattern(regexp = "本节|全文") String scope,
            String outlineNodeId,
            @Pattern(regexp = "正式公文|简洁精炼|汇报口吻|讲话口吻|简报信息") String style) {
        public AssistPreviewRequest(String operation, String scope, String outlineNodeId) {
            this(operation, scope, outlineNodeId, null);
        }
    }

    public record AssistProposal(String paragraphId, int order, String original, String proposed) {}

    public record AssistPreviewResponse(
            String operation, String scope, List<AssistProposal> proposals, boolean truncated) {}

    public record AssistApplyItem(@NotBlank String paragraphId, @NotBlank @Size(max = 30000) String text) {}

    public record AssistApplyRequest(@NotNull @Size(min = 1, max = 20) @Valid List<AssistApplyItem> items) {}

    public record FormatChange(String paragraphId, int order, String original, String proposed, String reason) {}

    public record FormatPreviewResponse(List<FormatChange> changes) {}

    public record OpenWritingRequest(
            @Size(max = 64) String taskId,
            @Size(max = 20000) String text,
            @Pattern(regexp = "本节|全文") String scope,
            @Size(max = 64) String outlineNodeId) {}

    private static List<String> parseIds(String value) {
        if (value == null || value.isBlank() || "[]".equals(value)) return List.of();
        return java.util.Arrays.stream(value.replace("[", "")
                        .replace("]", "")
                        .replace("\"", "")
                        .split(","))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toList();
    }
}
