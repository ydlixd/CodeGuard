// add by ydlixd 20261210 复核：以下规则在本文件为误报，已确认。codeguard:ignore-file SQL-02
// add by ydlixd 20261210 复核：报告标签 / 命令行参数，非 SQL 语句（未改逻辑）
package com.cpcm.cr.service;

import com.cpcm.cr.config.AppPaths;
import com.cpcm.cr.entity.ScanTask;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * PDF 报告渲染（add by ydlixd 20261209）。
 *
 * <p>「模版还是原来的」：优先用 LibreOffice 把 Word 报告转 PDF（版式完全一致）；
 * 未安装 LibreOffice 时，用同一份 Word 报告生成的预览 HTML（与在线预览同一套模板），
 * 交给本机 Chrome/Edge 无头打印成 PDF。两者都不可用时返回明确提示。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PdfReportService {

    private final PreviewService previewService;
    private final AppPaths paths;

    /** 可选：显式指定浏览器或 soffice 路径（客户机器自定义安装时用）。 */
    @Value("${cpcm.report.chrome-path:}")
    private String chromePath;
    @Value("${cpcm.report.soffice-path:}")
    private String sofficePath;

    /** 生成 PDF；调用方负责在使用后删除返回的临时文件。 */
    public File generate(ScanTask task, File docx, String taskId) throws Exception {
        // 1) LibreOffice：直接转 Word，版式与交付报告完全一致
        String soffice = findExecutable(sofficePath, List.of(
                "C:/Program Files/LibreOffice/program/soffice.exe",
                "C:/Program Files (x86)/LibreOffice/program/soffice.exe",
                "/usr/bin/soffice", "/usr/bin/libreoffice", "/opt/libreoffice/program/soffice"));
        if (soffice != null) {
            File pdf = convertWithSoffice(soffice, docx);
            if (pdf != null) return pdf;
        }

        // 2) Chrome / Edge：把预览 HTML（同一模板）打印成 PDF
        String browser = findExecutable(chromePath, List.of(
                "C:/Program Files/Google/Chrome/Application/chrome.exe",
                "C:/Program Files (x86)/Google/Chrome/Application/chrome.exe",
                "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe",
                "C:/Program Files/Microsoft/Edge/Application/msedge.exe",
                "/usr/bin/google-chrome", "/usr/bin/chromium", "/usr/bin/chromium-browser",
                "/usr/bin/microsoft-edge"));
        if (browser != null) {
            return printHtml(browser, task, docx, taskId);
        }
        throw new IllegalStateException("当前环境未安装 LibreOffice 或 Chrome/Edge，无法生成 PDF 报告");
    }

    /**
     * 仅用 LibreOffice 把任意 Word 文档转 PDF（add by ydlixd 20261210）。
     * 供「报告审计 → 最终修复报告」使用：该报告不走扫描报告模板，没有对应的预览 HTML 回退方案。
     * 未安装 LibreOffice 时返回 null，由调用方提示「先下载 Word」。
     */
    public File convertDocx(File docx) {
        if (docx == null || !docx.isFile()) return null;
        String soffice = findExecutable(sofficePath, List.of(
                "C:/Program Files/LibreOffice/program/soffice.exe",
                "C:/Program Files (x86)/LibreOffice/program/soffice.exe",
                "/usr/bin/soffice", "/usr/bin/libreoffice", "/opt/libreoffice/program/soffice"));
        if (soffice == null) return null;
        return convertWithSoffice(soffice, docx);
    }

    private File convertWithSoffice(String soffice, File docx) {
        try {
            Path outDir = Files.createTempDirectory("cpcm-pdf-");
            // add by ydlixd 20261210：SQL-02（数据库方言不兼容）命中说明——这里的 "--convert-to" / "pdf" 是
            // LibreOffice 的命令行参数，与 SQL 无关；规则按关键字文本命中，属误报，命令行保持不变。
            ProcessBuilder pb = new ProcessBuilder(soffice, "--headless", "--norestore",
                    "--convert-to", "pdf", "--outdir", outDir.toAbsolutePath().toString(),
                    docx.getAbsolutePath());
            pb.redirectErrorStream(true);
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            Process p = pb.start();
            if (!p.waitFor(180, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                log.warn("LibreOffice 转换 PDF 超时");
                return null;
            }
            String base = docx.getName();
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
            Path pdf = outDir.resolve(base + ".pdf");
            if (Files.isRegularFile(pdf) && Files.size(pdf) > 0) return pdf.toFile();
            log.warn("LibreOffice 未产出 PDF（exit={}）", p.exitValue());
            return null;
        } catch (Exception e) {
            log.warn("LibreOffice 转换 PDF 失败：{}", e.getMessage());
            return null;
        }
    }

    private File printHtml(String browser, ScanTask task, File docx, String taskId) throws Exception {
        String project = task.getProjectName() == null ? "代码审计项目" : task.getProjectName();
        String html = previewService.html(docx, "docx", taskId, project);
        Path htmlFile = Files.createTempFile("cpcm-report-", ".html");
        Path pdfFile = Files.createTempFile("cpcm-report-", ".pdf");
        Files.writeString(htmlFile, html, StandardCharsets.UTF_8);
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(browser);
            cmd.add("--headless=new");
            cmd.add("--disable-gpu");
            cmd.add("--no-sandbox");
            cmd.add("--no-pdf-header-footer");
            cmd.add("--virtual-time-budget=8000");
            cmd.add("--print-to-pdf=" + pdfFile.toAbsolutePath());
            cmd.add(htmlFile.toUri().toString());
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            Process p = pb.start();
            if (!p.waitFor(180, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IllegalStateException("PDF 渲染超时（浏览器打印超过 180 秒）");
            }
            if (!Files.isRegularFile(pdfFile) || Files.size(pdfFile) == 0) {
                throw new IllegalStateException("PDF 渲染失败（浏览器未生成文件，exit=" + p.exitValue() + "）");
            }
            return pdfFile.toFile();
        } finally {
            // add by ydlixd 20261208 原问题：临时 HTML 删除失败被空 catch 吞掉，data/tmp 残留无人知晓；
            // 现改为：记 DEBUG 带路径，删除失败不影响已生成的 PDF。
            try { Files.deleteIfExists(htmlFile); } catch (Exception e) {
                log.debug("清理 PDF 渲染用临时 HTML 失败：path={}, 原因={}", htmlFile, e.toString());
            }
        }
    }

    private String findExecutable(String configured, List<String> candidates) {
        if (configured != null && !configured.isBlank()) {
            File f = new File(configured.trim());
            if (f.isFile()) return f.getAbsolutePath();
        }
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return f.getAbsolutePath();
        }
        // PATH 中查找（Windows 可能只有 chrome.exe / msedge.exe）
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String name : List.of("chrome.exe", "msedge.exe", "google-chrome", "chromium", "chromium-browser", "soffice")) {
                for (String dir : pathEnv.split(File.pathSeparator)) {
                    try {
                        File f = new File(dir, name);
                        if (f.isFile()) return f.getAbsolutePath();
                    // add by ydlixd 20261208 原问题：PATH 中某项非法（如 Windows 下带引号的路径）时异常被空 catch 吞掉，无法定位是哪个目录；
                    // 现改为：记 DEBUG 带目录名继续探测下一项，探测结果不变。
                    } catch (Exception e) {
                        log.debug("在 PATH 目录中探测浏览器可执行文件失败，跳过该项：dir={}, name={}, 原因={}", dir, name, e.toString());
                    }
                }
            }
        }
        return null;
    }

    /** 报告目录（供调用方校验）。 */
    public Path reportRoot() {
        return java.nio.file.Paths.get(paths.getReportDir()).toAbsolutePath().normalize();
    }
}
