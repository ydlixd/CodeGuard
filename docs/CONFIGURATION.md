# 配置说明

配置以 `backend/src/main/resources/application.yml` 为默认值，可通过环境变量覆盖。下表中的值均为公开仓库默认值；部署到共享环境前，请按实际网络与合规要求调整。

## 1. 核心与运行数据

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `CPCM_PORT` | `8887` | HTTP 服务端口 |
| `CPCM_DATA_DIR` | `./data` | 数据库、上传包、源码工作区、报告等运行数据目录 |
| `CPCM_SKILLS_DIR` | `./skills` | 自定义技能规则目录 |
| `CPCM_STATIC_LOCATIONS` | `classpath:/static/` | 前端静态资源位置；开发调试时可指向本地目录 |
| `CPCM_STATIC_CACHE_SECONDS` | `0` | 静态资源缓存秒数 |
| `CPCM_LICENSE_MODE` | `community` | `community` 不要求机器码授权；`commercial` 启用授权校验 |
| `CPCM_ADMIN_PASSWORD` | 空 | 首次建库的管理员口令；留空时随机生成并打印到控制台 |
| `CPCM_ADMIN_RESET_PASSWORD` | 空 | 运维找回：启动时把管理员口令重置为该值，用后应立即清除 |
| `CPCM_SEED_PASSWORD` | 空 | 首次创建预置角色账号时使用的统一口令；留空则逐个随机生成 |

> 口令类变量只在首次建库或显式重置时生效；已有数据库不会因此重置账号口令。

## 2. 数据库

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `CPCM_DB_PASSWORD` | 空 | H2 数据库口令；生产部署应注入强随机值 |
| `CPCM_DB_EXTRA` | 空 | 追加到 JDBC URL 的参数，非必要不建议修改 |

默认数据库为 `jdbc:h2:file:${CPCM_DATA_DIR}/reviewdb`，使用文件锁限制为单实例访问。不要使用 `AUTO_SERVER=TRUE` 对外暴露数据库。

数据目录中还会生成 `.cpcm_seal_key` 等本机完整性文件；备份、迁移或排查问题时请整体保留该目录，不要把其中的数据库、密钥或上传包提交到 Git。

## 3. 网络安全

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `CPCM_CORS_ALLOWED_ORIGINS` | 空 | 允许跨域访问的来源列表；默认不开放跨域 |
| `CPCM_CSRF_REQUIRE_HEADER` | `true` | 写请求必须携带 `X-Requested-With: XMLHttpRequest` |
| `CPCM_CSRF_REQUIRE_ORIGIN` | `false` | 是否进一步强制校验 Origin / Referer |
| `CPCM_TRUSTED_PROXIES` | 空 | 受信代理 IP/CIDR；为空时忽略 `X-Forwarded-For` |

服务默认监听所有网卡。对外提供访问前，请通过防火墙、反向代理、VPN 或内网策略限制来源，并按需启用 HTTPS。

## 4. Git 与 SVN

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `CPCM_GIT_ALLOWED_HOSTS` | `localhost,127.0.0.1` | 允许访问的 Git 主机，逗号分隔；支持 `.suffix` 后缀匹配 |
| `CPCM_GIT_ALLOW_PRIVATE` | `false` | 是否允许访问私网 Git 地址 |
| `CPCM_GIT_ALLOWED_PORTS` | 空 | 允许的 Git 端口，留空表示不额外限制 |
| `CPCM_GIT_TIMEOUT_MINUTES` | `15` | Git 操作超时 |
| `CPCM_SVN_CLIENT_PATH` | `svn` | Subversion 客户端可执行文件 |
| `CPCM_SVN_ALLOWED_HOSTS` | 继承 Git | SVN 主机白名单 |
| `CPCM_SVN_ALLOW_PRIVATE` | 继承 Git | 是否允许私网 SVN 地址 |
| `CPCM_SVN_ALLOWED_PORTS` | 继承 Git | SVN 端口限制 |
| `CPCM_SVN_TIMEOUT_MINUTES` | `15` | SVN 操作超时 |
| `CPCM_SVN_PROBE_TIMEOUT_SECONDS` | `30` | 仓库连通性探测超时 |
| `CPCM_SVN_TRUST_SERVER_CERT` | `false` | 是否信任自签名/自建 CA 的 SVN 服务器证书 |
| `CPCM_SVN_ALLOW_CLI_PASSWORD` | `true` | 旧版 SVN 是否允许在命令行参数中传递口令；安全要求高时设为 `false` |
| `CPCM_REPO_REQUIRE_CONNECTIVITY` | `true` | 保存仓库前是否必须通过连通性测试 |
| `CPCM_REPO_CONNECTIVITY_TIMEOUT` | `30` | 仓库连通性测试超时秒数 |

接入内部 Git/SVN 时，需要显式把对应主机加入白名单；允许私网访问前请确认目标地址可信，避免服务端请求伪造（SSRF）风险。

## 5. 扫描与修复

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `CPCM_SCAN_MAX_CONCURRENT` | `2` | 最大并发扫描任务数 |
| `CPCM_SCAN_MAX_FILES` | `20000` | 单任务最多枚举的文件数 |
| `CPCM_SCAN_IGNORE_COMMENTS` | `true` | 忽略只出现在注释中的规则命中 |
| `CPCM_SCA_RUN_MAVEN` | `false` | 是否执行被审工程的 Maven 依赖树解析；默认仅做文本解析 |
| `CPCM_AUDIT_MAX_FILES` | `6` | 单次报告审计最多让模型修改的文件数 |
| `CPCM_AUDIT_FIX_FILE_CHARS` | `24000` | 超过该长度时改用片段级修复 |
| `CPCM_AUDIT_MAX_SNIPPETS_PER_FILE` | `3` | 片段级修复时单文件最多处理的问题点 |
| `CPCM_AUDIT_SNIPPET_CONTEXT_LINES` | `60` | 片段修复时问题行前后附带的上下文行数 |
| `CPCM_FIX_AUTO_PUSH` | `true` | 复核通过后是否自动推送修复；共享环境建议按流程关闭 |
| `CPCM_FIX_PASS_HIGH` | `0` | 复扫通过时允许残留的高危问题数 |

## 6. 大模型

模型地址、模型名称和 API Key 在管理员界面「系统设置 → 模型配置」中填写，不通过源码或配置文件预置。以下变量控制调用预算和日志脱敏长度：

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `CPCM_MODEL_TIMEOUT` | `150` | 单次模型调用超时秒数 |
| `CPCM_MODEL_MAX_FILES` | `8` | 单次模型审计最多文件数 |
| `CPCM_MODEL_MAX_CHARS` | `12000` | 单次送入模型的代码字符上限 |
| `CPCM_MODEL_MAX_TOKENS` | `8000` | 模型输出 token 上限 |
| `CPCM_MODEL_REVIEW_MAX` | `3000` | 复审输出上限 |
| `CPCM_MODEL_REVIEW_BATCH` | `25` | 复审批处理大小 |
| `CPCM_MODEL_MAX_CONCURRENT` | `2` | 模型调用最大并发数 |
| `CPCM_MODEL_LOG_PROMPT_CHARS` | `200` | 模型调用日志中保留的提示词摘要长度 |
| `CPCM_MODEL_LOG_RESPONSE_CHARS` | `1000` | 模型调用日志中保留的响应摘要长度 |

启用联网模型前，请确认代码片段发送到外部服务符合你的数据合规要求；不要把 API Key 提交到仓库。

## 7. 报告渲染

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `CPCM_SOFFICE_PATH` | 空 | LibreOffice `soffice` 可执行文件路径，用于 Word 转 PDF |
| `CPCM_CHROME_PATH` | 空 | Chrome / Edge 可执行文件路径，用于 HTML 打印预览转 PDF |

留空时系统会尝试探测常见安装路径和 `PATH`；未安装对应工具时仍可生成其他格式报告。

## 8. 示例环境变量文件

仓库提供 [`.env.example`](../.env.example) 作为配置清单。启动脚本不会自动读取 `.env`，请在 PowerShell、Bash 或部署平台的运行配置中设置变量，避免把真实密钥写入文件。
