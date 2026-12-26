<div align="center">
  <img src="docs/logo.png" width="104" alt="CodeGuard logo">
  <h1>码盾 CodeGuard</h1>
  <p>面向 Java / Web 项目的开源 AI 辅助代码安全审计平台</p>
  <p>
    <a href="https://github.com/ydlixd/CodeGuard/actions/workflows/ci.yml"><img src="https://github.com/ydlixd/CodeGuard/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue.svg" alt="License"></a>
  </p>
</div>

> 当前公开版本 **v2.1.2**。本仓库默认以社区模式运行，不要求机器码授权，适合本地学习、二次开发和方案验证。

## 项目简介

CodeGuard（码盾）是一套可本地部署的代码审计平台：它把 **规则扫描、组件漏洞检查、未使用代码分析、AI 复核、修复建议和报告导出** 串成一条工作流。后端使用 Spring Boot，前端使用 Vue 3，数据保存在本机 H2 数据库中；不配置大模型时仍可使用离线扫描。

![CodeGuard 登录页](docs/screenshots/login.png)

![CodeGuard 工作台](docs/screenshots/dashboard.png)

![CodeGuard 技能管理](docs/screenshots/skills.png)

## 主要功能

- **多来源接入**：支持 Git / SVN 仓库、ZIP 源码包和本地源码目录，可在保存前测试仓库连通性。
- **多维度扫描**：安全合规、代码质量、组件漏洞（SCA）、未使用代码和自定义规则；支持按提交、分支或版本增量扫描。
- **技能规则**：内置 61 个通用检查技能，支持导入 JSON / ZIP 规则包；可启用、停用并查看规则明细。
- **AI 辅助复核**：通过管理员配置的 OpenAI 兼容接口，对扫描结果做复审、生成审计结论与修复建议；AI 不可用时自动保持离线能力。
- **修复闭环**：报告审计、修复建议、复核、复扫、结果对比，以及按权限将修复提交回 Git 仓库。
- **可视化与报告**：工作台趋势、严重级别/分类统计、问题筛选与审计；支持 Word、Excel、PDF 报告导出。
- **协作与安全**：登录限速、会话管理、角色权限、操作日志、来源校验、敏感证据脱敏、Git/SVN 主机白名单等。

> 扫描结果和大模型输出都可能存在误报或漏报，不能替代人工安全评审、渗透测试或合规审计。

## 技术栈

| 层级 | 技术 |
| --- | --- |
| 后端 | Java 17、Spring Boot 3.3、MyBatis、H2、Apache POI、re2j |
| 前端 | Vue 3、Vite 6、Element Plus、Pinia、Vue Router、Axios |
| AI | 管理员在界面配置的 OpenAI 兼容模型接口，不预置密钥 |
| 测试 | JUnit 5、Mockito、Spring Boot Test |
| 交付 | Maven 可执行 JAR、GitHub Actions、GitHub Releases |

## 快速开始

### 1. 环境要求

- JDK 17 或更高版本
- Maven 3.9+（建议）
- Node.js 20+ 与 npm 10+
- Git；需要接入 SVN 时另行安装 Subversion 命令行客户端

### 2. 获取源码并构建

```bash
git clone https://github.com/ydlixd/CodeGuard.git
cd CodeGuard

cd frontend
npm ci
npm run build

cd ../backend
mvn clean package
cd ..
```

前端产物会被 Maven 自动打入后端可执行 JAR，不需要手工复制文件。后端测试会在 `mvn clean package` 阶段执行。

### 3. 启动

Windows：

```bat
start.bat
```

Linux / macOS：

```bash
chmod +x start.sh
./start.sh
```

也可以直接运行：

```bash
java -jar backend/target/code-review-backend-2.1.2.jar
```

启动后打开 <http://127.0.0.1:8887>。首次建库时，控制台会打印 `admin` 和预置角色账号的一次性随机口令；也可以在第一启动前通过 `CPCM_ADMIN_PASSWORD`、`CPCM_SEED_PASSWORD` 指定初始口令。已有数据库不会重置账号口令。

### 4. 选择运行模式

公开仓库的配置默认启用社区模式：

```bash
CPCM_LICENSE_MODE=community
```

该模式不要求机器码授权，适合本地学习与评估。需要启用原有的厂商授权校验时，在启动前设置：

```bash
CPCM_LICENSE_MODE=commercial
```

公开仓库不包含厂商私钥，也不包含授权签发服务。

### 5. 配置 AI（可选）

管理员登录后进入「系统设置 → 模型配置」，填写兼容的接口地址、模型名称和 API Key。密钥只应保存在本机运行数据中，**不要写入源码、Issue、截图或提交记录**。未配置模型时，系统仍可使用离线规则扫描。

## 下载安装包

前往 [GitHub Releases](https://github.com/ydlixd/CodeGuard/releases) 下载 `CodeGuard-<版本>-community.zip`，并用同一页面的 `SHA256SUMS.txt` 校验下载文件。压缩包包含已构建的 JAR、启动脚本、文档和许可证说明；运行时仍需本机安装 Java 17+。

也可以直接下载源码压缩包，按上面的构建步骤运行。

## 配置说明

常用环境变量：

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `CPCM_PORT` | `8887` | HTTP 服务端口 |
| `CPCM_DATA_DIR` | `./data` | H2 数据库、上传包、报告和日志的保存目录 |
| `CPCM_LICENSE_MODE` | `community` | `community` 为社区学习模式；`commercial` 启用授权校验 |
| `CPCM_ADMIN_PASSWORD` | 空 | 首次建库时的管理员口令；留空则生成随机口令并打印 |
| `CPCM_GIT_ALLOWED_HOSTS` | `localhost,127.0.0.1` | 允许拉取的 Git 主机，逗号分隔 |
| `CPCM_GIT_ALLOW_PRIVATE` | `false` | 是否允许访问私网 Git 地址 |
| `CPCM_CORS_ALLOWED_ORIGINS` | 空 | 跨域来源白名单；同源部署无需配置 |
| `CPCM_CSRF_REQUIRE_ORIGIN` | `false` | 是否对写请求强制校验 Origin / Referer |

完整配置、安全默认值和大模型参数见 [docs/CONFIGURATION.md](docs/CONFIGURATION.md)。

## 项目结构

```text
CodeGuard/
├─ backend/                    Spring Boot 后端、内置规则与测试
│  ├─ src/main/java/          控制器、服务、实体、Mapper 与工具类
│  ├─ src/main/resources/     application.yml、schema.sql、内置技能
│  └─ src/test/java/          单元测试与回归测试
├─ frontend/                   Vue 3 + Vite 管理界面
├─ docs/                       架构、配置和界面截图
├─ examples/skills/            自定义规则包示例
├─ skills/                     运行时自定义规则目录
├─ .github/                    CI、Release 与 Issue 模板
├─ start.bat / start.sh        启动脚本
└─ VERSION                     产品版本号
```

## 开发与测试

```bash
# 后端
cd backend
mvn test

# 前端构建检查
cd frontend
npm ci
npm run build
```

开发前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)。架构说明见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 安全与隐私

- 只扫描你有权审计的代码；扫描包、报告和模型调用记录可能包含源码片段。
- 开启联网 AI 复核时，选中的代码片段会发送到你配置的模型服务，请先确认数据合规要求。
- 不要把真实 API Key、访问令牌、私钥、客户数据或生产数据库放入仓库。
- 发现安全漏洞时，请按 [SECURITY.md](SECURITY.md) 私下报告，不要在公开 Issue 中粘贴利用细节或敏感数据。

## 许可证

本项目采用 [Apache License 2.0](LICENSE)。你可以自由使用、修改和分发，但需保留版权与许可证声明；具体条款以许可证全文为准。

第三方依赖和商标分别归其各自所有者所有，详见 [NOTICE](NOTICE) 和 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 参与贡献

欢迎提交问题、改进文档、补充测试或新的通用规则。提交前请先阅读 [CONTRIBUTING.md](CONTRIBUTING.md)，并确保不包含任何真实客户信息、凭据或专有规则包。
