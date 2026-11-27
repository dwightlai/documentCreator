package cn.gov.document.platform.review.application;

import cn.gov.document.platform.review.api.ReviewDtos;
import cn.gov.document.platform.review.domain.ReviewIssueEntity;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 按固定的核稿检查维度汇总问题：每个问题只归入一个维度，未启用的审校层级标为未检查。 */
final class ReviewChecklist {
    private record Dimension(String code, String name, String level, Pattern keywords) {}

    private static final List<Dimension> DIMENSIONS = List.of(
            new Dimension("TITLE", "标题与文种", "L3", Pattern.compile("标题|文种")),
            new Dimension("ADDRESSEE", "主送机关", "L3", Pattern.compile("主送")),
            new Dimension("NUMBERING", "层次序号", "L6", Pattern.compile("层次序|结构层次")),
            new Dimension("DOC_NUMBER", "发文字号", "L4", Pattern.compile("发文字号|DOC_NUMBER|ISSUE-YEAR")),
            new Dimension("SIGNER", "签发人", "L4", Pattern.compile("签发人|SIGNER")),
            new Dimension("DATE", "成文日期", "L4", Pattern.compile("成文日期|DATE_NUMERALS")),
            new Dimension("ATTACHMENT", "附件说明", "L3", Pattern.compile("附件")),
            new Dimension("IMPRINT", "版记与抄送", "L3", Pattern.compile("版记|抄送|印发|IMPRINT|COPY_TO")),
            new Dimension("TONE", "结束语与行文语气", "L3", Pattern.compile("结束语|语气|请示性用语|指令性用语|行文方向")),
            new Dimension("ELEMENTS", "公文要素完整", "L3", Pattern.compile("占位符|要素|PLACEHOLDER")),
            new Dimension("CONSISTENCY", "正文与附件、版记一致", "L5", Pattern.compile("一致性核验")),
            new Dimension("DUPLICATE", "重复内容", "L6", Pattern.compile("重复内容检查")),
            new Dimension("CLASSIFIED", "辅助定密", "L7", Pattern.compile("辅助定密")),
            new Dimension("FACT", "数字与日期一致性", "L5", Pattern.compile("确定性计算|合计|总数|百分比|增减|数值|日期")),
            new Dimension("EVIDENCE", "引用依据与时效", "L5", Pattern.compile("依据核验|引用|废止|失效|有效期|现行有效|来源")),
            new Dimension("POLICY", "政策表述", "L2", Pattern.compile("政策表述|提法|政策用语")),
            new Dimension("LANGUAGE", "用字用词与标点", "L1", Pattern.compile("错别字|用字|用词|标点|规范用法|词库")),
            new Dimension("SAFETY", "敏感与内容安全", "L7", Pattern.compile("敏感|内容安全|涉密|泄密")),
            new Dimension("LOGIC", "逻辑与语义", "L6", Pattern.compile("逻辑|矛盾|因果")),
            new Dimension("FORMAT", "格式与版式", "L4", Pattern.compile("格式|版式|字体|字号|页边距|行距|纸幅")));

    private static final List<String> MATCH_ORDER = List.of(
            "TONE", "NUMBERING", "ADDRESSEE", "DOC_NUMBER", "SIGNER", "DATE", "ATTACHMENT", "IMPRINT", "ELEMENTS",
            "TITLE", "FACT", "EVIDENCE", "POLICY", "LANGUAGE", "LOGIC");

    private static final List<String> RISK_ORDER = List.of("严重", "重要", "一般", "提示");

    private ReviewChecklist() {}

    static List<ReviewDtos.ChecklistItem> build(List<ReviewIssueEntity> issues, Collection<String> enabledLevels) {
        Map<String, List<ReviewIssueEntity>> grouped = new LinkedHashMap<>();
        DIMENSIONS.forEach(d -> grouped.put(d.code(), new ArrayList<>()));
        for (ReviewIssueEntity issue : issues) grouped.computeIfAbsent(classify(issue), k -> new ArrayList<>()).add(issue);
        List<ReviewDtos.ChecklistItem> result = new ArrayList<>();
        for (Dimension dimension : DIMENSIONS) result.add(item(dimension.code(), dimension.name(), dimension.level(), grouped.get(dimension.code()), enabledLevels));
        List<ReviewIssueEntity> other = grouped.getOrDefault("OTHER", List.of());
        if (!other.isEmpty()) result.add(item("OTHER", "其他", null, other, enabledLevels));
        return result;
    }

    static String classify(ReviewIssueEntity issue) {
        String method = value(issue.getDetectionMethod());
        String category = value(issue.getIssueCategory());
        for (String code : List.of("CONSISTENCY", "DUPLICATE", "CLASSIFIED"))
            if (DIMENSIONS.stream().filter(d -> d.code().equals(code)).findFirst().orElseThrow().keywords()
                    .matcher(value(issue.getRuleBasis())).find()) return code;
        if (method.contains("L7") || category.contains("内容安全") || category.contains("敏感")) return "SAFETY";
        if (method.contains("模型")) return "LOGIC";
        String basis = value(issue.getRuleBasis());
        String explanation = value(issue.getIssueExplanation());
        for (String code : MATCH_ORDER) {
            Pattern keywords = DIMENSIONS.stream().filter(d -> d.code().equals(code)).findFirst().orElseThrow().keywords();
            if (keywords.matcher(basis).find() || keywords.matcher(explanation).find()) return code;
        }
        if (method.contains("L6")) return "LOGIC";
        if (method.contains("L5")) return "FACT";
        if (method.contains("L4") || category.contains("格式")) return "FORMAT";
        if (category.contains("政策")) return "POLICY";
        if (method.contains("L1") || method.contains("L2") || category.contains("语言")) return "LANGUAGE";
        if (DIMENSIONS.get(DIMENSIONS.size() - 1).keywords().matcher(basis + explanation).find()) return "FORMAT";
        return "OTHER";
    }

    private static ReviewDtos.ChecklistItem item(
            String code, String name, String level, List<ReviewIssueEntity> values, Collection<String> enabledLevels) {
        int pending = (int) values.stream().filter(i -> "待处理".equals(i.getProcessingStatus())).count();
        String risk = values.stream()
                .map(ReviewIssueEntity::getRiskLevel)
                .filter(RISK_ORDER::contains)
                .min((a, b) -> RISK_ORDER.indexOf(a) - RISK_ORDER.indexOf(b))
                .orElse(null);
        String status;
        if (!values.isEmpty()) status = pending > 0 ? "待处理" : "已处理";
        else if (level != null && enabledLevels != null && !enabledLevels.contains(level)) status = "未检查";
        else status = "通过";
        return new ReviewDtos.ChecklistItem(
                code, name, status, values.size(), pending, risk, values.stream().map(ReviewIssueEntity::getIssueNumber).toList());
    }

    private static String value(String text) {
        return text == null ? "" : text;
    }
}
