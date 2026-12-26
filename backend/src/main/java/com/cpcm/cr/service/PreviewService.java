package com.cpcm.cr.service;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.*;
import org.apache.poi.xwpf.usermodel.*;
import org.springframework.stereotype.Service;

import java.io.*;
import java.util.*;

/**
 * 报告在线预览：把已生成的 docx / xlsx 转成自包含 HTML（内联样式与图片 data URI），
 * 浏览器直接展示，适合银行内网离线环境，不依赖任何外部 CDN 或在线转换服务。
 */
@Service
public class PreviewService {

    /** 生成可直接由 iframe 打开的完整 HTML 页面。 */
    public String html(File file, String type, String taskId, String project) throws IOException {
        List<String> images = new ArrayList<>();
        String body;
        if ("docx".equals(type)) body = docx(file, images);
        else if ("xlsx".equals(type)) body = xlsx(file, images);
        else throw new IllegalArgumentException("不支持的预览类型");

        StringBuilder charts = new StringBuilder();
        if (!images.isEmpty()) {
            charts.append("<h2 class=\"sec\">图形分析（报告内嵌图表）</h2><div class=\"charts\">");
            String[] names = {"问题严重级别分布", "问题类别分布", "前后端问题级别对比", "高频命中规则"};
            for (int i = 0; i < images.size(); i++) {
                charts.append("<figure><img src=\"").append(images.get(i)).append("\"/>")
                        .append("<figcaption>").append(i < names.length ? names[i] : "分析图 " + (i + 1))
                        .append("</figcaption></figure>");
            }
            charts.append("</div>");
        }

        String dl = "/api/report/" + esc(taskId) + "/" + type;
        String other = "docx".equals(type) ? "xlsx" : "docx";
        String otherLabel = "docx".equals(type) ? "切换 Excel 预览" : "切换 Word 预览";
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<title>" + esc(project) + " - 报告预览</title><style>" + cssText + "</style></head><body>"
                + "<div class=\"bar\"><b>" + esc(project) + " · " + ("docx".equals(type) ? "Word" : "Excel") + " 报告预览</b>"
                + "<div class=\"bar-right\">"
                + "<a class=\"btn sec-btn\" href=\"/api/report/" + esc(taskId) + "/" + other + "/preview\">" + otherLabel + "</a>"
                + "<a class=\"btn\" href=\"" + dl + "\">下载到本地</a>"
                + "<button class=\"btn sec-btn\" onclick=\"window.print()\">打印</button>"
                + "</div></div>"
                + "<div class=\"tip\">在线预览用于快速浏览；完整明细与可编辑表格请「下载到本地」查看。</div>"
                + charts.toString() + body + "</body></html>";
    }

    // ------------------------------------------------------------------

    private String xlsx(File file, List<String> images) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (XSSFWorkbook wb = new XSSFWorkbook(new FileInputStream(file))) {
            for (int i = 0; i < wb.getNumberOfSheets(); i++) {
                XSSFSheet ws = wb.getSheetAt(i);
                sb.append("<h2 class=\"sec\">").append(esc(ws.getSheetName())).append("</h2>");
                sb.append("<div class=\"tw\"><table><tbody>");
                for (Row row : ws) {
                    sb.append("<tr>");
                    int last = Math.max(1, row.getLastCellNum());
                    for (int c = 0; c < Math.min(last, 12); c++) {
                        Cell cell = row.getCell(c);
                        // add by ydlixd 20261210 命名规范：原名 v 改为 cellText（YY-NAME-02）
                        String cellText = cell == null ? "" : cell.toString();
                        boolean head = row.getRowNum() == 0;
                        sb.append(head ? "<th>" : "<td>").append(esc(cut(cellText, 300)))
                                .append(head ? "</th>" : "</td>");
                    }
                    sb.append("</tr>");
                    if (row.getRowNum() > 200) { sb.append("<tr><td>…</td></tr>"); break; }
                }
                sb.append("</tbody></table></div>");
                XSSFDrawing drawing = ws.getDrawingPatriarch();
                if (drawing != null) {
                    for (XSSFShape shape : drawing.getShapes()) {
                        if (shape instanceof XSSFPicture pic) {
                            images.add(dataUri(pic.getPictureData().getData(),
                                    pic.getPictureData().suggestFileExtension()));
                        }
                    }
                }
            }
        }
        return sb.toString();
    }

    private String docx(File file, List<String> images) throws IOException {
        StringBuilder sb = new StringBuilder("<div class=\"doc\">");
        try (XWPFDocument doc = new XWPFDocument(new FileInputStream(file))) {
            for (IBodyElement el : doc.getBodyElements()) {
                if (el instanceof XWPFParagraph p) {
                    // add by ydlixd 20261210 命名规范：原名 t 改为 paraText（YY-NAME-02）
                    String paraText = p.getText();
                    if (paraText == null || paraText.isBlank()) continue;
                    String style = p.getStyle() == null ? "" : p.getStyle();
                    if (style.startsWith("Heading1") || paraText.startsWith("第 ") || paraText.startsWith("附录")) {
                        sb.append("<h2 class=\"sec\">").append(esc(paraText)).append("</h2>");
                    } else if (style.startsWith("Heading2") || paraText.matches("^\\d+\\.\\d+.*")) {
                        sb.append("<h3>").append(esc(paraText)).append("</h3>");
                    } else {
                        sb.append("<p>").append(esc(paraText)).append("</p>");
                    }
                } else if (el instanceof XWPFTable table) {
                    sb.append("<div class=\"tw\"><table><tbody>");
                    for (XWPFTableRow row : table.getRows()) {
                        sb.append("<tr>");
                        for (XWPFTableCell cell : row.getTableCells()) {
                            sb.append("<td>").append(esc(cut(cell.getText(), 300))).append("</td>");
                        }
                        sb.append("</tr>");
                    }
                    sb.append("</tbody></table></div>");
                }
            }
            for (XWPFPictureData pic : doc.getAllPictures()) {
                images.add(dataUri(pic.getData(), pic.suggestFileExtension()));
            }
        }
        return sb.append("</div>").toString();
    }

    private static String dataUri(byte[] data, String ext) {
        String mime = "png".equalsIgnoreCase(ext) ? "image/png"
                : ("jpg".equalsIgnoreCase(ext) || "jpeg".equalsIgnoreCase(ext)) ? "image/jpeg" : "image/png";
        return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(data);
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String cut(String s, int n) {
        return s == null || s.length() <= n ? s : s.substring(0, n) + "…";
    }

    // add by ydlixd 20261210 命名规范：原名 CSS 改为 cssText（YY-NAME-02）
    private static final String cssText = """
        * { box-sizing:border-box; }
        body { margin:0; background:#f4f6fa; color:#243447; font-family:"Microsoft YaHei","PingFang SC",sans-serif; font-size:14px; }
        .bar { position:sticky; top:0; z-index:9; background:#1f4e79; color:#fff; padding:12px 20px; display:flex; align-items:center; justify-content:space-between; box-shadow:0 2px 8px rgba(0,0,0,.15); }
        .bar-right { display:flex; gap:10px; }
        .btn { background:#fff; color:#1f4e79; border:0; border-radius:5px; padding:7px 16px; font-size:13px; text-decoration:none; cursor:pointer; }
        .sec-btn { background:#3c6d9c; color:#fff; }
        .tip { background:#fff8e6; color:#856404; padding:10px 20px; font-size:13px; border-bottom:1px solid #f0e2b6; }
        .charts { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:16px; padding:18px 20px; }
        .charts figure { margin:0; background:#fff; border:1px solid #e2e8f0; border-radius:8px; padding:10px; }
        .charts img { width:100%; display:block; }
        .charts figcaption { text-align:center; color:#64748b; font-size:12px; padding-top:8px; }
        .sec { color:#1f4e79; font-size:18px; margin:24px 20px 10px; border-left:4px solid #2e75b6; padding-left:10px; }
        h3 { color:#2e75b6; font-size:15px; margin:18px 20px 8px; }
        .doc { background:#fff; margin:0 20px 30px; padding:18px 26px; border-radius:8px; }
        .doc p { line-height:1.8; margin:6px 0; }
        .tw { overflow-x:auto; margin:0 20px 20px; background:#fff; border-radius:8px; }
        table { border-collapse:collapse; width:100%; font-size:12px; }
        td,th { border:1px solid #dde5ef; padding:5px 8px; text-align:left; vertical-align:top; word-break:break-all; }
        th { background:#2e75b6; color:#fff; }
        tr:nth-child(even) td { background:#f7fafd; }
        @media print { .bar,.tip { display:none; } body { background:#fff; } .charts { grid-template-columns:1fr; } }
        """;
}
