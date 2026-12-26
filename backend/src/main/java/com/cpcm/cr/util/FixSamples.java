package com.cpcm.cr.util;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 问题修复样例库：给「问题列表 → 详情」提供具体修复步骤与代码样例（修复前 / 修复后）。
 *
 * <p>按规则 ID 命中内置样例；未收录的规则按分类给出通用整改模板，
 * 并始终把问题自身的证据代码作为「当前代码」展示，方便对照修改。
 */
public final class FixSamples {

    private FixSamples() { }

    /** ruleId → {修复步骤, 修复前, 修复后, 规范参考} */
    private static final Map<String, String[]> SAMPLES = new LinkedHashMap<>();

    static {
        put("SEC-01", "1) 立即轮换已泄露的口令/令牌；2) 移到配置中心或环境变量；3) 清理提交历史中的明文。",
                "String url = \"jdbc:mysql://10.0.0.9:3306/db?user=root&password=123456\";",
                "String url = System.getenv(\"DB_URL\");  // 由环境变量/配置中心注入，代码中不出现口令",
                "OWASP A02 敏感数据泄露；等保 2.0 身份鉴别");
        put("SEC-02", "1) 禁止把 SQL 语句作为入参；2) 确需动态查询时改为参数化 + 字段白名单。",
                "public List<Map> query(String sql) { return jdbc.queryForList(sql); }",
                "public List<User> list(String name) {\n    return jdbc.query(\"select id,name from user where name=?\",\n        new Object[]{name}, USER_MAPPER);\n}",
                "OWASP Top 10 A03 注入");
        put("SEC-03", "1) MyBatis 中 ${} 改为 #{}；2) 动态表名/列名用白名单枚举映射，不要拼接外部输入。",
                "<select id=\"list\">select * from user order by ${orderField}</select>",
                "<select id=\"list\">select * from user order by ${orderField}</select>\n"
                        + "<!-- 改为：在 Java 层把排序字段映射为固定值，例如 id/create_time，再传入 -->\n"
                        + "<choose><when test=\"order=='ct'\">create_time</when><otherwise>id</otherwise></choose>",
                "MyBatis 官方文档：${} 为字符串直接拼接");
        put("SEC-04", "1) 内网地址/端口外置到配置；2) 生产环境禁止硬编码 localhost/127.0.0.1。",
                "String url = \"http://127.0.0.1:8080/api\";",
                "String url = config.getBaseUrl();  // 由 application.yml / 配置中心按环境注入",
                "团队配置管理规范");
        put("SEC-05", "1) 改用 JSON 反序列化；2) 必须用 Java 序列化时开启 ObjectInputFilter 白名单。",
                "Object o = new ObjectInputStream(in).readObject();",
                "ObjectMapper om = new ObjectMapper();\nUser u = om.readValue(in, User.class);  // 类型明确、无反序列化漏洞",
                "CWE-502 不可信数据反序列化");
        put("SEC-06", "1) 日志中对敏感字段脱敏；2) 禁止打印登录口令、身份证、卡号。",
                "log.info(\"login user={}, pwd={}\", user, pwd);",
                "log.info(\"login user={}, pwd={}\", user, \"******\");",
                "个人信息保护法 / 等保 2.0");
        put("SQL-01", "1) 显式列出字段，禁止 SELECT *；2) 只取业务需要的列，减少回表。",
                "select * from pts_main_invoicerule where isenable='1'",
                "select id, rule_name, isenable from pts_main_invoicerule where isenable='1'",
                "《阿里巴巴 Java 开发手册》MySQL 规约");
        put("SQL-02", "1) 统一数据库方言；2) 用应用层实现跨库函数差异，或按方言维护多份 SQL。",
                "select CONVERT(reductrate*100, DECIMAL(10,4)) from cs_base_tax",
                "select round(reductrate*100, 4) from cs_base_tax   -- 通用写法，避免方言函数",
                "数据库兼容性规范");
        put("SQL-03", "1) IN 列表用 foreach 生成占位符；2) 禁止把列表拼进 SQL 文本。",
                "String in = ids.stream().collect(Collectors.joining(\",\"));\nString sql = \"select * from t where id in (\" + in + \")\";",
                "<select id=\"byIds\">select * from t where id in\n  <foreach collection=\"ids\" item=\"id\" open=\"(\" separator=\",\" close=\")\">#{id}</foreach>\n</select>",
                "MyBatis foreach 规范");
        put("EXC-01", "1) 空 catch 至少要记录日志；2) 能降级的做降级，不能处理的向上抛业务异常。",
                "try { save(); } catch (Exception e) { }",
                "try {\n    save();\n} catch (Exception e) {\n    log.error(\"保存失败，orderNo={}\", orderNo, e);\n    throw new BizException(\"保存失败，请稍后重试\", e);\n}",
                "《阿里巴巴 Java 开发手册》异常处理");
        put("EXC-02", "1) 不要直接抛 RuntimeException；2) 使用带业务语义的自定义异常并保留 cause。",
                "throw new RuntimeException(\"deep clone error\" + e.getMessage());",
                "throw new BizException(\"对象克隆失败\", e);  // 业务异常 + 原始堆栈",
                "《阿里巴巴 Java 开发手册》异常规约");
        put("EXC-03", "1) 对外不返回异常堆栈/数据库错误；2) 统一错误码 + 友好提示。",
                "return this.buildError(\"msg\", e.getMessage(), FAIL);",
                "log.error(\"接口异常\", e);\nreturn Result.error(500, \"系统繁忙，请稍后重试\");",
                "OWASP A04 不安全设计");
        put("LOG-01", "1) System.out/err 改为 SLF4J 日志；2) 按级别输出，参数化避免拼接。",
                "System.out.println(\"list \" + name);",
                "private static final Logger log = LoggerFactory.getLogger(UserController.class);\nlog.info(\"查询用户列表 name={}\", name);",
                "《阿里巴巴 Java 开发手册》日志规约");
        put("LOG-02", "1) printStackTrace 改为 log.error(\"描述\", e)；2) 保留异常对象以便打印堆栈。",
                "e.printStackTrace();",
                "log.error(\"解析配置失败\", e);",
                "SLF4J 使用规范");
        put("TX-01", "1) @Transactional 显式声明 rollbackFor = Exception.class；2) 确认方法被 Spring 代理调用。",
                "@Transactional\npublic void save() { ... }",
                "@Transactional(rollbackFor = Exception.class)\npublic void save() { ... }",
                "Spring 事务规范");
        put("TX-02", "1) catch 后不要吞异常；2) 需要回滚时重新抛出或标记 setRollbackOnly。",
                "try { update(); } catch (Exception e) { log.warn(\"更新失败\"); }",
                "try {\n    update();\n} catch (Exception e) {\n    log.error(\"更新失败，触发回滚\", e);\n    throw new BizException(\"更新失败\", e);\n}",
                "事务一致性规范");
        put("QA-02", "1) TODO/FIXME 建单跟踪；2) 短期无法处理时改为明确的后续说明并挂责任人。",
                "// TODO: Add key info fields",
                "// FIXME(zhangsan, 2026-01-15, JIRA-1234)：补充 keyInfo 字段，随下个版本上线",
                "技术债管理规范");
        put("QA-03", "1) 拆分超大类/文件；2) 按职责拆 service / helper，单文件建议 < 800 行。",
                "一个类 1500 行，混杂校验、转换、持久化逻辑",
                "拆为 OrderValidator（校验）、OrderConverter（转换）、OrderRepository（持久化）",
                "《阿里巴巴 Java 开发手册》单一职责");
        put("QA-04", "1) 局部变量用 StringBuilder；2) 多线程共享才需要考虑 StringBuffer。",
                "StringBuffer sb = new StringBuffer(\"接口异常\");",
                "StringBuilder sb = new StringBuilder(\"接口异常\");",
                "《阿里巴巴 Java 开发手册》");
        put("QA-05", "1) 调用链上判空或用 Optional；2) 明确契约并在入口校验。",
                "result.getDetailMsg().putAll(vo.getSublist());",
                "if (result.getDetailMsg() != null && vo.getSublist() != null) {\n    result.getDetailMsg().putAll(vo.getSublist());\n}",
                "CWE-476 空指针解引用");
        put("CONC-01", "1) 请求链路中不要 new Thread；2) 改用受管线程池或 @Async。",
                "new Thread(() -> doWork()).start();",
                "@Async(\"bizExecutor\")\npublic void doWorkAsync() { doWork(); }",
                "《阿里巴巴 Java 开发手册》线程池规约");
        put("CONC-02", "1) 线程池统一由容器管理；2) 禁止每次请求创建线程池。",
                "ExecutorService pool = Executors.newFixedThreadPool(10);",
                "// 配置类中单例注入，由 Spring 管理生命周期\n@Bean(\"bizExecutor\")\nThreadPoolTaskExecutor bizExecutor() { ... }",
                "《阿里巴巴 Java 开发手册》");
        put("CONC-03", "1) 用 DateTimeFormatter（线程安全）；2) 或把 SimpleDateFormat 放 ThreadLocal。",
                "SimpleDateFormat sdf = new SimpleDateFormat(\"yyyy-MM-dd\");",
                "DateTimeFormatter fmt = DateTimeFormatter.ofPattern(\"yyyy-MM-dd\");\nString s = LocalDate.now().format(fmt);",
                "JDK 文档：SimpleDateFormat 非线程安全");
        put("CONC-04", "1) 用 try-with-resources 关闭流/连接；2) 异常路径也要释放资源。",
                "FileInputStream in = new FileInputStream(f);\nint b = in.read();",
                "try (FileInputStream in = new FileInputStream(f)) {\n    int b = in.read();\n}",
                "《阿里巴巴 Java 开发手册》资源释放");
        put("ARCH-01", "1) Controller 不直连数据库；2) 增加 Service 层封装业务与事务。",
                "@RestController class UserController { private JdbcTemplate jdbc; ... }",
                "@RestController class UserController {\n    private final UserService userService;\n    @GetMapping(\"/list\") public List<User> list() { return userService.list(); }\n}",
                "分层架构规范");
        put("ARCH-02", "1) 移除备份/沙箱代码；2) 需要保留时移到独立的实验目录且不参与编译。",
                "src/main/java/.../temp/ 下存在 xxx_backup、xxx_old 类",
                "删除历史副本（版本库已有记录）；确需实验的代码放到独立分支或 sandbox 模块",
                "代码库整洁性规范");
        put("ARCH-03", "1) 控制层只做参数校验与编排；2) 业务逻辑下沉到 Service。",
                "Controller 中直接写 200 行业务判断与 SQL",
                "Controller 只做 DTO 转换与调用；业务规则放 Service，事务注解加在 Service",
                "分层架构规范");
        put("FE-QA-02", "1) 删除 console.log/debugger；2) 需要保留调试信息时用统一日志封装并按环境开关。",
                "console.log('loaded'); debugger;",
                "// 已移除调试语句；必要时使用 logger.debug（生产环境关闭）",
                "前端工程规范");
        put("FE-QA-03", "1) 用 === 替代 ==；2) 变量声明用 let/const，禁止 var。",
                "if (props.status == '401') return null;",
                "if (props.status === '401') return null;",
                "ESLint eqeqeq / no-var");
        put("FE-QA-04", "1) window.open 前做 URL 白名单；2) 不用拼接的字符串直接打开新窗口。",
                "window.open('/page?url=' + params.url);",
                "const url = new URL('/page', location.origin);\nif (!ALLOW_LIST.includes(params.target)) return;\nwindow.open(url.toString(), '_blank', 'noopener');",
                "CWE-601 开放重定向");
        put("FE-QA-05", "1) JSON.parse 加 try/catch；2) 不解析不可信来源的字符串。",
                "const data = JSON.parse(raw);",
                "let data;\ntry { data = JSON.parse(raw); } catch (e) { data = null; }",
                "前端健壮性规范");
        put("FE-SEC-01", "1) 前端不存放令牌/密钥；2) 需要通过后端代理，避免密钥进入源码与打包产物。",
                "const V_TOKEN = \"V-Token-abcdef1234567890\";",
                "// 前端不持有令牌；由后端接口代理，令牌存服务端配置",
                "OWASP A02 敏感数据泄露");
        put("FE-SEC-03", "1) 禁用 dangerouslySetInnerHTML / v-html 直插；2) 必须渲染富文本时先做白名单净化（DOMPurify）。",
                "return <div dangerouslySetInnerHTML={{__html: props.html}} />;",
                "import DOMPurify from 'dompurify';\nreturn <div dangerouslySetInnerHTML={{__html: DOMPurify.sanitize(props.html)}} />;",
                "CWE-79 跨站脚本");
        put("FE-SEC-05", "1) 前端不写内网地址；2) 通过环境变量/网关前缀访问。",
                "const baseURL = 'http://127.0.0.1:8083/api';",
                "const baseURL = import.meta.env.VITE_API_BASE;",
                "前端配置管理规范");
        put("CFG-01", "1) 平台地址改为配置项；2) 不同环境通过配置文件区分。",
                "String url = \"http://127.0.0.1:8083/reports\";",
                "String url = platformProps.getReportUrl();  // application.properties 中按环境配置",
                "配置管理规范");
        put("VULN-SQLI", "1) 参数化查询；2) 禁止拼接外部输入；3) 排序/表名走白名单。",
                "stmt.executeQuery(\"select * from t where id=\" + id);",
                "PreparedStatement ps = conn.prepareStatement(\"select * from t where id=?\");\nps.setString(1, id);",
                "CWE-89 SQL 注入");
        put("VULN-CMD", "1) 避免调用 shell；2) 使用参数数组 + 白名单；3) 不拼接用户输入。",
                "Runtime.getRuntime().exec(\"ls \" + userPath);",
                "ProcessBuilder pb = new ProcessBuilder(\"ls\", safeDir);  // 参数分离 + 目录白名单校验\npb.start();",
                "CWE-78 命令注入");
        put("VULN-PATH", "1) 规范化路径并校验前缀；2) 拒绝 .. 与绝对路径；3) 限定在允许根目录下。",
                "new File(baseDir, request.getParameter(\"name\"));",
                "Path p = Paths.get(baseDir).resolve(name).normalize();\nif (!p.startsWith(Paths.get(baseDir))) throw new BizException(\"非法路径\");",
                "CWE-22 路径穿越");
        put("VULN-XXE", "1) 关闭 DTD 与外部实体；2) 设置 FEATURE_SECURE_PROCESSING。",
                "DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();\nDocumentBuilder b = f.newDocumentBuilder();",
                "DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();\nf.setFeature(\"http://apache.org/xml/features/disallow-doctype-decl\", true);\nf.setXIncludeAware(false);\nf.setExpandEntityReferences(false);",
                "CWE-611 XXE");
        put("VULN-SSRF", "1) 目标地址白名单；2) 禁止跟随重定向；3) 禁止访问内网/元数据地址。",
                "restTemplate.getForObject(request.getParameter(\"url\"), String.class);",
                "if (!URL_ALLOW_LIST.contains(host)) throw new BizException(\"非法地址\");\nrestTemplate.getForObject(checkedUrl, String.class);",
                "CWE-918 SSRF");
        put("VULN-CRYPTO", "1) 用 AES-GCM / SHA-256；2) 淘汰 DES/MD5/SHA-1；3) 密钥托管到 KMS。",
                "Cipher c = Cipher.getInstance(\"DES\");\nMessageDigest md = MessageDigest.getInstance(\"MD5\");",
                "Cipher c = Cipher.getInstance(\"AES/GCM/NoPadding\");\nMessageDigest md = MessageDigest.getInstance(\"SHA-256\");",
                "CWE-327 使用脆弱加密算法");
        put("VULN-AUTHZ", "1) 接口加鉴权注解；2) 校验资源归属（用户/租户）；3) 默认拒绝。",
                "@PostMapping(\"/admin/delete\")\npublic void delete(Long id) { repo.deleteById(id); }",
                "@PreAuthorize(\"hasRole('ADMIN')\")\n@PostMapping(\"/admin/delete\")\npublic void delete(Long id) { ... }",
                "CWE-862 缺少授权");
        put("VULN-RANDOM", "1) 安全场景用 SecureRandom；2) 不用 Math.random 生成令牌。",
                "String token = String.valueOf(new Random().nextLong());",
                "byte[] b = new byte[32];\nnew SecureRandom().nextBytes(b);\nString token = Base64.getUrlEncoder().encodeToString(b);",
                "CWE-338 不安全的随机数");
        put("VULN-UPLOAD", "1) 校验类型与大小；2) 重命名，不落原始文件名；3) 存储目录不可执行。",
                "file.transferTo(new File(uploadDir, file.getOriginalFilename()));",
                "String ext = allowedExt(file.getOriginalFilename());\nPath dst = Paths.get(uploadDir).resolve(UUID.randomUUID() + ext);\nfile.transferTo(dst);",
                "CWE-434 危险文件上传");
        put("VULN-TLS", "1) 启用证书与主机名校验；2) 不用 TrustAll；3) 使用系统信任库。",
                "client.setHostnameVerifier((h, s) -> true);",
                "// 使用默认校验即可；如需自定义证书，导入到信任库而不是关闭校验\nHttpClient.newBuilder().sslContext(SSLContext.getDefault());",
                "CWE-295 证书校验不当");
        put("GIT-01", "1) 提交信息遵循 Conventional Commits；2) 格式：type(scope): subject。",
                "update code",
                "fix(scan): 修复空 catch 导致异常被吞的问题",
                "Conventional Commits 1.0.0");
    }

    private static void put(String ruleId, String steps, String before, String after, String ref) {
        SAMPLES.put(ruleId, new String[]{steps, before, after, ref});
    }


    /** VULN 技能包规则 → 内置样例别名（内容相同，统一维护一份） */
    private static final Map<String, String> ALIAS = Map.ofEntries(
            Map.entry("VULN-001", "VULN-SQLI"),
            Map.entry("VULN-002", "VULN-CMD"),
            Map.entry("VULN-003", "VULN-PATH"),
            Map.entry("VULN-004", "SEC-05"),
            Map.entry("VULN-005", "VULN-XXE"),
            Map.entry("VULN-006", "VULN-SSRF"),
            Map.entry("VULN-007", "FE-QA-04"),
            Map.entry("VULN-008", "FE-SEC-03"),
            Map.entry("VULN-010", "VULN-CRYPTO"),
            Map.entry("VULN-011", "SEC-01"),
            Map.entry("VULN-012", "SEC-06"),
            Map.entry("VULN-013", "VULN-AUTHZ"),
            Map.entry("VULN-014", "VULN-RANDOM"),
            Map.entry("VULN-015", "CONC-04"),
            Map.entry("VULN-017", "QA-05"),
            Map.entry("VULN-018", "EXC-01"),
            Map.entry("VULN-019", "TX-01"),
            Map.entry("VULN-021", "VULN-UPLOAD"),
            Map.entry("VULN-022", "SEC-06"),
            Map.entry("VULN-023", "SEC-04"),
            Map.entry("VULN-024", "VULN-TLS"));

    /** 分类级通用模板（规则未收录时使用）。 */
    private static final Map<String, String[]> BY_CATEGORY = new LinkedHashMap<>();

    static {
        BY_CATEGORY.put("安全合规", new String[]{
                "1) 确认输入是否可控；2) 对输入做白名单校验与参数化；3) 收口统一的校验入口。",
                "process(userInput);",
                "if (!ALLOW_LIST.contains(userInput)) throw new BizException(\"非法参数\");\nprocess(userInput);",
                "OWASP Top 10 / 等保 2.0"});
        BY_CATEGORY.put("异常与日志", new String[]{
                "1) 异常必须记录上下文；2) 日志用参数化占位符；3) 敏感字段脱敏。",
                "log.info(\"user \" + id);",
                "log.info(\"user={}\", id);",
                "《阿里巴巴 Java 开发手册》日志规约"});
        BY_CATEGORY.put("数据库与 SQL", new String[]{
                "1) 显式列名与参数化；2) 避免 SELECT * 与大事务；3) 确认索引可用。",
                "select * from user where name = '\" + name + \"'",
                "select id, name from user where name = ?",
                "MySQL 使用规范"});
        BY_CATEGORY.put("并发与资源", new String[]{
                "1) 资源用 try-with-resources；2) 线程由容器管理；3) 共享状态加锁或改无状态。",
                "new Thread(r).start();",
                "executor.execute(r);  // 受管线程池",
                "《阿里巴巴 Java 开发手册》并发处理"});
        BY_CATEGORY.put("事务一致性", new String[]{
                "1) 事务方法加 rollbackFor；2) 不吞异常；3) 跨库操作补补偿机制。",
                "@Transactional\npublic void save() {}",
                "@Transactional(rollbackFor = Exception.class)\npublic void save() {}",
                "Spring 事务规范"});
        BY_CATEGORY.put("代码质量", new String[]{
                "1) 按规范重构；2) 补充单元测试；3) 提交前跑静态检查。",
                "// 原实现",
                "// 按规范重写并补充单测",
                "《阿里巴巴 Java 开发手册》"});
    }

    /**
     * 生成修复建议。
     *
     * @param ruleId   规则 ID
     * @param category 分类
     * @param evidence 问题证据（作为“当前代码”展示）
     * @param remediation 规则自带的整改建议
     */
    public static Map<String, Object> advice(String ruleId, String category, String evidence, String remediation) {
        String rid = ruleId == null ? null : ruleId.trim();
        if (rid != null && !SAMPLES.containsKey(rid) && ALIAS.containsKey(rid)) rid = ALIAS.get(rid);
        String[] s = rid == null ? null : SAMPLES.get(rid);
        boolean matched = s != null;
        if (s == null) {
            String cat = category == null ? "" : category.trim();
            s = BY_CATEGORY.get(cat);
            if (s == null) {
                // 分类关键字兜底
                for (Map.Entry<String, String[]> e : BY_CATEGORY.entrySet()) {
                    if (!cat.isEmpty() && (cat.contains(e.getKey()) || e.getKey().contains(cat))) { s = e.getValue(); break; }
                }
            }
            if (s == null) s = BY_CATEGORY.get("代码质量");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("matched", matched);
        out.put("steps", s[0]);
        out.put("currentCode", evidence == null ? "" : evidence);
        out.put("beforeCode", s[1]);
        out.put("afterCode", s[2]);
        out.put("reference", s[3]);
        out.put("remediation", remediation == null ? "" : remediation);
        return out;
    }

    /** 供前端选择规则时预览（可选能力）。 */
    public static List<String> supportedRules() {
        return List.copyOf(SAMPLES.keySet());
    }
}
