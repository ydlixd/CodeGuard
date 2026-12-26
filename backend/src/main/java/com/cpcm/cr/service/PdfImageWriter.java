package com.cpcm.cr.service;

import lombok.extern.slf4j.Slf4j;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;

/**
 * 极简 PDF 写入：把整页位图按页嵌入 PDF（FlateDecode RGB）。
 *
 * <p>不引入任何第三方 PDF 库：大屏内容由 Java2D 渲染成位图（中文依赖系统字体，离线可用），
 * 再作为整页图像写入 PDF，保证在银行内网、无外网环境下也能导出可视化报告。
 */
// add by ydlixd 20261208 原问题：类上无日志门面，字体回退的空 catch 无法记录；现改为：补 @Slf4j（行为不变）。
@Slf4j
public final class PdfImageWriter {

    private PdfImageWriter() { }

    public static void write(List<BufferedImage> pages, Path out) throws IOException {
        List<byte[]> objects = new ArrayList<>();     // 1-based in PDF
        int pageCount = pages.size();

        // 预留：1 Catalog, 2 Pages, 之后每页 3 个对象（Page / Image / Content）
        objects.add(null);                            // 0 占位
        objects.add(null);                            // 1 Catalog
        objects.add(null);                            // 2 Pages

        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pageCount; i++) {
            BufferedImage img = pages.get(i);
            // add by ydlixd 20261210 命名规范：原名 w 改为 width、h 改为 height（YY-NAME-02）
            int width = img.getWidth(), height = img.getHeight();

            byte[] rgb = toRgb(img);
            byte[] compressed = deflate(rgb);

            int imageObjNo = objects.size();
            objects.add(imageObject(width, height, compressed));
            int contentObjNo = objects.size();
            String content = "q " + width + " 0 0 " + height + " 0 0 cm /Im0 Do Q";
            objects.add(streamObject(content.getBytes(StandardCharsets.ISO_8859_1)));
            int pageObjNo = objects.size();
            String page = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + width + " " + height + "] "
                    + "/Resources << /XObject << /Im0 " + imageObjNo + " 0 R >> >> "
                    + "/Contents " + contentObjNo + " 0 R >>";
            objects.add(page.getBytes(StandardCharsets.ISO_8859_1));
            kids.append(pageObjNo).append(" 0 R ");
        }
        objects.set(1, "<< /Type /Catalog /Pages 2 0 R >>".getBytes(StandardCharsets.ISO_8859_1));
        objects.set(2, ("<< /Type /Pages /Count " + pageCount + " /Kids [" + kids.toString().trim() + "] >>")
                .getBytes(StandardCharsets.ISO_8859_1));

        try (OutputStream os = Files.newOutputStream(out)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            buf.write("%PDF-1.4\n".getBytes(StandardCharsets.ISO_8859_1));
            long[] off = new long[objects.size()];
            for (int i = 1; i < objects.size(); i++) {
                off[i] = buf.size();
                buf.write((i + " 0 obj\n").getBytes(StandardCharsets.ISO_8859_1));
                buf.write(objects.get(i));
                buf.write("\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
            }
            int xrefPos = buf.size();
            StringBuilder xref = new StringBuilder("xref\n0 ").append(objects.size()).append("\n");
            xref.append("0000000000 65535 f \n");
            for (int i = 1; i < objects.size(); i++) {
                xref.append(String.format("%010d 00000 n \n", off[i]));
            }
            buf.write(xref.toString().getBytes(StandardCharsets.ISO_8859_1));
            buf.write(("trailer\n<< /Size " + objects.size() + " /Root 1 0 R >>\nstartxref\n" + xrefPos + "\n%%EOF\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            buf.writeTo(os);
        }
    }

    private static byte[] imageObject(int w, int h, byte[] data) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        String dict = "<< /Type /XObject /Subtype /Image /Width " + w + " /Height " + h
                + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /FlateDecode /Length " + data.length + " >>\nstream\n";
        b.writeBytes(dict.getBytes(StandardCharsets.ISO_8859_1));
        b.writeBytes(data);
        b.writeBytes("\nendstream".getBytes(StandardCharsets.ISO_8859_1));
        return b.toByteArray();
    }

    private static byte[] streamObject(byte[] data) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes(("<< /Length " + data.length + " >>\nstream\n").getBytes(StandardCharsets.ISO_8859_1));
        b.writeBytes(data);
        b.writeBytes("\nendstream".getBytes(StandardCharsets.ISO_8859_1));
        return b.toByteArray();
    }

    private static byte[] toRgb(BufferedImage img) {
        // add by ydlixd 20261210 命名规范：原名 w 改为 width、h 改为 height（YY-NAME-02）
        int width = img.getWidth(), height = img.getHeight();
        byte[] rgb = new byte[width * height * 3];
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            img.getRGB(0, y, width, 1, row, 0, width);
            int base = y * width * 3;
            for (int x = 0; x < width; x++) {
                // add by ydlixd 20261210 命名规范：原名 p 改为 pixel（YY-NAME-02）
                int pixel = row[x];
                rgb[base + x * 3] = (byte) ((pixel >> 16) & 0xFF);
                rgb[base + x * 3 + 1] = (byte) ((pixel >> 8) & 0xFF);
                rgb[base + x * 3 + 2] = (byte) (pixel & 0xFF);
            }
        }
        return rgb;
    }

    private static byte[] deflate(byte[] data) {
        Deflater d = new Deflater(Deflater.BEST_COMPRESSION);
        d.setInput(data);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, data.length / 4));
        byte[] buf = new byte[65536];
        while (!d.finished()) {
            // add by ydlixd 20261210 命名规范：原名 n 改为 deflatedBytes（YY-NAME-02）
            int deflatedBytes = d.deflate(buf);
            out.write(buf, 0, deflatedBytes);
        }
        d.end();
        return out.toByteArray();
    }

    /** 便于测试：把图像尺寸等写入 PDF 前的自检。 */
    public static boolean isPdf(Path p) {
        try {
            byte[] head = new byte[5];
            try (var in = Files.newInputStream(p)) {
                if (in.read(head) < 5) return false;
            }
            return new String(head, StandardCharsets.ISO_8859_1).startsWith("%PDF-");
        } catch (IOException e) {
            return false;
        }
    }

    /** 供渲染器复用的字体（中文优先）。 */
    public static String cjkFamily() {
        String cached = cachedFamily;
        if (cached != null) return cached;
        synchronized (PdfImageWriter.class) {
            if (cachedFamily != null) return cachedFamily;
            String family = "SansSerif";
            try {
                java.util.Set<String> avail = new java.util.HashSet<>(java.util.Arrays.asList(
                        GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
                for (String f : new String[]{"Microsoft YaHei", "微软雅黑", "Noto Sans CJK SC",
                        "WenQuanYi Micro Hei", "SimHei", "PingFang SC"}) {
                    if (avail.contains(f)) { family = f; break; }
                }
            // add by ydlixd 20261208 原问题：枚举系统字体失败被空 catch 吞掉，PDF 中文变方块时查不到原因是“没取到字体列表”；
            // 现改为：记 DEBUG 说明回退到 SansSerif，字体选择与缓存结果不变（无头容器下仍可出图）。
            } catch (Exception e) {
                log.debug("枚举系统字体失败，中文渲染回退 SansSerif：{}", e.toString());
            }
            cachedFamily = family;
            return family;
        }
    }

    // add by ydlixd 20261210 命名规范：原名 FAMILY 改为 cachedFamily（YY-NAME-02）
    private static volatile String cachedFamily;

    public static Font font(int style, int size) {
        return new Font(cjkFamily(), style, size);
    }
}
