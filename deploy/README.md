# 部署与运维指南

本说明替代早期“多站点共存、公开 HTTP 端口、固定演示账号、复用其他应用凭据”的部署示例。未自动连接或改变任何真实服务器。部署前确认域名、证书、权限、磁盘、备份、容量和真实业务边界；当前订单资金均模拟、身份人工核验，不处理真实支付。

## 1. 本机/隔离演示

见根目录 README：docker compose up --build --wait，入口 127.0.0.1:8091；只适合回环本地演示。MySQL 8、AI、Java 后端用独立 Docker 网络，不发布端口；命名卷分别保存 DB、公共商品图片、私有纠纷证据、AI 索引/知识库/埋点/模型缓存。MySQL 应用用户不是 root；内部 TLS 加密（默认 sslMode=REQUIRED）。默认 TF-IDF/词法模式，实际语义检索需确认健康状态与模型。

## 2. 公网 HTTPS 配置

确保 Docker Engine/Compose v2、域名解析和受信 TLS 证书。证书签发、续签及防火墙是部署管理员的外部责任，不在仓库内保存私钥。

- 设置根目录 .env 中全部必需随机秘密、PUBLIC_ORIGIN=https://你的域名（必须精确到协议、域名和非默认端口，不含路径或末尾斜杠），TLS_CERT_DIR 指向证书目录（包含 fullchain.pem / privkey.pem）。
- 私钥只授予发布容器 nginx 用户组读取权限，禁止全局可读（Linux nginx alpine 的组 ID 通常为 101；先验证镜像内 id nginx）。证书要与所访问域名匹配。CI 自签证书仅用于隔离测试，不适合真实服务。
- 默认 app 网络内 MySQL 仅提供加密连接；跨主机生产数据库必须按服务器实际证书配置 JDBC sslMode=VERIFY_IDENTITY、CA truststore 和最小权限数据库用户。通过 DATABASE_URL、DATABASE_USERNAME、DATABASE_PASSWORD 覆盖。不得使用明文 MySQL 或 sslMode=PREFERRED/DISABLED。数据库内部卷也应做磁盘加密与离线备份。
- 运行：

      docker compose -f docker-compose.yml -f docker-compose.tls.yml config -q
      docker compose -f docker-compose.yml -f docker-compose.tls.yml up --build --wait

公网只监听 443；HTTP 8091 仍只绑定回环，无安全 Cookie 登录。后端强制 prod 配置、安全 Cookie、可信 HTTPS Origin、内部 AI token、非空强签名密钥和订单 AES 密钥；前端由 Nginx 提供构建产物，同源转发 Cookie、上传和 SSE 事件，绝不反代 Actuator/AI/DB。设置 CSP、HSTS、X-Frame-Options、nosniff、Referrer/Permissions Policy 等头；上传 URL 由后端授权，代理禁缓存，私有证据不在公开目录。

## 数据库迁移

Flyway 是唯一启动迁移入口。空库自动迁移 V1（历史基线）→ V2（数据一致性预检）→ V3（安全约束、订单/认证等升级）→ V4、V5、V6、V7（身份资料密文、访问审计与留存字段）及后续版本。生产严禁配置 baseline-on-migrate=true、SQL init 或 clean。迁移失败会阻止启动。迁移记录见 flyway_schema_history。

**已有数据库（旧 MyBatis/JPA）不得直接升级主库试错。**

1. 停止写入，将旧库、上传及证据/AI 目录、配置和订单数据密钥备份到受控位置；先做恢复演练与临时库对照，确保 schema 与 V1 相同。旧 JPA 库必须先逐项核对历史 docs/sql/upgrade_to_mybatis.sql，不要盲目执行。
2. 检查已有非预期的列、索引/表、空值、异常状态、孤儿外键、重复评价/活动订单或纠纷。读 V2__preflight_legacy_integrity.sql 中的明确预检；用对应 SELECT 查询确定异常记录，由授权管理员修复问题，不自动删除历史数据。V3 涉 DDL、旧实名认证资料改为待人工审核、历史资金记录标记为不可验证快照、敏感运输字段加密/迁移处理；已有旧密钥或明文数据按实际迁移流程审核。
3. **仅**在已确认等价于 V1 的历史库副本、已有备份且无迁移记录时，让管理员显式 baseline，然后 migrate/validate。命令应使用私有环境中的 FLYWAY_URL、FLYWAY_USER、FLYWAY_PASSWORD，勿将密码写入命令行：

       cd demo1
       mvn -B -Dflyway.locations=filesystem:src/main/resources/db/migration -Dflyway.baselineVersion=1 flyway:baseline
       mvn -B -Dflyway.locations=filesystem:src/main/resources/db/migration flyway:migrate flyway:validate

空库不执行 baseline。正式迁移前验证每个版本；失败后不强行 repair/clean，应从备份恢复或由数据库管理员核查执行到哪里（MySQL DDL 非整体事务）。不编辑已发布的迁移 SQL。

历史弱默认账号不能作为恢复管理员的途径。若没有可用可信管理员，由有权的数据库管理员验证归属后离线生成 BCrypt 哈希，在维护窗口更新目标账号密码、标记需首次改密并清理该账号会话记录；不得再次通过默认账号密码登录，不要提升旧账号角色。空库可由显式 bootstrap 配对学号和强密码初始化一次。认证资料一律等待管理员核实，不把曾经自动设置的 verified 当成真实认证。

订单收件信息使用 APP_ORDER_DATA_KEY（Base64 32 字节），旧明文由运行时迁移任务处理；终态收件信息仅在显式配置 ORDER_RETENTION_DAYS（app.order.retention-days / APP_ORDER_RETENTION_DAYS，0..36500；默认0禁止定时清理）后按策略进行有界脱敏，保留订单与资金记录；180天仅为回归测试 fixture，不作为线上默认。纠纷证据位于 APP_PRIVATE_EVIDENCE_DIR 独立非公开目录，保留哈希、访问控制和审核链，不自动删除裁决记录。身份资料使用独立 AES-GCM 密钥；可配置 IDENTITY_DATA_KEY（系统属性 app.identity.data-key / APP_IDENTITY_DATA_KEY，Base64 32 字节），留空时基于订单密钥进行有域分离的 HMAC 派生，不直接复用 AES 密钥。启用后不能随意在显式密钥和派生密钥间切换，轮换前需专门设计可恢复的重加密迁移并备份相关密钥。学号仍用于登录/唯一索引，保证最小授权、列表脱敏和必要的精确查询，不宣称全部字段都加密。身份用户可主动撤回资料；管理员仅在待审核详情/受限历史里按需访问并审计。对于未通过/待审资料、禁用账号资料、历史证据和访问审计日志，IDENTITY_UNAPPROVED_DAYS、IDENTITY_DISABLED_DAYS、IDENTITY_AUDIT_EVIDENCE_DAYS、IDENTITY_ACCESS_LOG_DAYS（0..36500；默认0不自动删除）由实际运营/合规政策单独批准后启用，不能默认销毁争议记录或用户历史。备份须按同一保留期限处理并做密钥恢复演练。订单密钥须安全持久保管，定期演练密钥与数据库备份恢复；不要仅因为换服务器就重置它。生产应用和 DB 授权按环境划分（首次迁移需要 DDL 权限，后续运行可用独立最小 DML 账号、将迁移独立执行）。

## 3. 非容器 Linux 服务（可选）

不推荐与其他项目共用数据库 root 密钥、LLM 凭据或运行数据目录。创建专用系统账号、专用 DB/用户，自行设置访问控制、TLS 证书和监控；准备经过测试的 jar、前端 dist、AI app 与依赖。将生产模板复制为外部配置（权限 600），禁止把本地配置打入 jar：

- /opt/secondhand/backend/application.properties：从 application-prod.template 复制并设置部署域名、真实 TLS JDBC、强密钥与共享 AI token；
- /opt/secondhand/ai-service/.env：从 ai-service.env.template 复制并配置相同 token；只使用本项目合法的 API key；
- 独立可写目录：uploads、private-evidence、AI data，文件仅运行账号访问。知识库种子首次复制一次，之后保留运营目录，不覆盖已编辑内容；
- 复制两个 systemd unit 到 /etc/systemd/system/，后端只绑定 127.0.0.1:8081、管理端口 9091，AI 只绑定 127.0.0.1:8010、单 worker；
- nginx-secondhand.conf 为独立 HTTPS 8091 模板，证书路径为 /etc/nginx/tls/fullchain.pem、privkey.pem，复制 nginx/security-headers.conf 到 /etc/nginx/snippets/secondhand-security-headers.conf，先配置实际域名与端口，不与既有站点冲突。该模板应在 nginx http 上下文 include，访问日志仅记方法、路径及响应指标，不记录查询参数、请求体、认证头或 Cookie；错误日志同样须限制访问与保留期限。外层代理也须排除包含身份查询和其他敏感内容的原始 URL/请求体。
- 由服务器管理员执行 bash /opt/secondhand/deploy/deploy.sh；该脚本只校验当前配置、准备独立目录、按健康检查顺序重启并重载 Nginx，不会复用其他项目密钥、改其他站点配置、自动修改已有 DB 用户或用猜测的账号重建索引。

## 4. 健康检查、监控及告警

容器健康依赖：MySQL 可实际查询 → 后端连接池/迁移/就绪探针；AI /health 表明本地服务就绪并区分 embedding/index 兼容状态。前端 /healthz 验证静态代理入口，API 实际探测 /api/goods；不将单一 200 等同于所有功能正常。

    docker compose ps
    docker compose exec -T backend curl -fsS http://127.0.0.1:9090/actuator/health/readiness
    docker compose exec -T backend curl -fsS http://127.0.0.1:9090/actuator/prometheus
    docker compose exec -T ai-service python -c "import urllib.request; print(urllib.request.urlopen('http://127.0.0.1:8000/health').read().decode())"
    # Optional monitoring stack; UI only on 127.0.0.1:9091.
    docker compose -f docker-compose.yml -f docker-compose.monitoring.yml up -d

Actuator 只开放 health/prometheus、健康详情隐藏。Prometheus 自带连接池等待、HTTP 5xx 比率、P95、磁盘容量、服务不可达告警规则（见 deploy/monitoring）。告警在 Prometheus UI 可检查；邮件/微信等外部告警通知还需管理员实际配置受信 Alertmanager/接收端，不承诺已发送。容量监控应补充主机 CPU/RAM、DB 备份、AI 模型费用和知识索引；本机资源条件不同，不承诺统一容量。

检查日志时不要复制凭据、个人地址或数据库完整异常到公开渠道。维护用户/订单/纠纷数据按业务保留期限和合规要求进行脱敏/删除，备份恢复也遵循相同访问边界。

## 5. 发布和回退

CI 构建/回归/容器 smoke 测试通过后，由管理员批准正式升级；不自动连接任何服务器。升级保留 named volumes、.env 和密钥；禁止直接覆盖知识库数据、随意删除 data/卷。新版本失败应按迁移和备份策略恢复，不把已升级数据库直接交给旧版本。

### TLS 宿主端口与冲突

默认 TLS 网关为 0.0.0.0:443，容器内部 8443；如与既有 HTTPS 服务冲突，可显式配置 TLS_HOST_BIND 和 TLS_HOST_PORT（例如仅回环 127.0.0.1:18443 供受信上游代理或测试），并将 PUBLIC_ORIGIN 设置为浏览器访问的真实 HTTPS 来源（非默认端口应包含端口）。CI 使用独立回环端口避免 runner 的 443 占用，另静态验证默认生产映射为443。
