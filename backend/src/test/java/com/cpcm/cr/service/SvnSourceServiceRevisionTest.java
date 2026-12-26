package com.cpcm.cr.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SVN 版本查询的分页与过滤口径测试（add by ydlixd 20261215）。
 *
 * <p>对应现场问题：SVN 版本列表被写死截断（-l 200 / 接口 50 条），更早的记录看不到、不能翻页；
 * 按提交人筛选时还是「先截断再过滤」，会漏掉更早的匹配版本。
 * 这里用纯函数把「按提交时间降序、作者过滤、总数与分页切片」固化下来，不依赖 svn 客户端。
 */
class SvnSourceServiceRevisionTest {

    private static SourceCommit rev(int revision, String author, String date, String subject) {
        return new SourceCommit(String.valueOf(revision), "r" + revision, author, author + "@example.com", date, subject);
    }

    @Test
    @DisplayName("按提交时间降序排序，同一时间按版本号降序")
    void sortsByDateDescThenRevisionDesc() {
        List<SourceCommit> list = new ArrayList<>(List.of(
                rev(3, "alice", "2026-12-04 10:00:00", "c3"),
                rev(5, "bob", "2026-12-05 09:00:00", "c5"),
                rev(4, "alice", "2026-12-04 10:00:00", "c4"),
                rev(1, "alice", "2026-12-01 09:00:00", "c1")));

        List<SourceCommit> sorted = SvnSourceService.sortNewestFirst(list);

        assertEquals(List.of("c5", "c4", "c3", "c1"), sorted.stream().map(c -> c.subject).toList(),
                "时间新的在前；同一时间按版本号大的在前");
    }

    @Test
    @DisplayName("提交人过滤：大小写不敏感，姓名与邮箱都能匹配；空条件保持全量")
    void filtersByAuthor() {
        List<SourceCommit> list = List.of(
                new SourceCommit("1", "r1", "Alice", "alice@corp.example.com", "2026-12-01 09:00:00", "a"),
                new SourceCommit("2", "r2", "bob", "bob@corp.example.com", "2026-12-02 09:00:00", "b"));

        assertEquals(List.of("r1"), SvnSourceService.filterAuthor(list, "alice").stream().map(c -> c.shortSha).toList());
        assertEquals(1, SvnSourceService.filterAuthor(list, "ALICE").size());
        assertEquals(1, SvnSourceService.filterAuthor(list, "bob@corp").size(), "邮箱片段也能匹配");
        assertEquals(0, SvnSourceService.filterAuthor(list, "nobody").size());
        assertEquals(2, SvnSourceService.filterAuthor(list, "  ").size(), "空条件不做过滤");
    }

    @Test
    @DisplayName("分页：返回精确总数、按页切片、末页 hasMore=false、越界页返回空")
    void slicesPagesWithExactTotal() {
        List<SourceCommit> all = new ArrayList<>();
        for (int i = 12; i >= 1; i--) all.add(rev(i, "alice", "2026-12-0" + (i % 9 + 1) + " 09:00:00", "c" + i));

        SvnSourceService.RevisionPage p1 = SvnSourceService.RevisionPage.of(all, 1, 10, "");
        SvnSourceService.RevisionPage p2 = SvnSourceService.RevisionPage.of(all, 2, 10, "");
        SvnSourceService.RevisionPage beyond = SvnSourceService.RevisionPage.of(all, 3, 10, "");

        assertEquals(12, p1.total, "总数应是过滤后的完整条数，而不是当前页条数");
        assertEquals(10, p1.commits.size());
        assertEquals(2, p2.commits.size());
        assertTrue((Boolean) p1.toMap().get("hasMore"));
        assertFalse((Boolean) p2.toMap().get("hasMore"));
        assertEquals(2, p1.toMap().get("pages"));
        assertTrue(beyond.commits.isEmpty());
        assertEquals(12, beyond.total);
    }

    @Test
    @DisplayName("空列表：总数为 0、页数为 0，不抛异常")
    void handlesEmptyList() {
        SvnSourceService.RevisionPage page = SvnSourceService.RevisionPage.of(List.of(), 1, 10,
                "该路径历史超过 5000 条，仅统计最近 5000 条");
        Map<String, Object> map = page.toMap();
        assertEquals(0, map.get("total"));
        assertEquals(0, map.get("pages"));
        assertEquals(false, map.get("hasMore"));
        assertNotNull(map.get("commits"));
        assertTrue(String.valueOf(map.get("warning")).contains("5000"), "上限告警要透传给前端");
    }

    @Test
    @DisplayName("svn log --xml 解析：版本号、作者、UTC 时间转北京时间、说明压缩空白")
    void parsesSvnLogXml() {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<log>"
                + "<logentry revision=\"12\"><author>Alice</author>"
                + "<date>2026-12-04T10:00:00.000000Z</date><msg>fix: 修复  支付\n问题</msg></logentry>"
                + "<logentry revision=\"13\"><author>bob</author>"
                + "<date>2026-12-05T02:30:00.000000Z</date><msg>feat: 新增功能</msg></logentry>"
                + "</log>";

        List<SourceCommit> list = SvnSourceService.parseLog(xml);

        assertEquals(2, list.size());
        assertEquals("12", list.get(0).sha);
        assertEquals("r12", list.get(0).shortSha);
        assertEquals("Alice", list.get(0).author);
        assertEquals("2026-12-04 18:00:00", list.get(0).date, "UTC 10:00 应转成北京时间 18:00");
        assertEquals("fix: 修复 支付 问题", list.get(0).subject, "换行/多空格压成一个空格");
        assertEquals("2026-12-05 10:30:00", list.get(1).date);

        // 排序后最新的版本在前
        assertEquals("13", SvnSourceService.sortNewestFirst(list).get(0).sha);
    }
}
