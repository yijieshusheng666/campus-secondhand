# 校园二手交易 AI 内网服务

这是 Web 平台的内部 AI 组件，不是对浏览器或互联网公开的 API。业务登录、管理员权限及商品可见性均由 Java 主站校验；AI 侧仍强制验证内部服务凭据。

## 启动与配置

默认轻量模式（哈希词频，**非语义向量**）：

    cd ai-service
    python -m pip install -r requirements-prod.txt
    python -c "import secrets; print(secrets.token_hex(32))"

将上一步生成的强随机值写入仅本地的 `.env`（从 `.env.example` 复制），设置 `OPS_TOKEN`；Java 后端的 `AI_OPS_TOKEN` 必须是同一值。设置 `EMB_FORCE_TFIDF=true`，并用：

    python -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --workers 1

生产 Compose 仅允许 Java 后端内网访问 8000，不应发布宿主端口；不启用浏览器 CORS 或 Swagger/OpenAPI 页面。必须保留 index、knowledge、metrics 可写持久目录。同一套卷只能有一个工作进程，启动文件锁拒绝其他 worker/repl 同时修改。配置缺失、短于 32 字符或含空白的内部令牌时禁止启动或调用 AI。

`GET /health` 供本地部署检查，`GET /ai/health` 带令牌供 Java 检验真实连通性及鉴权。HTTP200、`ready:true` 表示本地服务就绪，**并不表示远程模型已联网验证**。 `llm.configured` / `llm.mode` 描述配置状态；调用时可降级。 `index.compatible:false` 明确提示商品索引需要完整重建（允许 Java 启动完成重建）；搜索及增量写入返回 HTTP503，不冒充没有结果。

### 检索模式

| 模式 | 实际算法 | 如何开启 |
|---|---|---|
| `tfidf`（兼容历史字段名） | jieba + HashingVectorizer 哈希词频，不包含 IDF、不是语义模型；需要真实词汇证据避免纯哈希碰撞 | 默认轻量镜像或 EMB_FORCE_TFIDF=true |
| `vector` | 本地 BGE 模型稠密语义向量 | 安装 requirements.txt 或 Docker build-arg ENABLE_DENSE_MODEL=true；挂载已下载模型、EMB_FORCE_TFIDF=false |

生成模式是独立能力：未配置 LLM 时，使用达阈值的知识条目原文作抽取式回答。不可用时如实告知。RRF 融合使用 BM25 和实际生效的稠密或哈希向量；没有 CrossEncoder。不要将词频匹配宣传为完整语义检索。

## 内部 HTTP 契约

全部 `/ai/**` 请求必须携带 `X-Ops-Token: <内部令牌>`；前端不得获知该值。Java 必须剥除浏览器伪造内部头，使用当前服务端身份填入 `X-Operator`。仅可信管理员可经主站调用运营写接口，且 AI 验证正整数管理员 ID；无可信登录身份不得提交个人上下文。

| 方法 | 路径 | 说明/限制 |
|---|---|---|
| GET | /health, /ai/health | 存活/就绪状态；内网路径需要令牌 |
| POST | /ai/embed | 最多 100 条、每条 2000 字 |
| POST | /ai/index | 按 goodsId 覆盖，最多 1000 条 |
| POST | /ai/index/rebuild | 全量替换，最多 10000 条；空数组清空 |
| POST | /ai/index/delete | { "goodsIds": [123] }；最多1000个正 ID，可幂等删除 |
| POST | /ai/search | top_k 1–100，query 500 字；主站必须按当前数据库可售状态过滤结果 |
| POST | /ai/chat, /ai/chat/stream | question≤500 字，history≤12 条×500 字，role=user/assistant；top_k 1–20 |
| POST | /ai/summarize, /ai/negotiate | 有界摘要/议价输入，可用规则降级 |
| POST | /ai/moderate | title≤100、description≤2000；严格 ok/warn/block 等级；reviewRequired 为人工核验提示 |
| POST | /ai/vision | 严格 Base64、解码≤5 MiB、像素≤1600万；仅 JPEG/PNG/WebP/GIF 匹配 MIME，解码标准化后才送配置的视觉模型 |

请求体在 JSON 解析前按实际接收字节限制 ≤8 MiB，包括使用 chunked 编码；全服务默认每分钟 240 次、同时最多 8 个业务请求，429 返回 Retry-After。Java 主站仍需按用户/匿名来源限流。 `LLM_TIMEOUT` 范围 1–60 秒，模型流具有总体截止时间并验证明确正常结束；模型输出有 token 和文本上限。远程模型及视觉调用失败不会向客户端返回内部 URL、原始异常或凭据。

### 个人查询

Java 根据当前认证账号的数据生成最多8000字符的 JSON 字符串 `personalContext`，可提供 `personalRequest:true`。契约：

    {"goods":[{"id":1,"title":"商品","status":"在售","price":10}],
     "buyOrders":[{"id":2,"goodsTitle":"商品","status":"待付款","goodsPrice":10}],
     "sellOrders":[],
     "wants":[{"id":3,"title":"求购","status":"求购中","maxPrice":20}],
     "truncated":true}

各列表至多5条，严禁包含身份号码、电话、住址或其他账号的数据。个人查询不把记录传入模型或日志，按严格数据结构生成有限的确定性摘要；匿名、无上下文或结构无效时 `mode:refused,sources:[]`，不退回通用知识库假装已读取订单。 `truncated:true` 时不得宣称准确总量。历史/知识条目作为序列化 JSON 数据隔离，角色限制且无工具执行能力；不应把提示词约束宣称为对所有模型幻觉的绝对保证。

### SSE

响应 `text/event-stream`，每个 JSON 事件以空行结束。正常 `meta → delta… → done`；`done.answer` 等于已返回正文。模型中断且已发送部分正文时，`error.text` 整段替换正文，然后仍发送 `done`，不拼接错误文本。依赖检索错误时返回 `mode:unavailable,refused:true`；个人缺失数据返回明确拒答。服务不可用的 HTTP 失败与中途失败不能视为模型在线。不存在多余的 log 事件。

## 运营端与持久化

`/ai/ops` 下所有读写、统计和 CSV 出口强制内部鉴权。POST/DELETE 写操作另需可信的 `X-Operator`。

- `GET /kb/shards`、`GET /kb/entries?shard=&q=&limit=&offset=`：已限定5分片和查询长度，总目录最多2000条。
- `POST /kb/entries` 仅新增（ID 留空自动生成；已有 ID 返回 409，不覆盖）；`PUT /kb/entries/{id}` 仅更新现有条目（路径 ID 固定；若提供正文 ID 必须一致；分片必填且不可改变；不存在返回 404）。单条旧 POST upsert 调用者应改用 PUT 更新。省略可选元数据保留原值；明确提供空值则按字段原有规则清除或取默认值。
- `DELETE /kb/entries/{id}`、`POST /kb/import`：显式批量导入仍支持按 ID 更新，同一批次重复 ID 或跨分片移动会拒绝整批。ID 使用 UUID 或经验证 ID，批量100条、标签≤30×80字、标题≤200字、内容≤8000字；批量更新原子提交。
- `POST /kb/reindex`：从持久目录重建混合索引。
- `GET /kb/entries.csv`、`GET /kb/audit?limit=`、`GET /stats/summary`、`GET /stats/top-questions`、`GET /stats/misses` 及 CSV：读取鉴权、CSV 单元格公式注入防护、日志和统计读取有界。

五个知识分片 JSON 作为初次部署种子数据，运营更新持久化到唯一的 `data/knowledge/catalog-v1.json`。更新时先构建候选词频/向量索引，再原子替换完整目录并发布新状态；失败不发布半成品，重启可重建派生索引。不手工编辑运行中目录。已有旧版数据升级时，仅按原始默认条目内容精确哈希更新不实支付/身份核验等说明，管理员自定义内容不覆盖，需运维自行复核其正确性。

商品索引用单一 NPZ 快照存储 ID、文本、向量和 embedding 签名，旧 JSON+NPY 可读取，但旧签名缺失需重新全量索引。向量模型/词频算法更换后必须重建。磁盘文件损坏明确阻止启动而不是静默空索引；先在隔离备份中恢复/重建，不删生产文件来掩盖异常。

运营审计写入应包括真实后端管理员 ID 和请求/结果事件。日志（单文件4MiB + 1个轮转）记录到 metrics 目录；统计只保留 allowlist 业务话题，不记录真实提问、个人记录、远程模型密钥、原始错误。统计 scope=current-process；重启计数重新开始，不冒充历史总量。生产全量监控和长期审计归档需外部日志/告警系统，见部署说明。

## 审核及演示业务边界

- 内容审核的本地规则始终执行，模型只返回精确等级；否定语境的明确描述标为人工核验，不因不确定自动放行。模型缺失或故障时 `reviewRequired:true`，Java 持久化待人工审核，不可自动上架。
- 订单支付、退款、托管均为模拟状态，**无真实支付渠道或资金转移**；身份格式校验不是真实学校身份核验。学校官方接入和真实支付必须先具备独立凭据、真实服务及验收环境，不在本演示中伪造。

## 环境参数

| 变量 | 默认 | 含义 |
|---|---|---|
| OPS_TOKEN | 必填 | 强随机内部服务令牌，至少32 ASCII字符，不得含空白 |
| EMB_FORCE_TFIDF | 镜像 true | 强制词频模式 |
| EMB_MODEL | BAAI/bge-small-zh-v1.5 | 本地密集向量模型 |
| LLM_BASE_URL / LLM_API_KEY / LLM_MODEL | 空 | OpenAI 兼容生成接口配置 |
| LLM_TIMEOUT / LLM_MAX_TOKENS | 20 / 800 | 超时与生成资源上限 |
| VISION_BASE_URL / VISION_API_KEY / VISION_MODEL | 空 | OpenAI 兼容视觉模型配置 |
| AI_MAX_REQUESTS_PER_MINUTE / AI_MAX_CONCURRENT | 240 / 8 | 内部服务总配额 |
| INDEX_DIR / KNOWLEDGE_DIR / METRICS_DIR | data/index, data/knowledge, data/metrics | 持久数据目录 |

## 回归测试

    python -m pytest -q

测试固定词频模式且禁用实际远程模型/视觉凭据，复制知识分片到隔离目录并使用临时日志/索引；验证权限、资源上限、故障注入、知识原子写入、流协议、检索拒答、个人授权边界、图片和模型审核。真实 BGE 质量、远程 LLM/视觉、生产反向代理/TLS、Docker 集成仍需在配置完对应环境后单独验证。
