# 自定义技能目录

运行时会扫描 `CPCM_SKILLS_DIR`（默认 `./skills`）下的 JSON、ZIP 或包含 `SKILL.md` 的子目录。此目录只保留说明文件，不包含任何第三方专有规则包。

直接放入一个 JSON 技能文件即可生效，最小结构如下：

```json
{
  "id": "team-rule-id",
  "name": "团队规则名称",
  "category": "安全合规",
  "industry": "通用",
  "severity": "高",
  "side": "后端",
  "description": "规则说明",
  "basis": "CWE / OWASP 等依据",
  "remediation": "修复建议",
  "rules": [
    {"label": "规则标签", "pattern": "Java 正则表达式"}
  ]
}
```

完整示例见 [examples/skills/example-login-rule.json](../examples/skills/example-login-rule.json)。编写规则时请使用 RE2J 兼容的正则语法，避免灾难性回溯，并为规则说明适用边界和误报情况。
