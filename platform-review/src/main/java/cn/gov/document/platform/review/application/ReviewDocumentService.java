package cn.gov.document.platform.review.application;

import cn.gov.document.platform.common.context.RequestContext;
import cn.gov.document.platform.common.error.BusinessException;
import cn.gov.document.platform.common.storage.ObjectStorage;
import cn.gov.document.platform.document.api.DocumentDtos;
import cn.gov.document.platform.document.application.DocumentService;
import cn.gov.document.platform.review.domain.ReviewIssueEntity;
import cn.gov.document.platform.review.domain.ReviewTaskEntity;
import cn.gov.document.platform.review.persistence.ReviewIssueMapper;
import cn.gov.document.platform.review.persistence.ReviewTaskMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.apache.xmlbeans.XmlCursor;
import org.apache.poi.xwpf.usermodel.XWPFComment;
import org.apache.poi.xwpf.usermodel.XWPFComments;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTMarkupRange;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTP;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReviewDocumentService {
    public record Block(
            String anchor,
            String kind,
            int paragraphNumber,
            String originalText,
            String currentText,
            boolean locked,
            BlockStyle style) {}

    public record BlockStyle(
            String alignment,
            int firstLineTwips,
            int leftTwips,
            int beforeTwips,
            int afterTwips,
            String fontFamily,
            int fontPt,
            boolean bold,
            boolean italic,
            String color) {}

    public record Content(
            String sourceSystem,
            String title,
            int reviewVersion,
            int currentVersion,
            boolean needsReview,
            List<Block> blocks) {}

    public record EditRequest(String anchor, String text, Integer expectedVersion) {}

    private final ReviewTaskMapper tasks;
    private final DocumentService documents;
    private final ObjectStorage storage;
    private final ReviewIssueMapper issues;

    public ReviewDocumentService(
            ReviewTaskMapper tasks, DocumentService documents, ObjectStorage storage, ReviewIssueMapper issues) {
        this.issues = issues;
        this.tasks = tasks;
        this.documents = documents;
        this.storage = storage;
    }

    public Content content(String taskId) {
        ReviewTaskEntity task = require(taskId);
        if ("upload".equals(task.getSourceSystem())) return uploadedContent(task);
        if (task.getWritingTaskId() == null) throw BusinessException.unprocessable("该审校记录没有可编辑的原文");
        DocumentDtos.DocumentResponse current = documents.get(task.getWritingTaskId());
        int reviewed = task.getDocumentVersion() == null ? current.currentVersion() : task.getDocumentVersion();
        DocumentDtos.DocumentResponse snapshot = documents.version(task.getWritingTaskId(), reviewed);
        List<Block> blocks = new ArrayList<>();
        blocks.add(new Block(
                "title",
                "title",
                0,
                task.getReviewTitle() == null ? snapshot.title() : task.getReviewTitle(),
                current.title(),
                false,
                null));
        for (var old : snapshot.paragraphs()) {
            var now = current.paragraphs().stream()
                    .filter(p -> p.paragraphOrder() == old.paragraphOrder())
                    .findFirst()
                    .orElse(null);
            blocks.add(new Block(
                    "paragraph-" + old.paragraphOrder(),
                    "paragraph",
                    old.paragraphOrder(),
                    old.plainText(),
                    now == null ? old.plainText() : now.plainText(),
                    now == null || now.locked(),
                    null));
        }
        return new Content(
                task.getSourceSystem(),
                current.title(),
                reviewed,
                current.currentVersion(),
                current.currentVersion() != reviewed,
                blocks);
    }

    @Transactional
    public Content edit(String taskId, EditRequest edit) {
        ReviewTaskEntity task = require(taskId);
        if (edit == null || edit.anchor() == null || edit.text() == null || edit.expectedVersion() == null)
            throw BusinessException.unprocessable("请提供定位、修改内容和当前版本");
        if (edit.text().isBlank() || edit.text().length() > 30000)
            throw BusinessException.unprocessable("修改内容不能为空，且不能超过 30000 字");
        if ("upload".equals(task.getSourceSystem())) return editUpload(task, edit);
        String writingId = task.getWritingTaskId();
        if (writingId == null) throw BusinessException.unprocessable("该审校记录没有可编辑的原文");
        var current = documents.get(writingId);
        if (current.currentVersion() != edit.expectedVersion()) throw BusinessException.conflict("原文已有新版本，请刷新后重试");
        if ("title".equals(edit.anchor())) {
            documents.renameForReview(writingId, edit.text().trim());
        } else {
            int order = paragraphOrder(edit.anchor());
            var paragraph = current.paragraphs().stream()
                    .filter(p -> p.paragraphOrder() == order)
                    .findFirst()
                    .orElseThrow(() -> BusinessException.notFound("段落不存在，请刷新原文"));
            if (paragraph.locked()) throw BusinessException.conflict("该段落已锁定");
            if (!Objects.equals(paragraph.plainText(), edit.text()))
                documents.updateParagraph(
                        writingId,
                        paragraph.id(),
                        new DocumentDtos.UpdateParagraphRequest(edit.text(), paragraph.lockVersion(), "审校中修改原文"));
        }
        return content(taskId);
    }

    public byte[] download(String taskId) {
        ReviewTaskEntity task = require(taskId);
        if (!"upload".equals(task.getSourceSystem())) throw BusinessException.unprocessable("智能写作文稿请在正文工作区导出 DOCX");
        return storage.read(task.getEditedFileId() == null ? task.getDocumentFileId() : task.getEditedFileId());
    }

    public byte[] annotated(String taskId) {
        ReviewTaskEntity task = require(taskId);
        if (!"upload".equals(task.getSourceSystem())) throw BusinessException.unprocessable("仅上传的 DOCX 支持批注回写");
        List<ReviewIssueEntity> open = issues.selectList(new LambdaQueryWrapper<ReviewIssueEntity>()
                        .eq(ReviewIssueEntity::getReviewTaskId, taskId)
                        .orderByAsc(ReviewIssueEntity::getIssueNumber))
                .stream()
                .filter(i -> !List.of("已采纳", "已忽略", "已修改").contains(i.getProcessingStatus()))
                .toList();
        byte[] source = download(taskId);
        try (XWPFDocument word = new XWPFDocument(new ByteArrayInputStream(source));
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            List<DocxBlock> blocks = blocks(word);
            XWPFComments comments = word.getDocComments() == null ? word.createComments() : word.getDocComments();
            long nextId = comments.getComments().stream()
                    .map(c -> c.getCtComment().getId())
                    .filter(Objects::nonNull)
                    .mapToLong(BigInteger::longValue)
                    .max()
                    .orElse(-1) + 1;
            for (ReviewIssueEntity issue : open) {
                XWPFParagraph target = commentTarget(blocks, issue);
                if (target == null) continue;
                BigInteger id = BigInteger.valueOf(nextId++);
                CTP ctp = target.getCTP();
                CTMarkupRange start = ctp.addNewCommentRangeStart();
                start.setId(id);
                try (XmlCursor from = start.newCursor(); XmlCursor to = ctp.newCursor()) {
                    boolean found = to.toFirstChild();
                    if (found && "pPr".equals(to.getName().getLocalPart())) found = to.toNextSibling();
                    if (found && !to.isAtSamePositionAs(from)) from.moveXml(to);
                }
                ctp.addNewCommentRangeEnd().setId(id);
                target.createRun().getCTR().addNewCommentReference().setId(id);
                XWPFComment comment = comments.createComment(id);
                comment.setAuthor("智能审校");
                comment.setInitials("AI");
                comment.createParagraph().createRun().setText(commentText(issue));
            }
            word.write(output);
            return output.toByteArray();
        } catch (IOException e) {
            throw BusinessException.unprocessable("DOCX 文件无法写入批注");
        }
    }

    private static XWPFParagraph commentTarget(List<DocxBlock> blocks, ReviewIssueEntity issue) {
        String original = issue.getOriginalText() == null ? "" : issue.getOriginalText();
        boolean layout = "格式与版式".equals(issue.getIssueCategory())
                || (issue.getDetectionMethod() != null && issue.getDetectionMethod().startsWith("格式解析-"));
        DocxBlock found = null;
        if (!layout && issue.getParagraphNumber() != null) {
            found = blocks.stream()
                    .filter(b -> !"head".equals(b.kind) && b.paragraphNumber == issue.getParagraphNumber())
                    .filter(b -> original.isBlank() || b.text.contains(original))
                    .findFirst()
                    .orElse(null);
        }
        if (found == null && !original.isBlank())
            found = blocks.stream().filter(b -> b.text.contains(original)).findFirst().orElse(null);
        if (found == null)
            found = blocks.stream()
                    .filter(b -> "title".equals(b.kind))
                    .findFirst()
                    .orElse(blocks.stream().filter(b -> !b.paragraphs.isEmpty()).findFirst().orElse(null));
        if (found == null) return null;
        if (!found.paragraphs.isEmpty()) return found.paragraphs.get(0);
        if (found.row == null || found.row.getTableCells().isEmpty()) return null;
        var cell = found.row.getCell(0);
        return cell.getParagraphs().isEmpty() ? cell.addParagraph() : cell.getParagraphs().get(0);
    }

    private static String commentText(ReviewIssueEntity issue) {
        StringBuilder text = new StringBuilder()
                .append(issue.getIssueNumber()).append("［").append(issue.getRiskLevel()).append("／")
                .append(issue.getIssueCategory()).append("］");
        if (issue.getIssueExplanation() != null) text.append(issue.getIssueExplanation());
        if (issue.getOriginalText() != null && !issue.getOriginalText().isBlank())
            text.append(" 原文：“").append(issue.getOriginalText()).append("”。");
        if (issue.getSuggestedFix() != null && !issue.getSuggestedFix().isBlank())
            text.append(" 建议：“").append(issue.getSuggestedFix()).append("”。");
        if (issue.getRuleBasis() != null && !issue.getRuleBasis().isBlank())
            text.append(" 依据：").append(issue.getRuleBasis()).append("。");
        return text.append(" 结果由系统生成，请人工复核。").toString();
    }

    private Content uploadedContent(ReviewTaskEntity task) {
        List<DocxBlock> old = readBlocks(storage.read(task.getDocumentFileId()));
        List<DocxBlock> latest =
                task.getEditedFileId() == null ? old : readBlocks(storage.read(task.getEditedFileId()));
        List<Block> blocks = new ArrayList<>();
        for (DocxBlock original : old) {
            DocxBlock now = latest.stream()
                    .filter(b -> b.anchor.equals(original.anchor))
                    .findFirst()
                    .orElse(null);
            blocks.add(new Block(
                    original.anchor,
                    original.kind,
                    original.paragraphNumber,
                    original.text,
                    now == null ? original.text : now.text,
                    now == null,
                    now == null ? original.style : now.style));
        }
        int version = task.getEditVersion() == null ? 0 : task.getEditVersion();
        String title = blocks.stream()
                .filter(b -> "title".equals(b.kind()))
                .map(Block::currentText)
                .findFirst()
                .orElse(task.getReviewTitle() == null ? task.getSourceFileName() : task.getReviewTitle());
        return new Content("upload", title, 0, version, version > 0, blocks);
    }

    private Content editUpload(ReviewTaskEntity task, EditRequest edit) {
        int version = task.getEditVersion() == null ? 0 : task.getEditVersion();
        if (version != edit.expectedVersion()) throw BusinessException.conflict("文件已有新版本，请刷新后重试");
        byte[] source =
                storage.read(task.getEditedFileId() == null ? task.getDocumentFileId() : task.getEditedFileId());
        try (XWPFDocument word = new XWPFDocument(new ByteArrayInputStream(source));
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            List<DocxBlock> blocks = blocks(word);
            DocxBlock target = blocks.stream()
                    .filter(b -> b.anchor.equals(edit.anchor()))
                    .findFirst()
                    .orElseThrow(() -> BusinessException.notFound("原文位置不存在，请刷新后重试"));
            if (!target.paragraphs.isEmpty()) {
                replaceText(target.paragraphs.get(0), edit.text());
                for (int i = 1; i < target.paragraphs.size(); i++) replaceText(target.paragraphs.get(i), "");
            } else {
                String[] cells = edit.text().split("\\t", -1);
                if (cells.length != target.row.getTableCells().size())
                    throw BusinessException.unprocessable("表格行应保留原有列数，请用 Tab 分隔单元格");
                for (int i = 0; i < cells.length; i++) {
                    var cell = target.row.getCell(i);
                    if (cell.getParagraphs().isEmpty()) cell.addParagraph();
                    replaceText(cell.getParagraphs().get(0), cells[i]);
                    for (int j = 1; j < cell.getParagraphs().size(); j++)
                        replaceText(cell.getParagraphs().get(j), "");
                }
            }
            word.write(output);
            int next = version + 1;
            String key = RequestContext.tenantId() + "/review-edits/" + task.getId() + "/v" + next + "-"
                    + java.util.UUID.randomUUID() + ".docx";
            storage.put(
                    key,
                    output.toByteArray(),
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
            task.setEditedFileId(key);
            task.setEditVersion(next);
            if (tasks.updateById(task) != 1) throw BusinessException.conflict("文件已被其他人修改，请刷新后重试");
            return content(task.getId());
        } catch (IOException e) {
            throw BusinessException.unprocessable("DOCX 文件无法编辑");
        }
    }

    private static void replaceText(XWPFParagraph paragraph, String text) {
        List<XWPFRun> runs = paragraph.getRuns();
        if (runs.isEmpty()) {
            paragraph.createRun().setText(text);
            return;
        }
        String old = paragraph.getText();
        List<String> chunks = runs.stream()
                .map(run -> run.getText(0) == null ? "" : run.getText(0))
                .toList();
        if (chunks.stream().allMatch(value -> !value.isEmpty())
                && runs.stream().allMatch(run -> run.getCTR().sizeOfTArray() == 1)
                && String.join("", chunks).equals(old)) {
            int prefix = 0;
            while (prefix < old.length() && prefix < text.length() && old.charAt(prefix) == text.charAt(prefix))
                prefix++;
            int suffix = 0;
            while (suffix < old.length() - prefix
                    && suffix < text.length() - prefix
                    && old.charAt(old.length() - 1 - suffix) == text.charAt(text.length() - 1 - suffix)) suffix++;
            int end = old.length() - suffix;
            String inserted = text.substring(prefix, text.length() - suffix);
            int position = 0;
            boolean insertedOnce = false;
            for (int i = 0; i < runs.size(); i++) {
                String chunk = chunks.get(i);
                int next = position + chunk.length();
                String before =
                        position < prefix ? chunk.substring(0, Math.min(chunk.length(), prefix - position)) : "";
                String after = next > end ? chunk.substring(Math.max(0, end - position)) : "";
                if (!insertedOnce && (next > prefix || i == runs.size() - 1)) {
                    before += inserted;
                    insertedOnce = true;
                }
                runs.get(i).setText(before + after, 0);
                position = next;
            }
            return;
        }
        // 包含复杂域、换行或特殊 XML 的段落无法按 run 定位，保留段落属性和首个 run 的样式。
        runs.get(0).setText(text, 0);
        for (int i = 1; i < runs.size(); i++) runs.get(i).setText("", 0);
    }

    private record DocxBlock(
            String anchor,
            String kind,
            int paragraphNumber,
            String text,
            List<XWPFParagraph> paragraphs,
            XWPFTableRow row,
            BlockStyle style) {}

    private static List<DocxBlock> readBlocks(byte[] bytes) {
        try (XWPFDocument word = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            return blocks(word).stream()
                    .map(b -> new DocxBlock(b.anchor, b.kind, b.paragraphNumber, b.text, List.of(), null, b.style))
                    .toList();
        } catch (IOException e) {
            throw BusinessException.unprocessable("DOCX 文件无法读取");
        }
    }

    // 展示采用 DOCX 原始顺序；段落编号仍与审校引擎的“正文段落、表格行”顺序一致。
    private static List<DocxBlock> blocks(XWPFDocument word) {
        return DocxUnits.read(word).stream()
                .map(u -> new DocxBlock(
                        u.anchor(),
                        u.kind(),
                        u.number(),
                        u.text(),
                        u.paragraphs(),
                        u.row(),
                        u.paragraphs().isEmpty() ? null : style(u.paragraphs().get(0))))
                .toList();
    }

    private static BlockStyle style(XWPFParagraph paragraph) {
        XWPFRun run = paragraph.getRuns().stream()
                .filter(item -> item.getText(0) != null && !item.getText(0).isBlank())
                .findFirst()
                .orElse(null);
        String alignment = paragraph.getAlignment() == null
                ? "LEFT"
                : paragraph.getAlignment().name();
        return new BlockStyle(
                alignment,
                paragraph.getIndentationFirstLine(),
                paragraph.getIndentationLeft(),
                paragraph.getSpacingBefore(),
                paragraph.getSpacingAfter(),
                run == null ? null : run.getFontFamily(),
                run == null ? 0 : run.getFontSize(),
                run != null && run.isBold(),
                run != null && run.isItalic(),
                run == null ? null : run.getColor());
    }

    private static int paragraphOrder(String anchor) {
        if (anchor == null || !anchor.startsWith("paragraph-")) throw BusinessException.unprocessable("原文定位无效");
        try {
            return Integer.parseInt(anchor.substring("paragraph-".length()));
        } catch (NumberFormatException e) {
            throw BusinessException.unprocessable("原文定位无效");
        }
    }

    private ReviewTaskEntity require(String taskId) {
        ReviewTaskEntity task = tasks.selectById(taskId);
        if (task == null) throw BusinessException.notFound("审校记录不存在");
        return task;
    }
}
