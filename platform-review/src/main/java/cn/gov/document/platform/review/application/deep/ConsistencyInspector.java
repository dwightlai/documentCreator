package cn.gov.document.platform.review.application.deep;

import cn.gov.document.platform.document.domain.DocumentParagraphEntity;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * L5 跨部分一致性核验：附件说明与正文后所附附件的数量、标题，成文日期与版记印发日期、正文期限的先后关系。
 *
 * <p>附件随文另行报送时文稿中没有附件页，此时不比对附件标题。
 */
public class ConsistencyInspector {
    private static final String CATEGORY = "事实数据";
    private static final String BASIS = "正文、附件与版记一致性核验";
    private static final Pattern NOTE = Pattern.compile("^附件[：:]\\s*(.*)$");
    private static final Pattern NOTE_ITEM = Pattern.compile("^(\\d{1,2})[.．、]\\s*(.+)$");
    private static final Pattern MARKER = Pattern.compile("^附\\s*件\\s*(\\d{0,2})$");
    private static final Pattern SIGN_DATE = Pattern.compile("^(\\d{4})\\s*年\\s*(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日$");
    private static final Pattern PRINT_DATE = Pattern.compile("(\\d{4})年(\\d{1,2})月(\\d{1,2})日\\s*印发");
    private static final Pattern DEADLINE =
            Pattern.compile("(?:(\\d{4})年)?(\\d{1,2})月(\\d{1,2})日(?:前|之前|以前)");
    private static final Pattern REQUIRED_ACTION = Pattern.compile("报送|上报|报至|报给|提交|反馈|完成|报");

    public List<Finding> inspect(List<DocumentParagraphEntity> paragraphs) {
        List<Finding> result = new ArrayList<>();
        List<DocumentParagraphEntity> lines = paragraphs.stream()
                .filter(p -> p.getPlainText() != null && !p.getPlainText().isBlank())
                .toList();
        int attachmentStart = lines.size();
        for (int i = 0; i < lines.size(); i++)
            if (MARKER.matcher(text(lines.get(i))).matches()) {
                attachmentStart = i;
                break;
            }
        inspectAttachments(lines, attachmentStart, result);
        inspectDates(lines, attachmentStart, result);
        return result;
    }

    private void inspectAttachments(List<DocumentParagraphEntity> lines, int attachmentStart, List<Finding> result) {
        List<String> names = new ArrayList<>();
        DocumentParagraphEntity note = null;
        for (int i = 0; i < attachmentStart; i++) {
            Matcher m = NOTE.matcher(text(lines.get(i)));
            if (!m.find()) continue;
            note = lines.get(i);
            String first = m.group(1).strip();
            if (!first.isEmpty()) {
                Matcher item = NOTE_ITEM.matcher(first);
                names.add(item.matches() ? item.group(2) : first);
            }
            for (int next = i + 1; next < attachmentStart; next++) {
                Matcher item = NOTE_ITEM.matcher(text(lines.get(next)));
                if (!item.matches()) break;
                names.add(item.group(2));
            }
            break;
        }
        List<DocumentParagraphEntity> markers = new ArrayList<>();
        List<DocumentParagraphEntity> titles = new ArrayList<>();
        for (int i = attachmentStart; i < lines.size(); i++) {
            if (!MARKER.matcher(text(lines.get(i))).matches()) continue;
            markers.add(lines.get(i));
            titles.add(i + 1 < lines.size() && !MARKER.matcher(text(lines.get(i + 1))).matches() ? lines.get(i + 1) : null);
        }
        if (markers.isEmpty()) return;
        if (note == null) {
            DocumentParagraphEntity marker = markers.get(0);
            result.add(finding(marker, -1, text(marker), "一般", "文稿后附有附件，但正文下方没有“附件：”说明，请补充附件名称和序号。"));
            return;
        }
        if (names.size() != markers.size()) {
            result.add(finding(note, -1, text(note), "重要",
                    "附件说明列出 " + names.size() + " 项，文稿后实际附有 " + markers.size() + " 个附件，请核对。"));
        }
        for (int i = 0; i < Math.min(names.size(), titles.size()); i++) {
            DocumentParagraphEntity title = titles.get(i);
            if (title == null) continue;
            String declared = normalize(names.get(i));
            String actual = normalize(text(title));
            if (declared.isEmpty() || actual.isEmpty() || declared.contains(actual) || actual.contains(declared)) continue;
            result.add(finding(title, -1, text(title), "一般",
                    "附件" + (i + 1) + "标题“" + text(title) + "”与附件说明中的名称“" + names.get(i).strip() + "”不一致，请统一。"));
        }
    }

    private void inspectDates(List<DocumentParagraphEntity> lines, int attachmentStart, List<Finding> result) {
        LocalDate signed = null;
        int signedIndex = -1;
        for (int i = 0; i < attachmentStart; i++) {
            Matcher m = SIGN_DATE.matcher(text(lines.get(i)));
            if (!m.matches()) continue;
            LocalDate date = date(m.group(1), m.group(2), m.group(3));
            if (date != null) {
                signed = date;
                signedIndex = i;
            }
        }
        if (signed == null) return;
        for (DocumentParagraphEntity line : lines) {
            Matcher m = PRINT_DATE.matcher(line.getPlainText());
            if (!m.find()) continue;
            LocalDate printed = date(m.group(1), m.group(2), m.group(3));
            if (printed != null && printed.isBefore(signed))
                result.add(finding(line, m.start(), m.group(), "重要",
                        "版记印发日期（" + printed + "）早于成文日期（" + signed + "），请核对。"));
        }
        for (int i = 0; i < signedIndex; i++) {
            DocumentParagraphEntity line = lines.get(i);
            String raw = line.getPlainText();
            Matcher m = DEADLINE.matcher(raw);
            while (m.find()) {
                String before = raw.substring(Math.max(0, m.start() - 8), m.start());
                String after = raw.substring(m.end(), Math.min(raw.length(), m.end() + 15));
                if (before.contains("已") || before.contains("截至") || !REQUIRED_ACTION.matcher(after).find()) continue;
                LocalDate deadline = date(m.group(1) == null ? String.valueOf(signed.getYear()) : m.group(1), m.group(2), m.group(3));
                if (deadline == null || !deadline.isBefore(signed)) continue;
                if (m.group(1) == null && signed.getMonthValue() >= 11 && deadline.getMonthValue() <= 2) continue;
                result.add(finding(line, m.start(), m.group(), "重要",
                        "正文要求的期限（" + deadline + "）早于成文日期（" + signed + "），文件印发时期限已过，请核对。"));
            }
        }
    }

    private static LocalDate date(String y, String m, String d) {
        try {
            return LocalDate.of(Integer.parseInt(y), Integer.parseInt(m), Integer.parseInt(d));
        } catch (DateTimeException | NumberFormatException e) {
            return null;
        }
    }

    private static String normalize(String value) {
        return value.replaceAll("[\\s《》“”\"'（）()：:，,。.；;、]", "");
    }

    private static String text(DocumentParagraphEntity paragraph) {
        return paragraph.getPlainText() == null ? "" : paragraph.getPlainText().strip();
    }

    private static Finding finding(DocumentParagraphEntity paragraph, int start, String original, String risk, String explanation) {
        int from = start >= 0 ? start : Math.max(0, paragraph.getPlainText().indexOf(original));
        return new Finding("L5", paragraph, CATEGORY, risk, from, from + original.length(), original, explanation, BASIS, new BigDecimal("0.90"));
    }
}
