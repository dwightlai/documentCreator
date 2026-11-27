package cn.gov.document.platform.writing.application;

import cn.gov.document.platform.common.error.BusinessException;
import cn.gov.document.platform.writing.api.WritingOutlineDtos.NodeDraft;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 仿写成文：从范文的层次标题中提取结构，生成提纲草稿，每节附范文写法摘录供生成时模仿。 */
final class ImitationOutline {
    private static final List<Pattern> LEVELS = List.of(
            Pattern.compile("^[一二三四五六七八九十]{1,3}、\\s*(.+)$"),
            Pattern.compile("^[（(][一二三四五六七八九十]{1,3}[）)]\\s*(.+)$"),
            Pattern.compile("^\\d{1,2}[.．、](?!\\d)\\s*(.+)$"));
    private static final int SAMPLE_CHARS = 160;

    private record Section(int level, String title, StringBuilder body) {}

    private ImitationOutline() {}

    static List<NodeDraft> parse(String sampleTitle, String text, int totalWords) {
        if (text == null || text.isBlank()) throw BusinessException.unprocessable("请提供范文正文");
        List<Section> sections = new ArrayList<>();
        StringBuilder preface = new StringBuilder();
        String lines = text.replaceAll(
                "(?<=[。；！？])\\s*(?=[一二三四五六七八九十]{1,3}、|[（(][一二三四五六七八九十]{1,3}[）)]|\\d{1,2}[.．](?!\\d))", "\n");
        for (String raw : lines.split("\\r?\\n")) {
            String line = raw.strip();
            if (line.isEmpty()) continue;
            Section heading = heading(line);
            if (heading != null) sections.add(heading);
            else if (sections.isEmpty()) preface.append(line);
            else sections.get(sections.size() - 1).body().append(line);
        }
        if (sections.stream().filter(s -> s.level() == 1).count() < 2)
            throw BusinessException.unprocessable("范文中没有识别到两个以上“一、”式一级标题，无法提取结构");
        int minLevel = 1;
        while (!sections.isEmpty() && sections.get(0).level() > minLevel) sections.remove(0);
        int totalChars = Math.max(1, sections.stream().mapToInt(s -> s.title().length() + s.body().length()).sum());
        String source = sampleTitle == null || sampleTitle.isBlank() ? "范文" : "范文《" + sampleTitle.strip() + "》";
        List<NodeDraft> drafts = new ArrayList<>();
        int previousLevel = 0;
        for (Section section : sections) {
            int level = Math.min(section.level(), previousLevel + 1);
            previousLevel = level;
            int share = (section.title().length() + section.body().length()) * totalWords / totalChars;
            String sample = section.body().length() > SAMPLE_CHARS
                    ? section.body().substring(0, SAMPLE_CHARS) + "……"
                    : section.body().toString();
            String purpose = "参照" + source + "本节的结构和写法，内容必须围绕本文主题和材料，不得照抄范文事实、数字和单位名称。"
                    + (sample.isBlank() ? "" : "范文本节写法摘录：" + sample);
            drafts.add(new NodeDraft(section.title(), purpose, Math.max(50, share), true, level));
        }
        return drafts;
    }

    private static Section heading(String line) {
        for (int i = 0; i < LEVELS.size(); i++) {
            Matcher m = LEVELS.get(i).matcher(line);
            if (!m.matches()) continue;
            String rest = m.group(1).strip();
            int stop = indexOfAny(rest, "。；！？");
            String title = stop > 0 ? rest.substring(0, stop) : rest;
            if (title.length() > 40) return null;
            String body = stop > 0 ? rest.substring(stop + 1) : "";
            return new Section(i + 1, title, new StringBuilder(body));
        }
        return null;
    }

    private static int indexOfAny(String text, String chars) {
        for (int i = 0; i < text.length(); i++) if (chars.indexOf(text.charAt(i)) >= 0) return i;
        return -1;
    }
}
