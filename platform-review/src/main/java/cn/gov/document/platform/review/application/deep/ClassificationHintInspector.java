package cn.gov.document.platform.review.application.deep;

import cn.gov.document.platform.document.domain.DocumentParagraphEntity;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** L7 辅助定密：按关键词提示可能涉密或属于工作秘密的内容，只作提示，定密结论由定密责任人作出。 */
public class ClassificationHintInspector {
    private static final String CATEGORY = "保密要求";
    private static final String BASIS = "《中华人民共和国保守国家秘密法》关于国家秘密范围和定密责任的规定（辅助定密提示）";

    private record Topic(String name, String risk, Pattern keywords) {}

    private static final List<Topic> TOPICS = List.of(
            new Topic("国防与军事", "一般", Pattern.compile("军事部署|作战(?:方案|计划)|部队番号|武器装备|国防科研|军工(?:科研|生产)")),
            new Topic("外交外事", "一般", Pattern.compile("谈判底线|谈判方案|对外谈判|外交口径")),
            new Topic("案件与执法", "一般", Pattern.compile("案件线索|专案|侦查(?:工作|计划|方案)|举报人(?:姓名|信息)|涉案人员")),
            new Topic("干部人事", "提示", Pattern.compile("拟任|拟提拔|考察对象|酝酿人选|干部考察|推荐人选")),
            new Topic("招标与价格", "提示", Pattern.compile("标底|招标底价|评标(?:结果|情况)|价格调整方案")),
            new Topic("未公开信息", "提示", Pattern.compile("尚未公开|尚未公布|未对外公布|暂不公开|尚未发布的(?:统计)?数据")),
            new Topic("工作秘密标注", "提示", Pattern.compile("内部资料|注意保密|不得外传|严禁外传|仅限内部|内部掌握|内部使用")));

    public List<Finding> inspect(List<DocumentParagraphEntity> paragraphs) {
        List<Finding> result = new ArrayList<>();
        for (Topic topic : TOPICS) {
            DocumentParagraphEntity first = null;
            Matcher firstMatch = null;
            List<String> hits = new ArrayList<>();
            int count = 0;
            for (DocumentParagraphEntity paragraph : paragraphs) {
                String text = paragraph.getPlainText() == null ? "" : paragraph.getPlainText();
                Matcher m = topic.keywords().matcher(text);
                while (m.find()) {
                    count++;
                    if (!hits.contains(m.group()) && hits.size() < 3) hits.add(m.group());
                    if (first == null) {
                        first = paragraph;
                        firstMatch = topic.keywords().matcher(text);
                        firstMatch.find(m.start());
                    }
                }
            }
            if (first == null) continue;
            result.add(new Finding(
                    "L7",
                    first,
                    CATEGORY,
                    topic.risk(),
                    firstMatch.start(),
                    firstMatch.end(),
                    firstMatch.group(),
                    "疑似涉及" + topic.name() + "（命中“" + String.join("”“", hits) + "”，共 " + count
                            + " 处）。系统不作定密判断，请由定密责任人按保密事项范围确认是否属于国家秘密或工作秘密；涉密内容不得在本系统处理。",
                    BASIS,
                    new BigDecimal("0.70")));
        }
        return result;
    }
}
