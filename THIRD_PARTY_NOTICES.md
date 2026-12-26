# 第三方组件说明

CodeGuard 使用或依赖下列开源组件。组件版本以 `backend/pom.xml`、`frontend/package.json` 及锁文件为准；各组件版权和完整许可条款归其作者所有。下表仅列出主要直接依赖，完整传递依赖及其许可证请查阅对应制品。

| 组件 | 用途 | 许可证（以制品元数据为准） |
| --- | --- | --- |
| Spring Boot / Spring Framework | 后端框架 | Apache-2.0 |
| MyBatis Spring Boot Starter | 数据访问 | Apache-2.0 |
| H2 Database | 嵌入式数据库 | MPL-2.0 或 EPL-1.0（双许可） |
| Apache POI | Word / Excel 报告 | Apache-2.0 |
| Apache Commons Compress / IO | 压缩与文件处理 | Apache-2.0 |
| re2j | 正则匹配 | BSD-3-Clause |
| Jackson | JSON 处理 | Apache-2.0 |
| Lombok | 编译期样板代码生成 | MIT |
| Vue 3 / Vue Router / Pinia | 前端框架与状态管理 | MIT |
| Vite | 前端构建 | MIT |
| Element Plus / @element-plus/icons-vue | UI 组件 | MIT |
| Axios | HTTP 客户端 | MIT |

如果你再分发本项目或修改后的版本，请同时保留相关第三方许可证和版权声明。若发现遗漏或版本变化，请提交 Issue 或 Pull Request。
