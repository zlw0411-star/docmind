# DocMind · AI 求职与模拟面试 Agent（Spring AI + Agentic RAG + 状态化面试引擎）

基于 **Spring Boot 3.4 + Spring AI 1.0 + 阿里云百炼（DashScope / 通义千问）** 实现的企业级求职与模拟面试智能体（Agent）。

## 核心功能
1. **简历管理与深度剖析**
   - 支持上传 PDF / DOCX / TXT / MD 简历，通过 Apache Tika 自动解析全文建档，并同步切分写入混合检索引擎。
   - 一键深度剖析：输出**四维量化评分**（项目含金量 / 技术深度 / STAR 表达 / 排版聚焦）、核心优劣势、**Before → After 逐条改写示范**以及**推荐求职方向**。
2. **岗位 JD 匹配与简历定制**
   - 内置确定性技能词匹配服务（`JdMatchService`），准确计算简历与目标 JD 的关键词覆盖率、命中项与缺失项（避免大模型凭空估分）。
   - Agent 结合简历全文与客观匹配数据，输出差距分析、针对目标岗位的简历改写建议与高频面试押题。
3. **沉浸式状态化模拟面试**
   - 内置模拟面试状态机（`MockInterviewService`），按会话跟踪目标岗位、面试轮次、考察维度与每轮 1~10 分打分。
   - 面试官 Agent 基于**你的简历项目 + 目标 JD** 逐轮追问，每轮给出即时点评与参考思路，结束时汇总生成**结构化面试评估报告**，支持一键导出 Markdown。
4. **Agent 执行轨迹实时可视化**
   - 升级为结构化 SSE 事件流（`tool_start` / `tool_end` / `token` / `done` / `error`），前端实时展示 Agent 每一步调用了什么工具、入参、耗时与返回摘要。
5. **Agentic RAG（混合检索 + Rerank）**
   - 保留并封装了「向量召回 + 自研中文 BM25 召回 → RRF 融合 → DashScope `gte-rerank-v2` 精排（失败自动降级）」作为 `searchKnowledgeBase` 工具，可额外上传面经、八股文或公司资料供 Agent 自主检索引用。

## 技术栈
| 层 | 选型 |
|---|---|
| 语言/框架 | Java 17 + Spring Boot 3.4.5 + Spring AI 1.0.0 |
| 大模型 & 向量 | 阿里云百炼 DashScope（OpenAI 兼容）：`qwen-plus` / `text-embedding-v3` |
| 精排 Rerank | DashScope `gte-rerank-v2`（失败自动降级） |
| 向量库 | 默认 `SimpleVectorStore`（文件持久化）/ 可选 **pgvector** |
| 混合检索 | 向量检索 + 自研 BM25（中文单字+二元组）→ RRF 融合 → Rerank |
| Agent 工具编排 | Spring AI `@Tool`（8 个求职/检索/面试工具）+ 结构化 SSE 轨迹推送 |
| 文档解析 | Apache Tika |
| 前端 | 零依赖原生 HTML/CSS/JS 工作台 + 内置 Markdown 渲染 + 报告导出 |

## 系统架构
```
上传简历/资料 → Tika解析 → 简历全文建档(resumes.json) + 切片入库(向量库 + BM25 docs.json)
用户请求 / 快捷工作流 → ChatController (结构化 SSE)
  └─ Spring AI ChatClient + MessageChatMemoryAdvisor(20条记忆) + CareerAgentTools(@Tool)
       ├─ getResumeContent / listResumes        读取简历全文与列表
       ├─ getTargetJd / analyzeJdMatch          读取 JD + 确定性关键词覆盖率计算
       ├─ searchKnowledgeBase                   混合检索(向量+BM25) → RRF → Rerank
       └─ startMockInterview / recordInterviewEvaluation / getInterviewReport
```

## 快速开始
1. 在阿里云百炼获取 API-KEY
2. 在项目根目录设置环境变量并启动：
   ```powershell
   $env:DASHSCOPE_API_KEY = "sk-你的key"
   mvn package
   java -jar target\docmind-0.0.1-SNAPSHOT.jar
   ```
   > 若本地网络访问 Maven Central 较慢，可附加 `-s settings.xml` 使用镜像。
3. 浏览器打开 <http://localhost:8080>：
   - 左侧上传简历、粘贴目标岗位 JD（立即显示关键词匹配度）
   - 点击顶部 **🔍 深度剖析简历** / **🎯 JD 匹配与简历定制** / **🎙️ 开始模拟面试** 体验完整 Agent 工作流

## 切换 pgvector 持久化（可选）
```powershell
docker compose up -d db
mvn -s settings.xml -Ppgvector -DskipTests package
java -jar target\docmind-0.0.1-SNAPSHOT.jar --spring.profiles.active=pgvector
```

## 主要 API
- `POST   /api/resumes/upload`：上传简历（解析全文建档 + 向量/BM25 入库）
- `GET    /api/resumes` / `DELETE /api/resumes/{id}`：查询 / 删除简历
- `GET    /api/jd` / `POST /api/jd`：读取 / 保存目标岗位 JD
- `GET    /api/jd/match?resumeId=`：计算简历与 JD 的确定性关键词匹配度
- `GET    /api/interview/{conversationId}`：查询当前会话的模拟面试轮次与得分状态
- `POST   /api/chat/stream`：Agent 结构化 SSE 流式对话（`tool_start` / `tool_end` / `token` / `done`）
- `POST   /api/ingest`：上传补充知识库资料（面经/八股文/文档）
- `GET    /api/search?q=`：独立调试混合检索 + Rerank 效果

## 离线检索评测与 CI 验证
项目内置 `RetrievalEvaluationTest`（12 篇技术/求职语料 × 10 组语义改写与精确术语查询），离线验证单路召回与混合 RRF 融合效果：

| 检索策略 | Recall@4 | MRR | 说明 |
| --- | --- | --- | --- |
| 纯向量检索（Vector Only） | 0.50 | 0.500 | 语义泛化强，但精确参数/缩写易漂移 |
| 纯 BM25 检索（中文单字+二元组） | 0.90 | 0.783 | 精确字面命中高，纯语义改写易漏召回 |
| **混合 RRF 融合（Vector + BM25）** | **1.00** | **0.708** | **Recall@4 提升至 100%**，再交由 `gte-rerank-v2` 精排提升 Top-1 精度 |

GitHub Actions（`.github/workflows/ci.yml`）在每次 push/PR 自动执行 `mvn -B test` 与 `-Ppgvector` 编译校验。
