package com.cpcm.cr.util;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import lombok.extern.slf4j.Slf4j;

/**
 * 扫描路径规则：本次修复「报告里混入其他任务扫描结果」的核心工具类。
 *
 * <p>此前的两个缺陷都源于这里：
 * <ol>
 *   <li><b>绝对路径入库</b>：命中问题的 {@code filePath} 记录的是服务器绝对路径
 *       （如 {@code D:/work/project/deploy/.../data/work/<上一次任务>/src/...}），
 *       报告里因此出现了上一套系统/上一个任务的目录名，看起来像是把别的项目结果混进来了，
 *       同时也向报告读者泄露了服务器目录结构；</li>
 *   <li><b>把平台自身的运行时目录当成源码扫描</b>：用户上传的是"整个工程目录"的压缩包时，
 *       包内含有 {@code data/work/<任务号>/src}——那里正是上一个任务解压/克隆出来的源码副本。
 *       扫描器走进去，就把上一份代码的命中结果算进了本次报告。</li>
 * </ol>
 *
 * <p>本类统一提供：源码相对路径、目录排除判定、上传文件名净化；
 * 另外集中两条安全相关能力（add by ydlixd 20261208）：敏感文件权限收紧、自动修复样例文件排除。
 */
@Slf4j
public final class PathRules {

    /** 通用构建产物/依赖目录，任何项目都不应扫描。 */
    public static final Set<String> EXCLUDE_DIRS = Set.of(
            ".git", ".svn", ".hg", ".idea", ".vscode", "node_modules", "target", "build", "dist", "out",
            "bin", "obj", "vendor", "__pycache__", ".gradle", ".mvn", "coverage", "min");

    /**
     * 平台运行时数据目录（按相对路径相邻两段匹配）。
     * 这些目录里保存着历史任务解压出来的源码副本、上传包与已生成报告，
     * 绝不能被当作被审代码扫描，否则报告会串入其他任务/其他项目的命中结果。
     */
    private static final String[][] RUNTIME_DATA_SEGMENTS = {
            {"data", "work"}, {"data", "uploads"}, {"data", "reports"}, {"data", "temp"}
    };

    /**
     * add by ydlixd 20261208 这两个文件是自动修复引擎的样例与知识库，内容为故意的危险代码片段，
     * 纳入扫描会产生稳定误报。
     *
     * <p>{@code FixSamples} 保存「修复前/修复后」的代码示例，{@code VulnKnowledge} 保存规则知识库，
     * 其中 {@code jdbc:mysql://...password=123456}、{@code "select * from t where id in (" + in + ")"}
     * 这类字符串是**故意写的**教学素材，不是真实缺陷。改写它们会破坏修复样例展示与自测，
     * 因此改为在扫描阶段按「相对扫描根的后缀」整体排除这两个文件（大小写不敏感）。
     * 用后缀而不是文件名，避免误伤客户工程里恰好同名的文件。
     */
    private static final String[] FIXTURE_FILE_SUFFIXES = {
            "com/cpcm/cr/util/fixsamples.java",
            "com/cpcm/cr/util/vulnknowledge.java"
    };

    private PathRules() { }

    /** 上传文件名净化：只保留末段文件名，去掉路径分隔符、控制字符与 Windows 非法字符。 */
    public static String sanitizeFileName(String raw) {
        String name = raw == null ? "" : raw;
        int cut = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (cut >= 0) name = name.substring(cut + 1);
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 32 || c == 127 || "<>:\"|?*".indexOf(c) >= 0) sb.append('_');
            else sb.append(c);
        }
        // add by ydlixd 20261210 命名规范：原名 s 改为 cleanName（YY-NAME-02）
        String cleanName = sb.toString().trim();
        while (cleanName.startsWith(".")) cleanName = cleanName.substring(1);       // 防止产出隐藏文件/相对路径
        while (cleanName.endsWith(".") || cleanName.endsWith(" ")) cleanName = cleanName.substring(0, cleanName.length() - 1);
        if (cleanName.isEmpty()) cleanName = "source.zip";
        return cleanName.length() > 120 ? cleanName.substring(0, 120) : cleanName;
    }

    /** 相对扫描根的路径段（统一小写，用于规则匹配）。 */
    public static List<String> relSegments(Path root, File file) {
        List<String> out = new ArrayList<>();
        Path rel;
        try {
            rel = root.relativize(file.toPath());
        } catch (IllegalArgumentException e) {
            return out;
        }
        // YY-COLL-01 说明：这里只做只读遍历（不新增/删除集合元素），不存在并发修改风险；
        // 返回的是新建的 out 列表，规则按 removeIf 口径的静态匹配属于误报。
        for (Path seg : rel) {
            // add by ydlixd 20261210 命名规范：原名 s 改为 segmentText（YY-NAME-02）
            String segmentText = seg.toString();
            if (!segmentText.isEmpty()) out.add(segmentText.toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** 相邻两段是否命中平台运行时数据目录。 */
    public static boolean isRuntimeDataDir(List<String> segments) {
        for (int i = 0; i + 1 < segments.size(); i++) {
            // add by ydlixd 20261210 命名规范：原名 a/b 改为 prevSegment/nextSegment（YY-NAME-02）
            String prevSegment = segments.get(i);
            String nextSegment = segments.get(i + 1);
            for (String[] pair : RUNTIME_DATA_SEGMENTS) {
                if (pair[0].equals(prevSegment) && pair[1].equals(nextSegment)) return true;
            }
        }
        return false;
    }

    /** 目录是否应跳过：通用排除目录，或平台运行时数据目录。 */
    public static boolean isExcludedDir(Path root, File dir) {
        String name = dir.getName().toLowerCase(Locale.ROOT);
        if (EXCLUDE_DIRS.contains(name)) return true;
        return isRuntimeDataDir(relSegments(root, dir));
    }

    /**
     * add by ydlixd 20261208：单文件是否属于「自动修复引擎的样例 / 知识库」。
     *
     * <p>见 {@link #FIXTURE_FILE_SUFFIXES}：这两个文件里的漏洞代码是故意写的，
     * 必须在扫描阶段整体排除，不要通过改写字符串去规避规则（会破坏自测与知识库展示）。
     */
    public static boolean isFixtureFile(Path root, File file) {
        if (file == null) return false;
        String rel = relPath(root, file).toLowerCase(Locale.ROOT);
        for (String suffix : FIXTURE_FILE_SUFFIXES) {
            if (rel.endsWith(suffix)) return true;
        }
        return false;
    }

    /**
     * 源码文件的相对路径（相对扫描根，正斜杠分隔）。
     * 用它替代绝对路径写入问题清单，报告只呈现项目内路径，
     * 既不会让读者误以为报告里混入了别的系统，也避免泄露服务器目录。
     */
    public static String relPath(Path root, File file) {
        try {
            String rel = root.relativize(file.toPath()).toString().replace('\\', '/');
            return rel.isEmpty() ? file.getName() : rel;
        } catch (IllegalArgumentException e) {
            return file.getName();
        }
    }

    /**
     * 展示用路径：把历史数据里的绝对路径裁剪成项目内相对路径。
     *
     * <p>本次升级前入库的问题明细记录的是 {@code D:/.../data/work/<任务号>/src/...} 这类
     * 服务器绝对路径，重新生成报告时仍会原样出现。这里对绝对路径截取最后一个
     * {@code /src/} 之后的部分（即项目内路径）；已经是相对路径的保持原样。
     */
    public static String displayPath(String stored) {
        if (stored == null || stored.isBlank()) return "";
        // add by ydlixd 20261210 命名规范：原名 s 改为 slashPath、i 改为 srcIdx（YY-NAME-02）
        String slashPath = stored.replace('\\', '/');
        boolean absolute = slashPath.matches("^[A-Za-z]:/.*") || slashPath.startsWith("/") || slashPath.startsWith("//");
        if (!absolute) return slashPath;
        int srcIdx = slashPath.lastIndexOf("/src/");
        if (srcIdx >= 0 && srcIdx + 5 < slashPath.length()) return slashPath.substring(srcIdx + 5);
        int slash = slashPath.lastIndexOf('/');
        return slash >= 0 && slash + 1 < slashPath.length() ? slashPath.substring(slash + 1) : slashPath;
    }

    /** 文本中的绝对路径（Windows 盘符形式）；前面的负向断言避免把 http:// 之类的协议头误判为盘符。 */
    private static final Pattern ABS_PATH =
            Pattern.compile("(?<![A-Za-z0-9+._-])[A-Za-z]:[\\\\/][^\\s:'\"<>|*?]*");

    /**
     * 把一段文本（证据、代码摘录）里出现的绝对路径统一裁剪为项目内相对路径。
     * 历史问题明细的证据是「绝对路径:行号 代码片段」，只改 filePath 是不够的。
     */
    public static String displayText(String text) {
        if (text == null || text.isEmpty()) return text;
        Matcher m = ABS_PATH.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(displayPath(m.group())));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // add by ydlixd 20261208 SEC-07：含凭据 / 密钥的敏感文件写入后必须收紧权限。
    //
    // 原风险：ScanService（临时 git 凭据）、GitCli（临时 git 凭据）、SecretBox（AES 密钥文件）
    //        三个写入点各自复制了一份「setReadable(false,false) + setReadable(true,true)」，
    //        且都不校验返回值：Windows 上 setReadable 经常返回 false 却不抛异常，POSIX 上
    //        根本没走 chmod（受 umask 影响可能是 0644），结果是明文口令/密钥可能被本机
    //        其他用户读取，失败时也没有任何日志痕迹。
    // 新行为：统一走下面这一个实现，失败一律 WARN，并把结果返回给调用方。
    // ------------------------------------------------------------------

    /**
     * 把已写入的敏感文件收紧为「仅当前用户可读」（add by ydlixd 20261208）。
     *
     * <ol>
     *   <li>POSIX 平台：直接 {@code Files.setPosixFilePermissions} 设置 {@code rw-------}（0600）；</li>
     *   <li>非 POSIX（Windows）：先用 {@code setReadable} 撤销所有人读权限、只授予属主，
     *       再用 {@link AclFileAttributeView} 去掉其他主体（Everyone / Users / 其他本机账号）的授权，
     *       保留属主与 SYSTEM / Administrators 这类不可随意删除的内置主体；</li>
     *   <li>任何一步失败都不静默：打 WARN 并返回 false，调用方可据此再补一条业务日志。</li>
     * </ol>
     *
     * @param file 已写入的敏感文件
     * @param what 业务描述（用于日志定位，例如“临时 git 凭据文件”）
     * @return 是否已确认收紧为「仅当前用户可读」
     */
    public static boolean restrictToOwner(Path file, String what) {
        if (file == null) return false;
        String label = (what == null || what.isBlank()) ? "敏感文件" : what;
        try {
            if (Files.getFileStore(file).supportsFileAttributeView(PosixFileAttributeView.class)) {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
                return true;
            }
        } catch (Exception e) {
            // 例如文件已被删除、或平台声称支持 POSIX 但实际调用失败：继续走 Windows 兜底
            log.warn("{}权限收紧失败（POSIX 0600）：{}；改为 Windows ACL / setReadable 兜底", label, e.getMessage());
        }
        return restrictNonPosix(file, label);
    }

    /** Windows 等非 POSIX 平台的兜底实现：setReadable 只留属主 + 去掉 ACL 里其他主体的授权。 */
    private static boolean restrictNonPosix(Path file, String label) {
        // add by ydlixd 20261208 修复 SEC-07 二次回归：
        // 原实现先 setReadable(false,false)+setReadable(true,true)，在 Windows 上会把属主 ACE
        // 重写为「仅读」（并且等价于置 DOS 只读属性），导致随后对同一文件写入/移动抛
        // AccessDeniedException —— 实测会让 SecretBox 初始化失败、服务起不来。
        // 新行为：只做「删除其他主体的 ACL 条目」，完全不动属主权限与 DOS 属性；
        // 没有 ACL 视图时返回 false，由调用方记 WARN，绝不为了收紧权限而破坏功能。
        boolean aclOk = false;
        try {
            aclOk = pruneForeignAcl(file);
        } catch (Exception e) {
            log.warn("{}权限收紧失败（ACL）：{}", label, e.getMessage());
        }
        if (!aclOk) {
            log.warn("{}权限未完全收紧为「仅当前用户可读」，请确认 data 目录未被其他本机用户访问：{}",
                    label, file);
        }
        return aclOk;
    }

    /**
     * 去掉 ACL 中除属主与内置主体（SYSTEM / Administrators）之外的授权。
     *
     * <p>只做「删除条目」，保留原有顺序，避免 Windows 的 ACL 规范化顺序校验失败；
     * 没有 ACL 视图（非 NTFS 等）时返回 false，由调用方按未收紧处理。
     */
    private static boolean pruneForeignAcl(Path file) throws IOException {
        AclFileAttributeView view = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (view == null) return false;
        UserPrincipal owner = view.getOwner();
        List<AclEntry> acl = view.getAcl();
        List<AclEntry> kept = new ArrayList<>(acl.size());
        for (AclEntry entry : acl) {
            UserPrincipal principal = entry.principal();
            boolean isOwner = principal != null && owner != null && principal.equals(owner);
            if (isOwner || isBuiltinPrincipal(principal)) kept.add(entry);
        }
        if (kept.isEmpty()) {
            // 既没有属主也没有内置主体的授权：整体清空会连自己的读取权限一起删掉，宁可不动，
            // 由 setReadable 的结果决定是否算收紧成功。
            return false;
        }
        if (kept.size() != acl.size()) view.setAcl(kept);
        return true;
    }

    /** SYSTEM / Administrators / BUILTIN\* 属于系统内置主体，删除它们的授权会导致系统无法维护该文件。 */
    private static boolean isBuiltinPrincipal(UserPrincipal principal) {
        if (principal == null) return false;
        String name = principal.getName().toLowerCase(Locale.ROOT);
        return name.endsWith("\\system") || name.contains("administrators") || name.startsWith("builtin\\");
    }
}
