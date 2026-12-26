-- 码盾（CodeGuard）代码审计系统数据库结构（H2 / MySQL 兼容）

CREATE TABLE IF NOT EXISTS t_user (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  username VARCHAR(64) NOT NULL UNIQUE,
  password VARCHAR(128) NOT NULL,
  role VARCHAR(32) NOT NULL DEFAULT 'admin',
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  created_at VARCHAR(32)
);

CREATE TABLE IF NOT EXISTS t_skill (
  id VARCHAR(80) PRIMARY KEY,
  name VARCHAR(200) NOT NULL,
  category VARCHAR(80),
  severity VARCHAR(20),
  side VARCHAR(20),
  description VARCHAR(2000),
  basis VARCHAR(2000),
  remediation VARCHAR(2000),
  skill_pack BOOLEAN DEFAULT FALSE,
  pack_dir VARCHAR(200),
  script VARCHAR(200),
  rule_count INT DEFAULT 0,
  enabled BOOLEAN DEFAULT TRUE,
  sort_order INT DEFAULT 0,
  source VARCHAR(32) DEFAULT 'builtin'
);

CREATE TABLE IF NOT EXISTS t_skill_rule (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  skill_id VARCHAR(80) NOT NULL,
  rule_id VARCHAR(120),
  title VARCHAR(300),
  category VARCHAR(80),
  severity VARCHAR(20),
  description VARCHAR(2000),
  basis VARCHAR(2000),
  remediation VARCHAR(2000),
  enabled BOOLEAN DEFAULT TRUE,
  sort_order INT DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_rule_skill ON t_skill_rule(skill_id);

CREATE TABLE IF NOT EXISTS t_scan_task (
  id VARCHAR(64) PRIMARY KEY,
  project_name VARCHAR(300),
  source_type VARCHAR(20),
  package_name VARCHAR(500),
  git_url VARCHAR(1000),
  scan_mode VARCHAR(20),
  status VARCHAR(20),
  progress INT DEFAULT 0,
  message VARCHAR(1000),
  skill_ids VARCHAR(4000),
  total_files INT DEFAULT 0,
  total_lines INT DEFAULT 0,
  finding_count INT DEFAULT 0,
  high_count INT DEFAULT 0,
  mid_count INT DEFAULT 0,
  low_count INT DEFAULT 0,
  report_docx VARCHAR(1000),
  report_xlsx VARCHAR(1000),
  created_at VARCHAR(32),
  finished_at VARCHAR(32)
);

CREATE TABLE IF NOT EXISTS t_finding (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  task_id VARCHAR(64) NOT NULL,
  seq INT,
  skill_id VARCHAR(80),
  rule_id VARCHAR(120),
  severity VARCHAR(20),
  category VARCHAR(80),
  side VARCHAR(20),
  title VARCHAR(300),
  basis VARCHAR(2000),
  description VARCHAR(4000),
  file_path VARCHAR(1000),
  line_no INT,
  evidence VARCHAR(4000),
  remediation VARCHAR(4000),
  attribute VARCHAR(20),
  snippet VARCHAR(4000)
);
CREATE INDEX IF NOT EXISTS idx_finding_task ON t_finding(task_id);
-- add by ydlixd 20261208 图形分析性能整改：分析页按 task_id 分页并按 seq 排序、按 severity 过滤，
-- 补两个复合索引让分页与计数都走索引（避免大任务下回表排序）。
CREATE INDEX IF NOT EXISTS idx_finding_task_seq ON t_finding(task_id, seq);
CREATE INDEX IF NOT EXISTS idx_finding_task_sev ON t_finding(task_id, severity);


CREATE TABLE IF NOT EXISTS t_scan_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  task_id VARCHAR(64) NOT NULL,
  ts VARCHAR(32),
  level VARCHAR(20),
  stage VARCHAR(80),
  message VARCHAR(2000)
);
CREATE INDEX IF NOT EXISTS idx_log_task ON t_scan_log(task_id);

CREATE TABLE IF NOT EXISTS t_scan_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  task_id VARCHAR(64) NOT NULL,
  ts VARCHAR(32),
  progress INT,
  stage VARCHAR(80),
  message VARCHAR(2000)
);
CREATE INDEX IF NOT EXISTS idx_event_task ON t_scan_event(task_id);

CREATE TABLE IF NOT EXISTS t_setting (
  key_name VARCHAR(100) PRIMARY KEY,
  setting_value VARCHAR(4000)
);

-- 授权激活：本机 MAC、厂商签发密钥、授权状态
CREATE TABLE IF NOT EXISTS t_license (
  id INT PRIMARY KEY,
  machine_code VARCHAR(200),
  license_key VARCHAR(4000),
  activated_at VARCHAR(32),
  status VARCHAR(20) DEFAULT 'INACTIVE',
  customer VARCHAR(200)
);
-- 升级已有库：授权行完整性摘要（防止直接改库把状态改成 ACTIVE）
ALTER TABLE t_license ADD COLUMN IF NOT EXISTS license_seal VARCHAR(128);
INSERT INTO t_license(id, status) SELECT 1, 'INACTIVE' WHERE NOT EXISTS (SELECT 1 FROM t_license WHERE id=1);

-- 用户管理与权限分配
ALTER TABLE t_user ADD COLUMN IF NOT EXISTS real_name VARCHAR(64);
ALTER TABLE t_user ADD COLUMN IF NOT EXISTS permissions VARCHAR(1000);
ALTER TABLE t_user ADD COLUMN IF NOT EXISTS last_login VARCHAR(32);

-- ------------------------------------------------------------------
-- v2.1 项目 / 仓库接入 / 多次扫描对比
-- ------------------------------------------------------------------

-- 项目：一个项目下可以有多个代码仓库，多次扫描任务归属于同一个项目
CREATE TABLE IF NOT EXISTS t_project (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  code VARCHAR(64) NOT NULL UNIQUE,
  name VARCHAR(200) NOT NULL,
  description VARCHAR(1000),
  owner VARCHAR(100),
  enabled BOOLEAN DEFAULT TRUE,
  created_at VARCHAR(32),
  updated_at VARCHAR(32)
);

-- 仓库接入：维护待扫描工程的 Git 地址与凭据（凭据以 AES-GCM 密文存储，接口不回传明文）
CREATE TABLE IF NOT EXISTS t_repo (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  project_id BIGINT NOT NULL,
  name VARCHAR(200) NOT NULL,
  git_url VARCHAR(1000) NOT NULL,
  branch VARCHAR(200),
  username VARCHAR(200),
  credential VARCHAR(2000),
  remark VARCHAR(1000),
  enabled BOOLEAN DEFAULT TRUE,
  created_at VARCHAR(32),
  updated_at VARCHAR(32)
);
CREATE INDEX IF NOT EXISTS idx_repo_project ON t_repo(project_id);

-- 扫描任务：关联项目/仓库，记录第几次扫描与重扫来源，用于多次结果对比
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS project_id BIGINT;
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS repo_id BIGINT;
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS run_no INT DEFAULT 1;
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS parent_task_id VARCHAR(64);
CREATE INDEX IF NOT EXISTS idx_task_project ON t_scan_task(project_id);

-- ------------------------------------------------------------------
-- v2.2 自动修复 / 复核 / 复扫 / 推送
-- ------------------------------------------------------------------

-- 修复会话：一个扫描任务可以发起一次修复（重新修复会新建会话）
CREATE TABLE IF NOT EXISTS t_fix_session (
  id VARCHAR(64) PRIMARY KEY,
  task_id VARCHAR(64) NOT NULL,
  project_id BIGINT,
  repo_id BIGINT,
  source_type VARCHAR(20),
  status VARCHAR(24),
  workspace VARCHAR(1000),
  auto_fixed INT DEFAULT 0,
  manual_count INT DEFAULT 0,
  file_count INT DEFAULT 0,
  rescan_task_id VARCHAR(64),
  push_status VARCHAR(24),
  push_message VARCHAR(2000),
  pass_rule VARCHAR(200),
  review_by VARCHAR(64),
  review_at VARCHAR(32),
  message VARCHAR(2000),
  created_at VARCHAR(32),
  finished_at VARCHAR(32)
);
CREATE INDEX IF NOT EXISTS idx_fix_task ON t_fix_session(task_id);

-- 修复明细：逐条问题记录自动修复结果或人工待办
CREATE TABLE IF NOT EXISTS t_fix_item (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  session_id VARCHAR(64) NOT NULL,
  seq INT,
  skill_id VARCHAR(80),
  rule_id VARCHAR(120),
  severity VARCHAR(20),
  title VARCHAR(300),
  file_path VARCHAR(1000),
  line_no INT,
  action VARCHAR(20),
  before_text VARCHAR(2000),
  after_text VARCHAR(2000),
  note VARCHAR(1000)
);
CREATE INDEX IF NOT EXISTS idx_fix_item_session ON t_fix_item(session_id);
-- v2.3 修复发起人（校验"复核人不能是发起人"）
ALTER TABLE t_fix_session ADD COLUMN IF NOT EXISTS started_by VARCHAR(64);
-- v2.4 复扫判定只看自动修复项；工作台统计用字段
ALTER TABLE t_fix_item ADD COLUMN IF NOT EXISTS fingerprint VARCHAR(600);
ALTER TABLE t_fix_session ADD COLUMN IF NOT EXISTS verified_fixed INT DEFAULT 0;
ALTER TABLE t_fix_session ADD COLUMN IF NOT EXISTS still_present INT DEFAULT 0;
ALTER TABLE t_fix_session ADD COLUMN IF NOT EXISTS introduced INT DEFAULT 0;
ALTER TABLE t_fix_session ADD COLUMN IF NOT EXISTS manual_ignored INT DEFAULT 0;
-- v2.5 Git 扫描：按提交人 / 提交日期 / SHA 筛选，并记录实际扫描的提交
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS git_sha VARCHAR(64);
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS git_short_sha VARCHAR(16);
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS git_commit_author VARCHAR(200);
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS git_commit_date VARCHAR(32);
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS git_commit_subject VARCHAR(500);
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS git_author_filter VARCHAR(200);
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS git_since VARCHAR(32);
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS git_until VARCHAR(32);ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS git_sha_filter VARCHAR(64);

-- v2.6 扫描时必选分支（仓库接入不再维护分支）
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS git_branch VARCHAR(200);

-- v2.7 扫描类型（安全/代码/组件），按类型匹配技能
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS scan_type VARCHAR(32);

-- v2.9 组件扫描结构化字段（组件/版本/建议版本/CVE）
ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS component_name VARCHAR(300);
ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS component_version VARCHAR(120);
ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS fix_version VARCHAR(200);
ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS cve_id VARCHAR(64);

-- v3.0 多提交扫描（一次扫多个 git 提交）与低危延后处理
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS git_shas VARCHAR(2000);
ALTER TABLE t_fix_item ADD COLUMN IF NOT EXISTS deferred INT DEFAULT 0;

-- v3.1 扫描配置（按项目配置包含/排除规则）与问题审计
CREATE TABLE IF NOT EXISTS t_scan_config (
  project_id BIGINT PRIMARY KEY,
  include_patterns VARCHAR(4000),
  exclude_patterns VARCHAR(4000),
  exclude_exts VARCHAR(1000),
  enabled BOOLEAN DEFAULT TRUE,
  updated_at VARCHAR(32),
  updated_by VARCHAR(64)
);

ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS audit_status VARCHAR(20) DEFAULT 'PENDING';
ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS audit_by VARCHAR(64);
ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS audit_at VARCHAR(32);
ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS audit_note VARCHAR(500);
CREATE INDEX IF NOT EXISTS idx_finding_audit ON t_finding(audit_status);
CREATE INDEX IF NOT EXISTS idx_finding_task_status ON t_finding(task_id, audit_status);

-- v3.2 技能按行业与类别归类（industry: 通用 / 金融·银行 / 金融·支付 / 报表平台 / 安全扫描审查）
ALTER TABLE t_skill ADD COLUMN IF NOT EXISTS industry VARCHAR(32) DEFAULT '通用';

-- ------------------------------------------------------------------
-- v3.3 日志管理（add by ydlixd 20261209）
-- 系统日志：只记录账号登录 / 退出 / 登录失败等访问行为；
-- 操作日志：记录扫描任务等业务操作（谁、在何时、对什么做了什么、结果如何）。
-- 两张表与扫描数据分离，只追加不修改，便于审计追溯；查询接口仅管理员可访问。
-- ------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_log_system (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  ts VARCHAR(32),
  username VARCHAR(64),
  action VARCHAR(32),
  ip VARCHAR(64),
  user_agent VARCHAR(500),
  detail VARCHAR(1000)
);
CREATE INDEX IF NOT EXISTS idx_syslog_ts ON t_log_system(ts);
CREATE INDEX IF NOT EXISTS idx_syslog_action ON t_log_system(action);

CREATE TABLE IF NOT EXISTS t_log_operation (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  ts VARCHAR(32),
  username VARCHAR(64),
  module VARCHAR(64),
  action VARCHAR(64),
  target VARCHAR(300),
  result VARCHAR(20),
  detail VARCHAR(2000),
  ip VARCHAR(64)
);
CREATE INDEX IF NOT EXISTS idx_oplog_ts ON t_log_operation(ts);
CREATE INDEX IF NOT EXISTS idx_oplog_module ON t_log_operation(module);

-- ------------------------------------------------------------------
-- v3.4 大模型配置（add by ydlixd 20261209）
-- 联网模式下用这里的模型做代码/安全审计；密钥以 AES-GCM 密文保存，接口只回传掩码。
-- ------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_model_config (
  id INT PRIMARY KEY,
  base_url VARCHAR(1000),
  api_key VARCHAR(4000),
  model VARCHAR(200),
  protocol VARCHAR(32) DEFAULT 'anthropic',
  enabled BOOLEAN DEFAULT TRUE,
  updated_at VARCHAR(32),
  updated_by VARCHAR(64)
);
INSERT INTO t_model_config(id, base_url, api_key, model, protocol, enabled, updated_at)
SELECT 1, '', '', '', 'anthropic', TRUE, '' WHERE NOT EXISTS (SELECT 1 FROM t_model_config WHERE id=1);

-- ------------------------------------------------------------------
-- v3.5 模型调用日志（add by ydlixd 20261209）
-- 记录每次调用大模型的场景、耗时、请求/响应摘要与报错，供「日志管理 → 模型日志」排查。
-- 请求/响应只保留截断摘要（4000 字符），避免库体膨胀；密钥不落日志。
-- ------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_log_model (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  ts VARCHAR(32),
  task_id VARCHAR(64),
  action VARCHAR(32),
  model VARCHAR(200),
  status VARCHAR(20),
  duration_ms INT,
  request_chars INT,
  response_chars INT,
  prompt VARCHAR(4000),
  response VARCHAR(4000),
  error VARCHAR(2000)
);
CREATE INDEX IF NOT EXISTS idx_modellog_ts ON t_log_model(ts);
CREATE INDEX IF NOT EXISTS idx_modellog_task ON t_log_model(task_id);

-- ------------------------------------------------------------------
-- v3.6 AI 复审结果（add by ydlixd 20261209）
-- 复审结论结构化保存，便于问题列表、报告与图形分析统一展示与统计。
-- ------------------------------------------------------------------
ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS ai_verdict VARCHAR(20);
ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS ai_reason VARCHAR(1000);
ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS ai_reviewed_at VARCHAR(32);
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS ai_reviewed INT DEFAULT 0;
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS ai_confirmed INT DEFAULT 0;
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS ai_false_positive INT DEFAULT 0;

-- ------------------------------------------------------------------
-- v3.7 会话纪元（add by ydlixd 20261210 SEC-07）
-- 改密 / 禁用 / 调整角色权限 / 管理员重置口令后 +1，旧会话下一次请求即失效。
-- ------------------------------------------------------------------
ALTER TABLE t_user ADD COLUMN IF NOT EXISTS session_epoch BIGINT DEFAULT 0;

-- ------------------------------------------------------------------
-- v3.8 站内消息（add by ydlixd 20261210）
-- AI 复审等后台任务完成后给发起人发一条消息，右上角铃铛高亮，消息中心查看详情。
-- ------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_notice (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  ts VARCHAR(32),
  username VARCHAR(64),
  type VARCHAR(32),
  title VARCHAR(300),
  content VARCHAR(2000),
  task_id VARCHAR(64),
  read_flag BOOLEAN DEFAULT FALSE
);
CREATE INDEX IF NOT EXISTS idx_notice_user ON t_notice(username, read_flag);

-- ------------------------------------------------------------------
-- v3.9 仓库接入支持 SVN（add by ydlixd 20261210）
-- 原 t_repo 只有 git_url 一列，语义固定为 Git 仓库；接入 SVN 后需要区分仓库类型：
-- repo_type = GIT（默认，兼容历史数据）/ SVN，地址仍复用 git_url 列（列名保留以免破坏历史库与接口）。
-- ------------------------------------------------------------------
ALTER TABLE t_repo ADD COLUMN IF NOT EXISTS repo_type VARCHAR(16) DEFAULT 'GIT';

-- ------------------------------------------------------------------
-- v3.10 报告审计（add by ydlixd 20261210）
-- 仅联网模式：大模型解析扫描报告出具可落地的修复方案，再按方案生成「暂存态」源码修复；
-- 修复逐文件记录，支持单个/批量人工审计、撤回、合并到源码工程与推送仓库。
-- 模型执行步骤全部落 t_audit_step，界面可实时查看详细执行过程。
-- ------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_audit_session (
  id VARCHAR(64) PRIMARY KEY,
  task_id VARCHAR(64) NOT NULL,
  project_id BIGINT,
  repo_id BIGINT,
  source_type VARCHAR(20),
  status VARCHAR(24),
  plan VARCHAR(20000),
  model VARCHAR(200),
  message VARCHAR(2000),
  workspace VARCHAR(1000),
  push_status VARCHAR(24),
  push_message VARCHAR(2000),
  merged_files INT DEFAULT 0,
  created_by VARCHAR(64),
  created_at VARCHAR(32),
  updated_at VARCHAR(32)
);
CREATE INDEX IF NOT EXISTS idx_audit_task ON t_audit_session(task_id);
CREATE INDEX IF NOT EXISTS idx_audit_project ON t_audit_session(project_id);

CREATE TABLE IF NOT EXISTS t_audit_step (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  session_id VARCHAR(64) NOT NULL,
  seq INT,
  ts VARCHAR(32),
  phase VARCHAR(40),
  level VARCHAR(16),
  message VARCHAR(2000),
  detail VARCHAR(8000)
);
CREATE INDEX IF NOT EXISTS idx_audit_step ON t_audit_step(session_id, seq);

CREATE TABLE IF NOT EXISTS t_audit_change (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  session_id VARCHAR(64) NOT NULL,
  seq INT,
  file_path VARCHAR(1000),
  line_no INT,
  title VARCHAR(300),
  before_text VARCHAR(8000),
  after_text VARCHAR(8000),
  diff VARCHAR(16000),
  status VARCHAR(20),
  note VARCHAR(2000),
  reviewed_by VARCHAR(64),
  reviewed_at VARCHAR(32)
);
CREATE INDEX IF NOT EXISTS idx_audit_change ON t_audit_change(session_id, seq);

-- v3.11 报告审计：最终修复报告（add by ydlixd 20261210）
-- 审计完成后按方案 + 逐项修改 + 审计结论出具 Word 报告，可下载 Word / PDF。
ALTER TABLE t_audit_session ADD COLUMN IF NOT EXISTS report_docx VARCHAR(1000);
ALTER TABLE t_audit_session ADD COLUMN IF NOT EXISTS report_pdf VARCHAR(1000);
ALTER TABLE t_audit_session ADD COLUMN IF NOT EXISTS report_at VARCHAR(32);

-- v3.12 扫描任务实际开始时间（add by ydlixd 20261210）
-- 原实现只有创建时间：草稿任务晚些启动、任务排队后执行时，列表「开始时间」与耗时都按创建时间算。
-- 现在在真正开跑时写入 started_at，结束时按「started_at → finished_at」计算耗时；历史任务为空时回退创建时间。
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS started_at VARCHAR(32);

-- v3.16 扫描口径（add by ydlixd 20261214）
-- 原问题：勾选 Git 提交后只把工作区检出到该提交，扫描仍枚举整棵树，用户看到的扫描文件数等于整库。
-- 现在提交筛选按「相对父提交的变更文件」扫描，scan_scope=commit 表示增量口径，full/空 表示全量；
-- 历史行保持空值（按全量展示），无需回填。
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS scan_scope VARCHAR(20);

-- v3.13 报告审计按类别提交（add by ydlixd 20261210）
-- 修复/审计结果推送仓库时按问题类别分别提交，便于在仓库历史里按类回看与回滚；
-- 类别取自该文件命中问题的分类（安全合规 / 代码质量 / 依赖治理 / 未使用代码…）。
ALTER TABLE t_audit_change ADD COLUMN IF NOT EXISTS category VARCHAR(300);

-- v3.14 乐观锁：并发更新需要版本号（add by ydlixd 20261210）
-- 原实现 UPDATE ... WHERE id=? 不带版本条件，两个编辑同时提交会互相覆盖（后写覆盖先写）；
-- 现在每张业务表加 version 列，UPDATE 带 version=#{version} 且 version=version+1，
-- 0 行即说明数据已被他人修改；历史行默认 0，无需回填，显式列 INSERT 也不受影响。
ALTER TABLE t_project ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
ALTER TABLE t_repo ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
ALTER TABLE t_user ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
ALTER TABLE t_skill ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
ALTER TABLE t_scan_task ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
ALTER TABLE t_finding ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
ALTER TABLE t_notice ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
ALTER TABLE t_model_config ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
ALTER TABLE t_fix_session ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
ALTER TABLE t_audit_session ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
-- add by ydlixd 20261210 乐观锁（BANK-007）：技能规则行启用/停用同样是并发写，补 version 列，
-- UPDATE t_skill_rule ... 带 version=#{version} 且 version=version+1，历史行默认 0 无需回填。
ALTER TABLE t_skill_rule ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
-- v3.15 乐观锁：审计变更也需要版本号（add by ydlixd 20261210）
ALTER TABLE t_audit_change ADD COLUMN IF NOT EXISTS version INT DEFAULT 0;
