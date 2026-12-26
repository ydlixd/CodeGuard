package com.cpcm.cr.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;

/**
 * 轻量 SVN 命令封装（add by ydlixd 20261210）。
 *
 * <p>与 {@link GitCli} 保持同样的口径：统一超时、合并标准错误、返回退出码、输出脱敏。
 * 原系统只有 Git 拉取能力，SVN 仓库既不能录入也不能扫描；这里补齐命令行层，
 * 供「仓库接入」的连通性测试与扫描时的源码导出共用。
 *
 * <p>注意：svn 的导出进度会持续写标准输出，若先等待进程再读取会因管道缓冲写满而互相等待，
 * 因此这里用共享线程池中的线程同步读取输出，再对进程本身做超时控制。
 */
@Slf4j
public final class SvnCli {

    /**
     * add by ydlixd 20261210 修复 CONC-01：svn 输出读取改为类级共享线程池，不再在每个请求里 new Thread。
     *
     * <p>原风险：连通性测试、提交枚举、扫描导出都会走到本方法，原实现在请求链路里
     * {@code new Thread(...)} 读管道——线程数随请求线性增长，线程创建/销毁开销压到用户请求上，
     * 一旦 join 遗漏或超时路径提前返回，线程还会漏在进程里。
     * <p>新行为：全进程共享一个<b>缓存线程池</b>（池内线程空闲 60 秒自动回收，按需复用），
     * 「边读输出边等进程、超时强制结束进程」的语义完全不变；读取异常只记 DEBUG，
     * 不影响返回码与已读到的输出。应用关闭时由 {@link #shutdownReaders()} 优雅关闭。
     */
    private static final ExecutorService OUTPUT_READERS = Executors.newCachedThreadPool(r -> {
        // 这里只造线程工厂：线程由池创建并复用，不是「每请求一条线程」
        Thread t = new Thread(r, "svn-output-reader");
        t.setDaemon(true);
        return t;
    });

    public static final class Result {
        public final int code;
        public final String out;
        public Result(int code, String out) { this.code = code; this.out = out; }
    }

    private SvnCli() { }

    /**
     * 执行 svn 命令。
     *
     * @param cmd      完整命令（首元素为 svn 客户端路径，见 {@code cpcm.svn.client-path}）
     * @param dir      工作目录，可为 null
     * @param timeoutSeconds 超时秒数；超时后强制结束进程
     * @param stdin    需要写入标准输入的内容（用于 --password-from-stdin，避免口令出现在进程列表），可为 null
     */
    public static Result run(List<String> cmd, Path dir, int timeoutSeconds, String stdin, Map<String, String> env) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
            if (dir != null) pb.directory(dir.toFile());
            // 固定英文输出，便于把 svn 报错翻译成可操作的中文提示
            pb.environment().put("LANG", "C");
            pb.environment().put("LC_ALL", "C");
            if (env != null) pb.environment().putAll(env);
            Process p = pb.start();

            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            // add by ydlixd 20261210 修复 CONC-01：读取任务提交到共享线程池，调用线程只等结果，不再自建线程
            Future<?> reader = OUTPUT_READERS.submit(() -> {
                try (InputStream in = p.getInputStream()) {
                    in.transferTo(buf);
                } catch (IOException e) {
                    // add by ydlixd 20261210 修复 EXC-01：原来 catch 体只有注释、不留任何线索。
                    // 新行为：DEBUG 记录「读 svn 输出时流已关闭」，属正常情况（进程被强制结束读到 EOF），
                    // 不影响已读到的输出与返回码。
                    log.debug("读取 svn 输出时连接已关闭（进程结束或已被强制结束）：{}", e.toString());
                }
            });

            try (OutputStream os = p.getOutputStream()) {
                if (stdin != null) os.write(stdin.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                // add by ydlixd 20261210 修复 EXC-01：未使用 --password-from-stdin 时客户端不读标准输入，
                // 关闭管道报错属正常；仍留 DEBUG 便于确认「口令是否真的写进去了」。
                log.debug("向 svn 标准输入写入失败（未使用 --password-from-stdin 时属正常）：{}", e.toString());
            }

            boolean done = p.waitFor(Math.max(5, timeoutSeconds), TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                p.waitFor(5, TimeUnit.SECONDS);
                joinQuietly(reader, 2000);
                // 不在消息里拼接完整命令：老客户端回退方式会把口令放进 --password 参数
                return new Result(-1, "SVN 操作超时（超过 " + timeoutSeconds + " 秒）：请检查地址、网络或代理设置");
            }
            joinQuietly(reader, 3000);
            return new Result(p.exitValue(), buf.toString(StandardCharsets.UTF_8));
        } catch (IOException | InterruptedException e) {
            // add by ydlixd 20261210 修复 EXC-03：异常消息会经接口回传前端，原始异常里常带本机绝对路径
            // （D:\...\data\work\...）与命令输出，属于内部信息泄露。
            // 新行为：详细异常只进服务端日志，对外只给通用文案 + 追踪码；退出码仍为 -1（语义不变）。
            // add by ydlixd 20261210：被中断时恢复中断标记（原实现丢失标记，上层无法感知停机）
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            String trace = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            log.error("SVN 执行失败 traceId={}", trace, e);
            return new Result(-1, "SVN 执行失败，请稍后重试或联系管理员（追踪码 " + trace + "）");
        }
    }

    /**
     * 等待输出读取完成（add by ydlixd 20261210 修复 CONC-01）。
     *
     * <p>超时/中断都不抛给调用方：进程可能已被强制结束，此时按「已读到的部分输出」继续处理，
     * 与原实现 {@code reader.join(...)} 的容错口径一致。
     */
    private static void joinQuietly(Future<?> reader, long millis) {
        try {
            reader.get(millis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            log.debug("等待 svn 输出读取超时（{} ms），按已读到的部分输出处理", millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.debug("等待 svn 输出读取被中断，按已读到的部分输出处理");
        } catch (ExecutionException | RuntimeException e) {
            log.debug("读取 svn 输出任务异常结束，按已读到的部分输出处理：{}", e.toString());
        }
    }

    /**
     * 关闭输出读取线程池（add by ydlixd 20261210 修复 CONC-01）。
     *
     * <p>本类是工具类而非 Spring Bean，无法直接写 {@code @PreDestroy}；由持有 svn 调用链的
     * {@code ScanService#shutdownPools()} 在应用关闭时调用，达到同样的「先停止收任务、再等在途任务收尾、
     * 最后强制关闭」效果。池内线程均为 daemon，不会阻塞 JVM 退出。
     */
    public static void shutdownReaders() {
        if (OUTPUT_READERS.isShutdown()) return;
        OUTPUT_READERS.shutdown();
        try {
            if (!OUTPUT_READERS.awaitTermination(5, TimeUnit.SECONDS)) {
                OUTPUT_READERS.shutdownNow();
                log.warn("svn-output-reader 线程池 5 秒内未结束，已强制关闭");
            }
        } catch (InterruptedException e) {
            OUTPUT_READERS.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /** 输出脱敏：去掉可能回显的口令与 URL 内嵌账号。 */
    public static String mask(String out, String password) {
        // add by ydlixd 20261210 命名规范：原名 s 改为 maskedText（YY-NAME-02）
        String maskedText = out == null ? "" : out;
        if (password != null && !password.isEmpty()) maskedText = maskedText.replace(password, "***");
        return maskedText.replaceAll("://[^/@\\s]+:[^/@\\s]+@", "://***@");
    }
}
