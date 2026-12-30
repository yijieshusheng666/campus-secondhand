# 校园二手交易平台

面向高校场景的 Web 二手交易应用：Spring Boot 3.5 / MyBatis / MySQL 8、Vue 3 / Vite、独立 FastAPI AI 服务。包含商品发布与审核、课程号搜索、求购撮合、订单状态机、双向评价、纠纷、消息与 AI 客服。

**真实业务边界：** 当前资金记录与付款、退款、放款均为模拟交易，不接收、托管或转移真实资金；校园身份采用资料提交与管理员人工核验，不宣称自动对接教务或官方实名认证。配置语言/视觉模型可使用远程 API，未配置时有明确降级。历史截图与历史压测不是当前构建的验收证明。

**个人资料与临时地址：** 在个人中心可撤回当前待审核、已通过或未通过的身份核验，取消实名标识并清除当前核验资料，不删除账号及交易；历史审核按运营留存政策处理。临时收货地址仅存于当前浏览器标签页运行内存，刷新、关闭、退出或重新登录后清空，不是账号地址簿。提交订单时才将所选地址作为该订单的履约资料提交。

**字段约束：** 校园核验姓名允许 2–10 个 Unicode 字符，由汉字组成，间隔点「·」或「・」仅作为汉字之间的分隔符，不允许独立或连续使用。人工核验只记录 1–120 个字符的可追溯校方记录编号（字母、数字及编号分隔符），不允许链接、原始联系方式或常见证件号形状。历史不合规编号在授权历史响应中标为隐藏，保留加密记录及审计结论，不自动销毁既有资料；实际留存期限仍按运营配置。分类名称 1–20 个字符、图标 0–8 个字符（留空用默认图标）、排序为 0–999 的整数，新增省略排序默认 0，修改省略排序保留原值。前端与服务端均校验，超限输入不写入数据库。

## 安全启动（推荐）

安装 Docker Engine + Compose v2，在仓库根目录操作：

1. 复制 .env.example 为 .env（Git 已忽略）；生成**各自不同**的 MySQL root/应用密码、AUTH_SECRET、OPS_TOKEN 与 ORDER_DATA_KEY，例：openssl rand -hex 32，订单数据密钥则用 openssl rand -base64 32。保存于安全位置；不要把省略号、样例值当作真实凭据。密钥不应每次重启重新生成。身份资料可选 IDENTITY_DATA_KEY（32字节Base64），或由订单密钥域分离派生；不得在既有密文库随意切换。身份证明、历史访问记录和终态订单运输资料留存期限均按明确的运营政策配置，默认不自动删除，身份资料支持本人撤回。
2. 若是新建空库，按需设置 BOOTSTRAP_ADMIN_STUID（4-20 位字母或数字）与强随机 BOOTSTRAP_ADMIN_PASSWORD。初始化仅在空用户库且显式配置时执行，不会创建固定管理员，也不恢复被撤销的角色。初始化完成后从配置移除这两个值；历史库必须使用已有可信管理员或按迁移说明处理。
3. 运行：

       docker compose up --build --wait

4. 打开 <http://127.0.0.1:8091>。**仅 Web 入口绑定本机回环地址。** 后端、AI、MySQL、管理指标端口均不映射到宿主机；数据库、知识库、索引、上传、私有纠纷证据等使用独立持久卷。

公网部署使用 [TLS overlay 与操作手册](deploy/README.md)，不要把本地 HTTP 演示端口改为公网监听。停止服务用 docker compose down，保留卷；不要对有数据的环境执行 down --volumes。

## 本地开发（不用 Docker）

要求 JDK 17+、Maven 3.9+、Python 3.11、Node.js 22+、独立 MySQL 8 测试库（不要使用生产库）。

- 通过管理员创建专用库/非 root 应用账号，启用 TLS；本地 MySQL URL 使用 sslMode=REQUIRED，生产应验证证书和服务端身份。历史库先按 [升级章节](deploy/README.md#数据库迁移) 处理。Flyway 从空库执行版本迁移，拒绝自动基线覆盖。
- 将 demo1/src/main/resources/application-template.properties 复制到 demo1/config/application-dev.properties，填自己的数据库、签名密钥、订单数据密钥、与 AI 相同令牌。这个目录不进入 Git/JAR。局部调试只能用 dev profile；生产必须启用 prod。不要再使用原位 src/main/resources/application.properties；旧本地配置应迁移到外部 config，防止构建打包秘密。
- AI 侧复制 ai-service/.env.example 为 ai-service/.env，设置同一个 OPS_TOKEN（不少于 32 字节随机值），按需配置 LLM/VISION。以下命令均在独立终端运行：

      cd ai-service
      python -m venv .venv
      # 激活 .venv（Windows .venv\Scripts\activate；Linux/macOS source .venv/bin/activate）
      python -m pip install -r requirements-prod.txt
      python -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --workers 1

      cd demo1
      mvn -B spring-boot:run -Dspring-boot.run.profiles=dev

      cd frontend
      npm ci
      npm run dev

Vite 默认转发到本机 8080，可用 VITE_BACKEND_URL 切换开发目标；生产镜像只提供静态构建文件和同源反向代理，不运行 Vite 开发服务器。AI 端口 8000 仅后端可信调用，管理、索引、搜索/推理 API 均要求内部 token；浏览器不直达 AI。控制台中登录可信管理员后可执行商品索引重建。

## AI 模式与功能

部署默认 EMB_FORCE_TFIDF=true，为轻量词法/哈希向量召回，不等同于 BGE 语义检索。通过健康状态确认实际 embedding.mode。如需密集语义检索，安装 requirements.txt 或使用支持密集模型的镜像构建选项、挂载合法本地模型，再切换模式并重建索引；索引维度不兼容时不伪装在线。知识库 RAG、流式 SSE、模型/规则降级、个人数据回答有独立测试；没有配置 LLM/视觉凭据时不声称调用成功。生产仅支持单 AI 实例和一个 worker；多实例扩展需要外部共享持久存储及协调。

## 测试与验收

    cd demo1 && mvn -B clean verify
    cd ../ai-service && python -m pytest -q
    cd ../frontend && npm ci && npm run lint && npm test && npm run build

Java HTTP/真实 MySQL 迁移与并发测试**仅在明确配置一次性测试库时运行**，未配置会显示跳过；不会默认连接本机业务库。CI 自动创建隔离 MySQL 服务并运行相关测试，同时测试 Python、前端、Compose 静态服务及 TLS 入口。GitHub Actions 产出测试报告和构建产物，不自动部署到仍需用户授权的真实服务器。

- [99 项逐项审计与验收矩阵](docs/AUDIT_REMEDIATION.md)
- [功能入口与可验证条件](docs/ROADMAP.md)
- [压测范围与复现](docs/压测报告.md)
- [部署、密钥、迁移与监控](deploy/README.md)
- [AI 子服务](ai-service/README.md)

## 架构

- demo1/src/main/java：身份与会话认证、商品/交易/消息/纠纷业务、AI 内部代理。
- demo1/src/main/resources/db/migration：可验证版本化 MySQL 迁移。旧 schema.sql 是历史基线，不作为启动迁移。
- ai-service：知识库、向量/词法召回、问答、内容审核、受信网内运营接口。
- frontend：唯一 Web 界面，基础响应式；不另设小程序或移动应用。
- deploy：静态构建、TLS、安全部署与告警模板。
- scripts / .github/workflows：测试与验收工具。
