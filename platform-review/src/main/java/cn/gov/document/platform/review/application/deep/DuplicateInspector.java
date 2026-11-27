package cn.gov.document.platform.review.application.deep;

import cn.gov.document.platform.document.domain.DocumentParagraphEntity;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** L6 重复内容检查：整段重复与跨段重复语句。只比对文稿内部，不与其他公文比对。 */
public class DuplicateInspector {
    private static final String CATEGORY = "逻辑语义";
    private static final String BASIS = "文稿内部重复内容检查";
    private static final int MIN_PARAGRAPH = 20;
    private static final int MIN_SENTENCE = 15;
    private static final Pattern LABEL =
            Pattern.compile("^(?:[一二三四五六七八九十]{1,3}、|[（(][一二三四五六七八九十]{1,3}[）)]|\\d{1,2}[.．、](?!\\d))\\s*");
    private static final Pattern SENTENCE = Pattern.compile("[^。；！？]+[。；！？]?");
    private static final Pattern CLAUSE = Pattern.compile("[^，。；！？]+[，。；！？]?");
    private static final Pattern HEADING = Pattern.compile("^[^。；！？]{1,30}[。；！？]");

    public List<Finding> inspect(List<DocumentParagraphEntity> paragraphs) {
        List<Finding> result = new ArrayList<>();
        Map<String, DocumentParagraphEntity> seenParagraphs = new HashMap<>();
        Map<String, DocumentParagraphEntity> seenSentences = new HashMap<>();
        Map<String, DocumentParagraphEntity> seenClauses = new HashMap<>();
        for (DocumentParagraphEntity paragraph : paragraphs) {
            String text = paragraph.getPlainText() == null ? "" : paragraph.getPlainText();
            String stripped = text.strip();
            Matcher label = LABEL.matcher(stripped);
            String body = label.find() ? HEADING.matcher(stripped.substring(label.end())).replaceFirst("") : stripped;
            body = normalize(body);
            if (body.length() >= MIN_PARAGRAPH) {
                DocumentParagraphEntity first = seenParagraphs.putIfAbsent(body, paragraph);
                if (first != null) {
                    result.add(new Finding("L6", paragraph, CATEGORY, "一般", 0, text.length(), text,
                            "本段与第 " + first.getParagraphOrder() + " 段内容重复，请删除或合并。", BASIS, new BigDecimal("0.99")));
                    continue;
                }
            }
            Matcher sentence = SENTENCE.matcher(text);
            while (sentence.find()) {
                if (repeated(seenSentences, paragraph, sentence.group(), sentence.start(), "该句", result)) continue;
                Matcher clause = CLAUSE.matcher(sentence.group());
                while (clause.find())
                    repeated(seenClauses, paragraph, clause.group(), sentence.start() + clause.start(), "该分句", result);
            }
        }
        return result;
    }

    private static boolean repeated(
            Map<String, DocumentParagraphEntity> seen,
            DocumentParagraphEntity paragraph,
            String text,
            int start,
            String unit,
            List<Finding> result) {
        String key = normalize(LABEL.matcher(text.strip()).replaceFirst(""));
        if (key.length() < MIN_SENTENCE) return false;
        DocumentParagraphEntity first = seen.putIfAbsent(key, paragraph);
        if (first == null || first == paragraph) return false;
        result.add(new Finding("L6", paragraph, CATEGORY, "提示", start, start + text.length(), text,
                unit + "与第 " + first.getParagraphOrder() + " 段中的语句重复，请核实是否需要保留。", BASIS, new BigDecimal("0.95")));
        return true;
    }

    private static String normalize(String value) {
        return value.replaceAll("[\\s。；！？，、：:“”\"]", "");
    }
}
