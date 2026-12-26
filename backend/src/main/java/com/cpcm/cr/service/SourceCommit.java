package com.cpcm.cr.service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 源码版本描述（add by ydlixd 20261210）。
 *
 * <p>Git 用提交（sha/author/date/subject）描述「扫的是哪一版」，SVN 用版本号（revision）描述。
 * 为了让扫描任务、报告与界面共用同一套展示字段，这里抽出与 Git 提交等价的通用结构：
 * SVN 的 {@code sha} 存版本号、{@code shortSha} 存 {@code r1234} 形式。
 */
public final class SourceCommit {

    public final String sha;
    public final String shortSha;
    public final String author;
    public final String email;
    public final String date;
    public final String subject;

    public SourceCommit(String sha, String shortSha, String author, String email, String date, String subject) {
        this.sha = sha;
        this.shortSha = shortSha;
        this.author = author == null ? "" : author;
        this.email = email == null ? "" : email;
        this.date = date == null ? "" : date;
        this.subject = subject == null ? "" : subject;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sha", sha);
        m.put("shortSha", shortSha);
        m.put("author", author);
        m.put("email", email);
        m.put("date", date);
        m.put("subject", subject);
        return m;
    }
}
