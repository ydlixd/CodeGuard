package com.cpcm.cr.util;

import com.cpcm.cr.entity.Finding;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 漏洞知识库：为「问题详情」提供尽可能详细的风险说明与修复方案。
 *
 * <p>add by ydlixd 20261208：二次审计要求问题详情不只给一句“建议整改”，
 * 而要说明「风险原理 / 影响面 / 触发条件 / 如何验证 / 分步修复 / 代码示例 / 参考标准」。
 * 本类按规则 ID 命中内置条目；未收录的规则按分类回退到通用模板；
 * 组件（SCA）类问题则根据组件名、版本、CVE 动态生成升级方案与验证命令。
 */
public final class VulnKnowledge {

    private VulnKnowledge() { }

    /** 规则 → { 风险原理, 影响面, 触发条件, 验证方法, 修复步骤(用 | 分隔), 修复前, 修复后, 参考 } */
    private static final Map<String, String[]> KB = new LinkedHashMap<>();

    static {
        put("SEC-01",
                "源码或配置中直接写入口令、密钥、令牌，任何能读到代码或配置的人都能拿到，且一旦进入 Git 历史几乎无法彻底删除。",
                "凭据泄露后可被用于登录数据库、调用第三方接口、伪造身份；审计发现的口令需视为已泄露。",
                "口令/密钥以字面量形式出现在 java、yml、properties、xml、前端 js 中，或用默认值兜底。",
                "全仓检索并确认是否仍在使用；查看 Git 历史是否已提交；用泄露的工具账号登录验证是否仍有效。",
                "1) 立即轮换该凭据（改口令/吊销令牌），不要等代码改完\n2) 从代码中删除明文，改为环境变量或配置中心\n3) 若已提交，清理 Git 历史（filter-repo）并通知所有克隆方\n4) 在 CI 中加入密钥扫描（gitleaks/trufflehog）作为门禁",
                "String url = \"jdbc:mysql://10.0.0.9:3306/db?user=root&password=123456\";",
                "String url = System.getenv(\"DB_URL\");   // 由环境变量/配置中心注入，代码中不出现口令",
                "OWASP Top 10 A02 敏感数据泄露；CWE-798 硬编码凭据；等保 2.0 身份鉴别");

        put("SEC-03",
                "MyBatis 的 ${} 是字符串直接拼接（无预编译），外部输入进入 SQL 文本即可改变语义，形成注入。",
                "可读取全库数据、绕过权限条件，极端情况下可执行数据库命令。",
                "XML/注解 SQL 中以 ${} 引用请求参数、排序字段、表名、IN 列表。",
                "把参数替换为单引号/注释片段观察 SQL 变化；开启 MyBatis 日志查看最终 SQL 是否是预编译占位。",
                "1) 参数一律改为 #{}（预编译占位）\n2) 排序字段/表名用白名单枚举映射，不要直接拼外部值\n3) IN 查询用 <foreach> 生成占位符\n4) 无法参数化的场景（如动态列）必须在 Java 层做枚举校验",
                "<select id=\"list\">select * from user order by ${orderField}</select>",
                "<choose><when test=\"order=='ct'\">create_time</when><otherwise>id</otherwise></choose>  // 白名单映射后再拼",
                "MyBatis 官方文档 ${} 说明；OWASP Top 10 A03 注入；CWE-89");

        put("SEC-05",
                "Java 原生反序列化会按字节流实例化任意类并触发 readObject，攻击者可构造 gadget 链执行命令。",
                "远程代码执行，等同服务器失守；常见于 RMI、HTTP 接口、缓存与消息体。",
                "接口或内部方法接收不可信字节流并调用 ObjectInputStream.readObject。",
                "确认该入口是否对外可达；用 ysoserial 生成的 payload 在测试环境验证是否被反序列化。",
                "1) 改用 JSON 等数据格式（Jackson/Gson），不要传 Java 序列化字节流\n2) 必须保留时设置 ObjectInputFilter 类白名单\n3) 升级存在 gadget 的依赖（commons-collections 等）",
                "Object o = new ObjectInputStream(in).readObject();",
                "ObjectMapper om = new ObjectMapper();\nUser u = om.readValue(in, User.class);   // 类型明确、无 gadget 链",
                "CWE-502 不可信数据反序列化；OWASP A08");

        put("SEC-06",
                "把口令、令牌、身份证、手机号等敏感字段写进日志，日志通常落盘且可被多人查看，等同二次泄露。",
                "违反个人信息保护法与等保要求；日志平台越权即导致批量泄露。",
                "日志参数中出现 password/token/idcard/mobile 等字段变量，或把整个请求体打印出来。",
                "检索日志文件/日志平台是否出现完整敏感值；用测试账号登录后检查日志输出。",
                "1) 敏感字段脱敏后再打印（保留前后各若干位）\n2) 不打印完整请求体/响应体\n3) 日志级别与留存期收敛，访问权限最小化",
                "log.info(\"login user={}, pwd={}\", user, pwd);",
                "log.info(\"login user={}, pwd={}\", user, \"******\");",
                "个人信息保护法；等保 2.0 审计记录保护；CWE-532 日志信息泄露");

        put("SEC-07",
                "对含密钥/凭据的文件调用权限收紧 API 却忽略返回值：Windows 上 setReadable 常直接返回 false 且不抛异常，权限实际未生效。",
                "同机其他账号可读取 AES 密钥或 git 凭据文件，进而解密全部仓库口令。",
                "代码调用 setReadable/setWritable/setPosixFilePermissions 但未检查返回值，也未校验文件属性。",
                "在目标系统上查看文件 ACL（icacls / ls -l），确认是否仅属主可读。",
                "1) 检查 API 返回值，失败时告警并拒绝写入明文\n2) Linux 下设置 0600 并校验\n3) 数据目录整体收敛权限，部署账号独立",
                "tmp.toFile().setReadable(false, false);",
                "boolean ok = tmp.toFile().setReadable(false, false);\nif (!ok) throw new IllegalStateException(\"无法收紧密钥文件权限\");",
                "CWE-732 权限分配不当；等保 2.0 数据保密性");

        put("AUTH-01",
                "登录成功后未成功轮换 SessionID（或轮换异常被吞掉），攻击者预先植入的会话标识在登录后依然有效，即会话固定攻击。",
                "攻击者可诱导受害者使用自己已知的 SessionID 登录，随后直接复用该会话冒充受害者。",
                "登录流程调用 changeSessionId/invalidate 但异常被捕获后继续放行，或根本没有轮换。",
                "登录前后对比 Cookie 中的 SessionID 是否变化；模拟 changeSessionId 抛异常看是否仍登录成功。",
                "1) 登录成功后必须更换 SessionID\n2) 轮换失败时销毁旧会话并重建；重建失败则拒绝登录\n3) 记录告警便于发现容器异常\n4) Cookie 加 httpOnly + SameSite",
                "try { req.changeSessionId(); } catch (Exception ignored) { }\nsession.setAttribute(\"loggedIn\", true);",
                "try { req.changeSessionId(); }\ncatch (Exception e) { log.warn(...); 重建会话或拒绝登录 }\nsession.setAttribute(\"loggedIn\", true);",
                "OWASP A07 身份认证失效；CWE-384 会话固定");

        put("SQL-01",
                "SELECT * 会读取全部列（含大字段与敏感列），结果集膨胀、索引覆盖失效，并把“是否泄露敏感列”交给调用方自觉处理。",
                "列表接口内存与网络开销上升；一旦某处忘记置空敏感列（如 password、credential）就会直接泄露。",
                "Mapper/DAO 中使用 SELECT * 或 t.*。",
                "查看接口响应是否包含不该返回的列；用执行计划确认是否回表。",
                "1) 显式列出业务需要的列\n2) 敏感列单独查询，实体上加 @JsonIgnore 兜底\n3) 列表与详情分离，列表不取大字段",
                "@Select(\"SELECT * FROM t_user WHERE id=#{id}\")",
                "@Select(\"SELECT id, username, role, enabled FROM t_user WHERE id=#{id}\")",
                "《阿里巴巴 Java 开发手册》MySQL 规约；CWE-213 敏感信息暴露");

        put("EXC-01",
                "catch 块为空或只写注释，异常被完全吞掉：故障不可见、无法定位，调用方拿到的是“成功”的假象。",
                "清理失败留下残留文件、状态未落库却提示成功、安全控制失效无痕迹；排查时无任何线索。",
                "catch (Exception ignored) {} / catch (IOException e) { }。",
                "人为制造异常（只读目录、断开连接）观察是否有日志与告警。",
                "1) 能处理的处理掉，并记录关键上下文\n2) 不能处理的包装为业务异常向上抛\n3) 确实要兜底的，至少 log.debug/warn 并写明原因\n4) 安全相关的失败必须 WARN 或直接失败",
                "try { save(); } catch (Exception e) { }",
                "try { save(); }\ncatch (Exception e) { log.error(\"保存失败 orderNo={}\", orderNo, e); throw new BizException(\"保存失败\", e); }",
                "《阿里巴巴 Java 开发手册》异常处理；CWE-390 检测到错误条件但未处理");

        put("EXC-04",
                "直接抛 RuntimeException 缺少业务语义，上层无法按类型区分处理，前端只能拿到泛化提示，也无错误码可追溯。",
                "错误处理粗放，问题定位依赖日志；对外提示不专业。",
                "throw new RuntimeException(...) 出现在业务代码中。",
                "检索 throw new RuntimeException 的使用点，确认是否有统一异常体系。",
                "1) 定义业务异常类型（携带错误码与用户提示）\n2) 保留 cause 以便打印原始堆栈\n3) 全局异常处理器统一转换为响应",
                "throw new RuntimeException(\"克隆失败\");",
                "throw new BizException(\"对象克隆失败\", e);   // 业务语义 + 原始 cause",
                "《阿里巴巴 Java 开发手册》异常规约");

        put("LOG-03",
                "日志用字符串拼接：无法避免无谓的字符串构建，异常时丢失堆栈，且容易把敏感值拼进日志。",
                "高并发下产生额外 GC 压力；排障时缺少异常堆栈。",
                "log.info(\"x\" + var) 或 log.error(\"失败 \" + id, e) 这类写法。",
                "代码检索 log.*(\\s*\"[^\"]*\"\\s*\\+ 即可发现。",
                "1) 改为 {} 占位符\n2) 异常对象作为最后一个参数\n3) 敏感字段脱敏后再输出",
                "log.error(\"修复失败 \" + sessionId, e);",
                "log.error(\"修复失败 sessionId={}\", sessionId, e);",
                "SLF4J 参数化日志规范");

        put("CONC-01",
                "请求链路中直接 new Thread：线程不受容器管理，无法限制数量，异常也不会被统一捕获。",
                "高并发时线程数失控导致 OOM；任务丢失时无感知。",
                "Controller/Service 方法体内 new Thread(...).start()。",
                "压测观察线程数增长；检查是否使用受管线程池。",
                "1) 使用 Spring 托管的线程池（@Async + 自定义 Executor）\n2) 需要命名/守护线程时通过 ThreadFactory 创建，而不是散落 new Thread",
                "new Thread(() -> doWork()).start();",
                "@Async(\"bizExecutor\")\npublic void doWorkAsync() { doWork(); }",
                "《阿里巴巴 Java 开发手册》线程池规约");

        put("CONC-04",
                "资源（流/连接/Socket）创建后未在 try-with-resources 或 finally 中关闭，异常路径会泄漏句柄。",
                "文件句柄耗尽后服务不可用；连接池被占满。",
                "new FileInputStream/OutputStream/Socket 未包在 try (...) 中。",
                "压测后查看句柄数（lsof/资源监视器）是否持续增长。",
                "1) 用 try-with-resources 包裹\n2) 多个资源按打开逆序声明\n3) 自定义资源实现 AutoCloseable",
                "FileInputStream in = new FileInputStream(f);\nint b = in.read();",
                "try (FileInputStream in = new FileInputStream(f)) {\n    int b = in.read();\n}",
                "《阿里巴巴 Java 开发手册》资源释放；CWE-404 资源未释放");

        put("QA-05",
                "对 Map/List 取值结果直接调用方法，未判空即可能 NPE；链式调用越长，越难保证每级非空。",
                "运行时 NPE 导致请求 500，影响可用性。",
                "map.get(k).method() / list.get(i).field 等写法。",
                "构造缺失 key 或越界索引的单测验证是否抛 NPE。",
                "1) 取值后判空或用 Optional\n2) 明确契约（返回空集合而不是 null）\n3) 链式调用拆开逐步判空",
                "result.getDetailMsg().putAll(vo.getSublist());",
                "if (result.getDetailMsg() != null && vo.getSublist() != null) {\n    result.getDetailMsg().putAll(vo.getSublist());\n}",
                "CWE-476 空指针解引用");

        put("QA-03",
                "单个类/文件过大（通常 >1000 行），职责混杂、圈复杂度高，改动风险与评审成本都会上升。",
                "缺陷密度高、难以测试与复用；新人上手成本高。",
                "文件行数超阈值，且同时承担编排、算法、IO、清理等多类职责。",
                "统计行数与扇出；看是否有多于 3 个不相关职责。",
                "1) 按职责拆分为多个类（编排/领域/IO）\n2) 抽出工具类与常量\n3) 拆分后补单测再迁移调用方",
                "一个 1300 行的 Service 同时做参数校验、扫描、报告、清理",
                "拆为 ScanOrchestrator / SkillRunner / ReportWriter / SourceCleaner 四个类",
                "《阿里巴巴 Java 开发手册》单一职责");

        put("SUPPLY-01",
                "对被测工程执行 mvn/gradle/npm 等构建命令：即便离线，构建脚本里的插件仍会执行，等于在审计机上运行不可信代码。",
                "被审代码可通过构建插件读取本机文件、发起外联或提权，突破“只读审计”的边界。",
                "组件扫描为取传递依赖直接调用 mvn dependency:tree，未做隔离。",
                "确认是否默认执行构建；在测试工程 pom 中加入一个打印环境变量的插件验证是否被执行。",
                "1) 默认只做清单文件文本解析\n2) 需要传递依赖时在无网容器/受限用户下执行\n3) 对构建插件做白名单，或显式开关并提示风险",
                "List<String> cmd = List.of(\"mvn\", \"-o\", \"dependency:tree\");\nnew ProcessBuilder(cmd)...",
                "默认：纯 pom.xml 文本解析；\n需要时：设置 CPCM_SCA_RUN_MAVEN=true 并在隔离环境执行",
                "CWE-829 不可信来源引入；软件供应链安全");

        put("FE-QA-06",
                "直接把路由参数拼进 URL（window.open / location.href），未做格式校验与编码，可被构造改变跳转目标。",
                "开放重定向或请求伪造；极端情况下把用户带到钓鱼站点。",
                "route.query.xxx 直接拼接进 window.open、location.href、下载地址。",
                "手工构造 ?session=../ 或带 # 的参数，观察请求地址与跳转目标。",
                "1) 对参数做白名单/格式校验\n2) 拼接前 encodeURIComponent\n3) 跳转目标限定同源或白名单域名",
                "window.open('/api/fix/' + route.query.session + '/download')",
                "const id = safeId(route.query.session);   // ^[A-Za-z0-9_-]{1,64}$\nwindow.open('/api/fix/' + encodeURIComponent(id) + '/download')",
                "CWE-601 开放重定向；前端参数校验规范");

        put("FE-SEC-03",
                "把 HTML 字符串直接插入 DOM（v-html / dangerouslySetInnerHTML / innerHTML），未净化时脚本会被执行。",
                "存储型或反射型 XSS，可窃取会话、伪造操作。",
                "模板中使用 v-html，或 JS 中 innerHTML = 外部数据。",
                "在可控字段中注入 <img src=x onerror=alert(1)>，刷新页面观察是否执行。",
                "1) 能不用 v-html 就不用，用插值 {{ }}\n2) 必须渲染富文本时用 DOMPurify 白名单净化\n3) 服务端同样做转义，前后端双重防护",
                "<div v-html=\"props.html\"></div>",
                "<div v-html=\"DOMPurify.sanitize(props.html)\"></div>",
                "CWE-79 跨站脚本；OWASP A03 注入");

        put("SEC-04",
                "源码中硬编码内网/本机地址（127.0.0.1、10.x、192.168.x），部署到其他环境后必然失效或指向错误目标。",
                "环境迁移失败；若被外部可写，还可能被用于 SSRF 探测内网。",
                "代码或配置里出现固定 IP/端口，未通过配置项注入。",
                "检索 http(s):// 加内网地址；核对配置文件是否按环境覆盖。",
                "1) 地址外置到配置文件/配置中心\n2) 提供 local/dev/prod 多套配置\n3) 默认值不指向内网敏感地址",
                "String base = \"http://127.0.0.1:8083/api\";",
                "String base = config.getBaseUrl();   // 按环境注入",
                "配置管理规范；团队环境隔离要求");
    }

    private static void put(String ruleId, String risk, String impact, String trigger, String verify,
                            String steps, String before, String after, String ref) {
        KB.put(ruleId, new String[]{risk, impact, trigger, verify, steps, before, after, ref});
    }

    /** 分类级兜底模板：{风险, 影响, 触发, 验证, 步骤, 前, 后, 参考} */
    private static final Map<String, String[]> BY_CATEGORY = new LinkedHashMap<>();

    static {
        BY_CATEGORY.put("依赖治理", new String[]{
                "引用的第三方组件版本落在已知漏洞区间，攻击者可利用公开 PoC 直接攻击。",
                "轻则信息泄露/拒绝服务，重则远程代码执行，且往往影响面广、修复窗口紧。",
                "构建清单（pom.xml / package.json / lock 文件 / go.mod / requirements）中声明的版本低于修复版本。",
                "用平台组件扫描或 npm audit / mvn dependency-check 复核；确认该版本是否真的在运行时被加载。",
                "1) 升级到漏洞库给出的修复版本或更高稳定版\n2) 若无法升级，评估是否可移除该依赖或用替代实现\n3) 加入 CI 门禁（npm audit / dependency-check），避免回归\n4) 记录例外并设定复审时间",
                "\"lodash\": \"4.17.20\"",
                "\"lodash\": \"4.17.21\"",
                "OWASP A06 易受攻击和过时的组件"});
        BY_CATEGORY.put("安全合规", new String[]{
                "代码存在可被外部输入影响的安全缺陷，缺少必要的校验、编码或权限判断。",
                "可能导致数据泄露、越权操作或服务被控。",
                "外部可控数据未经过滤进入危险操作（SQL、文件、命令、页面）。",
                "构造恶意输入在测试环境复现；结合日志确认输入是否被净化。",
                "1) 明确数据来源与信任边界\n2) 在入口做白名单校验\n3) 危险操作使用安全 API（参数化、编码、转义）\n4) 补充回归用例",
                "process(userInput);",
                "if (!ALLOW_LIST.contains(userInput)) throw new BizException(\"非法参数\");\nprocess(userInput);",
                "OWASP Top 10；等保 2.0 应用安全"});
        BY_CATEGORY.put("异常与日志", new String[]{
                "异常未按规范处理或日志信息不足，导致故障不可观测；也可能把敏感信息写入日志。",
                "问题定位困难、故障扩散；日志成为泄露渠道。",
                "空 catch、只打日志不抛出、日志拼接入敏感字段。",
                "制造异常并观察日志与响应；检查日志中是否含敏感值。",
                "1) 异常要么处理要么抛出\n2) 记录关键上下文（业务主键）\n3) 敏感字段脱敏\n4) 使用参数化日志",
                "catch (Exception e) { }",
                "catch (Exception e) { log.error(\"操作失败 id={}\", id, e); throw new BizException(\"操作失败\", e); }",
                "《阿里巴巴 Java 开发手册》异常与日志规约"});
        BY_CATEGORY.put("数据库与 SQL", new String[]{
                "SQL 写法不规范（SELECT *、方言函数、拼接条件），影响性能与可移植性，部分写法还存在注入风险。",
                "慢查询、索引失效；跨库迁移失败；注入风险。",
                "查询语句中出现 *、数据库特有函数、字符串拼接。",
                "查看执行计划与返回列；在目标数据库上验证语法兼容性。",
                "1) 显式列名\n2) 参数化 + 索引友好写法\n3) 避免方言函数，必要时按方言分流\n4) 大结果集分页",
                "select * from t where name = '\" + name + \"'",
                "select id, name from t where name = ?",
                "MySQL 使用规范；《阿里巴巴 Java 开发手册》"});
        BY_CATEGORY.put("并发与资源", new String[]{
                "并发使用不当或资源未释放，运行一段时间后出现线程膨胀、句柄耗尽或数据竞争。",
                "服务可用性下降，偶发错误难以复现。",
                "裸线程、共享可变状态、资源未关闭。",
                "压测并观察线程数/句柄数；用并发用例验证结果一致性。",
                "1) 线程由容器托管\n2) 共享状态加锁或改为无状态\n3) 资源用 try-with-resources\n4) 线程安全的类不要跨线程复用",
                "new Thread(r).start();",
                "executor.execute(r);   // 受管线程池",
                "《阿里巴巴 Java 开发手册》并发处理"});
        BY_CATEGORY.put("事务一致性", new String[]{
                "事务边界或回滚规则不正确，异常发生时部分数据已提交，造成状态不一致。",
                "账务/库存等关键数据错乱，修复成本高。",
                "@Transactional 未声明 rollbackFor、事务内吞异常、自调用导致代理失效。",
                "在事务方法中途抛异常，检查数据是否回滚。",
                "1) 显式 rollbackFor = Exception.class\n2) 事务内不吞异常\n3) 避免同类自调用\n4) 补偿机制兜底",
                "@Transactional\npublic void save() {}",
                "@Transactional(rollbackFor = Exception.class)\npublic void save() {}",
                "Spring 事务规范"});
        BY_CATEGORY.put("代码质量", new String[]{
                "代码存在可维护性/健壮性缺陷（复杂度过高、命名不当、潜在空指针等），增加后续改动风险。",
                "缺陷密度上升、回归风险高。",
                "超大类、重复代码、缺少判空、命名不规范。",
                "静态检查 + 代码评审；补充单测覆盖边界。",
                "1) 按职责拆分\n2) 判空与边界校验\n3) 命名表达意图\n4) 补单测",
                "// 原实现",
                "// 按规范重构并补充单测",
                "《阿里巴巴 Java 开发手册》；团队编码规范"});
        BY_CATEGORY.put("工程化", new String[]{
                "工程缺少质量门禁或存在不安全实践，问题无法在提交阶段被拦住。",
                "缺陷流入生产，修复成本放大。",
                "无 lint/单测/依赖检查；构建脚本执行不可信代码。",
                "检查 CI 配置与本地脚本；确认门禁是否真的阻塞合并。",
                "1) 引入 lint 与单测门禁\n2) 依赖漏洞扫描进 CI\n3) 构建与审计隔离",
                "无门禁，人工评审",
                "CI: lint + test + dependency-check 全部通过才可合并",
                "DevSecOps 实践"});
        BY_CATEGORY.put("技能包", new String[]{
                "行业技能包命中：该项目存在与行业规范不符的实现。",
                "可能违反行业监管要求或内部规范。",
                "代码与行业规范（如银行账务、支付卡数据）要求不一致。",
                "对照技能包给出的规范条目逐条核对。",
                "1) 按规范整改\n2) 补充评审记录\n3) 纳入行业专项检查",
                "// 不符合行业规范的实现",
                "// 按行业规范整改",
                "行业监管细则 / 技能包规范条目"});
    }

    /**
     * 生成某个问题的详细说明与修复方案。
     */
    public static Map<String, Object> describe(Finding f) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("component", f.getComponentName() != null);
        if (f.getComponentName() != null && !f.getComponentName().isBlank()) {
            component(out, f);
        } else {
            rule(out, f);
        }
        return out;
    }

    private static void component(Map<String, Object> out, Finding f) {
        String name = f.getComponentName();
        String cur = f.getComponentVersion() == null ? "未知" : f.getComponentVersion();
        String fix = f.getFixVersion() == null ? "" : f.getFixVersion();
        String cve = f.getCveId() == null ? "" : f.getCveId();
        boolean maven = "后端".equals(f.getSide());

        out.put("risk", "组件 " + name + " 当前版本 " + cur
                + (cve.isBlank() ? "" : " 命中 " + cve) + "，该版本落在漏洞库记录的受影响区间。"
                + "第三方组件的漏洞通常已有公开 PoC，攻击者不需要了解业务代码即可尝试利用。");
        out.put("impact", "影响取决于组件的实际用法：反序列化/表达式类组件多为远程代码执行；"
                + "解析类组件多为拒绝服务或 XXE；网络类组件可能是 SSRF 或信息泄露。"
                + "建议结合下面的“依赖路径”确认该组件是否真的被打包与加载。");
        out.put("trigger", "该组件被应用实际加载并处理了外部可控输入时即可能被触发；"
                + "若仅作为未使用的传递依赖存在，风险相对较低，但仍应升级以避免后续被误用。");
        out.put("verify", "1) 执行 " + (maven ? "mvn -o dependency:tree | grep " + shortName(name) : "npm ls " + name)
                + " 确认版本与依赖路径\n"
                + "2) 在测试环境用公开 PoC 验证是否可利用（注意隔离）\n"
                + "3) 升级后重新执行组件扫描，确认不再命中\n"
                + "4) 回归调用该组件的主要功能");

        List<Map<String, String>> steps = new ArrayList<>();
        steps.add(step("确认影响范围", "查看「证据」中的依赖路径，判断是直接依赖还是传递依赖；"
                + "传递依赖需要升级引入它的上游组件，或用 exclusions 排除后显式声明安全版本。"));
        steps.add(step("升级到修复版本", maven
                ? "在 pom.xml 中把 " + name + " 版本提升到 " + (fix.isBlank() ? "无已知漏洞的稳定版本" : fix)
                  + "；若是传递依赖，在引入方上加 <exclusions> 或统一用 <dependencyManagement> 锁定版本。"
                : "执行 npm i " + name + "@" + (fix.isBlank() ? "latest" : fix)
                  + "（或修改 package.json 后重新安装），并提交新的 lock 文件以保证团队一致。"));
        steps.add(step("处理兼容性", "升级前阅读组件 release notes，重点关注 API 变更与行为差异；"
                + "大版本升级建议先在分支验证，必要时用适配层隔离。"));
        steps.add(step("回归验证", "覆盖使用该组件的核心链路（序列化、HTTP、模板渲染等），"
                + "并再次运行组件扫描确认命中消除。"));
        steps.add(step("建立门禁", "在 CI 中加入依赖漏洞扫描（npm audit --audit-level=high 或 mvn dependency-check），"
                + "避免同类问题再次进入主干。"));

        out.put("steps", steps);
        out.put("commands", maven
                ? List.of("mvn -o dependency:tree | grep -i " + shortName(name),
                          "mvn -o versions:use-dep-version -Dincludes=" + name + " -DdepVersion=" + (fix.isBlank() ? "最新稳定版" : fix))
                : List.of("npm ls " + name,
                          "npm i " + name + "@" + (fix.isBlank() ? "latest" : fix)));
        out.put("before", "当前版本：" + name + "@" + cur + (cve.isBlank() ? "" : "（" + cve + "）"));
        // add by ydlixd 20261208：整改建议给出「建议修复版本 + 上游最新稳定版本」两级目标
        out.put("after", "当前版本：" + name + "@" + cur + (cve.isBlank() ? "" : "（" + cve + "）")
                + "\n建议修复版本：" + (fix.isBlank() ? "无已知漏洞的稳定版本" : fix)
                + "\n最新稳定版本：建议升级到上游最新稳定版（升级前用 npm view / mvn versions 核对）");
        List<Map<String, String>> refs = new ArrayList<>();
        if (!cve.isBlank()) {
            refs.add(ref(cve, "https://nvd.nist.gov/vuln/detail/" + cve));
        }
        refs.add(ref("OWASP Top 10 A06 易受攻击和过时的组件",
                "https://owasp.org/Top10/A06_2021-Vulnerable_and_Outdated_Components/"));
        out.put("references", refs);
        out.put("level", f.getSeverity());
    }

    private static void rule(Map<String, Object> out, Finding f) {
        String rid = f.getRuleId() == null ? "" : f.getRuleId().trim().toUpperCase(Locale.ROOT);
        String[] kb = KB.get(rid);
        boolean hit = kb != null;
        if (!hit) {
            String cat = f.getCategory() == null ? "" : f.getCategory().trim();
            kb = BY_CATEGORY.get(cat);
            if (kb == null) {
                for (Map.Entry<String, String[]> e : BY_CATEGORY.entrySet()) {
                    if (!cat.isEmpty() && (cat.contains(e.getKey()) || e.getKey().contains(cat))) {
                        kb = e.getValue();
                        break;
                    }
                }
            }
            if (kb == null) kb = BY_CATEGORY.get("代码质量");
        }
        out.put("matched", hit);
        out.put("risk", kb[0]);
        out.put("impact", kb[1]);
        out.put("trigger", kb[2]);
        out.put("verify", kb[3]);
        List<Map<String, String>> steps = new ArrayList<>();
        String[] lines = kb[4].split("\\n");
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            int dot = t.indexOf(')');
            String title = dot > 0 && dot <= 3 ? t.substring(0, dot + 1) : "";
            String detail = title.isEmpty() ? t : t.substring(dot + 1).trim();
            steps.add(step(title.isEmpty() ? "步骤" + (steps.size() + 1) : title, detail));
        }
        out.put("steps", steps);
        out.put("before", kb[5]);
        out.put("after", kb[6]);
        out.put("references", List.of(ref(kb[7], "")));
        out.put("level", f.getSeverity());
    }

    private static Map<String, String> step(String title, String detail) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("title", title);
        m.put("detail", detail);
        return m;
    }

    private static Map<String, String> ref(String label, String url) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("url", url == null ? "" : url);
        return m;
    }

    private static String shortName(String name) {
        if (name == null) return "";
        int i = name.indexOf(':');
        return i >= 0 ? name.substring(i + 1) : name;
    }
}
