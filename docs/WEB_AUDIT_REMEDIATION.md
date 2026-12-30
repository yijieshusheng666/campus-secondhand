# 真实 Web 回归整改矩阵（2026-12-30）

## 基线与验证边界

审计基线：`7d7a078bde7ab5263d7ff9fe52f4389506b6c65c`。旧 CI 的浏览器作业使用 mock HTTP API，真实 Compose 作业主要使用 HTTP 客户端；两者不能互相替代，实际 UI 与服务状态契约脱节才导致此前绿色 CI 仍遗漏业务入口。此次以相同基线独立并行修复，再合并、构建、真实栈交叉验证。

本地实际栈：生产 Vite dist、Spring Boot、MySQL 8.0.32（JDBC SSL REQUIRED，TLS_AES_256_GCM_SHA384）、FastAPI（TF-IDF + 提取式答案、外部生成模型未配置）、真实无头 Chromium/Chrome。使用空白隔离数据库、合成账号、真实合成 PNG、独立浏览器上下文及回环端口；不访问真实账号/订单、支付渠道或生产数据。产品代码第一次全栈验证提交 `7db0315`，AI 金融同义词增强后 `f848e22`（只变更 Python 逻辑/测试，重启 AI 后重新验证）。后续提交仅增加测试脚本、测试稳定性、CI 和文档。

局部故障通过浏览器路由拦截注入，并明确区分注入响应和实际后端请求：会话断网、AI 429。其他业务流程真实访问后端、数据库与本地 AI；图片验证检查实际持久化文件和浏览器解码，不是假造 UI 数据。未验证真实移动原生应用、实际支付/资金结算、学校权威身份服务、付费 LLM/视觉模型及生产规模；模拟资金界面与 AI 公共政策不得声称真实支付。

## 逐项根因与回归

| ID | 真实根因 | 修复边界/源码 | 回归通过证据 |
|---|---|---|---|
| P1-01 | 将网络失败当注销，清除缓存时间使路由 guard 与 App watcher 相互递归刷新，未区分确认匿名与暂不可用。基线一次私有页故障 10 秒内 1926 次 auth/me。 | `frontend/src/session.js`、`App.vue`、`router.js`、`utils/sessionPolicy.js`：401 才确认匿名；私密视图 fail closed；统一 single-flight、超时、指数退避、代际隔离和单次跳转；保持原 URL、手动恢复。 | `session.test.mjs`（1926 次刷新信号、失效/切换/401/503/过期响应）；`session_recovery_browser.py` 真实 admin 有效 cookie 后注入网络故障，100 次 focus 信号只有 1 次 auth/me，恢复无需重新登录；另一用例验证真实 logout 与跨标签会话清除。 |
| P1-02 | 纠纷与订单视图未构成证据闭环，缺少双方业务入口和订单侧授权读取，管理端缺状态/进度；卖方裁定身份需来自实际提交人。 | `DisputeController.java`、`DisputeMapper.xml`、`OrderMapper.xml`、`Orders.vue`、`User.vue`、`DisputeWorkbench.vue`、`DisputeEvidenceHistory.vue`、`DisputeEvidenceImage.vue`、`admin/Disputes.vue`：真实双方证据、文本/物流/关联对话/私有图片、服务器截止/计数/资格、证据审查及申诉追加。 | `TradeIntegrationTest` 真实 MySQL 权限与交易状态；`dispute_real_e2e.py` 14/14：买卖双方及第三者、真实图片、授权证据、未到窗口/未达条件禁裁、裁定模拟退款、申诉、不可改写历史，无页面异常。 |
| P1-03 | 已通过状态把撤回入口隐藏，状态复用错误使现有自助撤回能力不可达。 | `User.vue`、`verificationPolicy.js`：已有申请/通过/驳回均允许显式确认撤回；清除当前资料，保留必要审计历史并区分保留策略；不删账号。 | `verification-policy.test.mjs`、`browser_smoke.py`、`browser_identity_live.py`：真实已通过撤回、取消无写入、确认 HTTP 200/NONE、重新加载读取已清除、普通用户历史 403。 |
| P1-04 | 旧知识库描述真实担保、提现等内容，间接收费/取钱提问靠关键词命中，回答层没有统一资金语义边界。 | `ai-service/app/financial_policy.py`、`financial_evidence.json`、`policy_migration.json`、`routers/chat.py`、`routers/chat_stream.py` 及知识文件统一模拟政策，识别收费/提现/个人资金同义词；个人数据仍经授权边界，来源不泄露。 | `test_financial_policy.py`＋全量 Python；`live_ai_web.py` 真实 SSE 间接发布收费问题明确模拟、不冒充真实资金能力，访客个人资金无来源。未调用付费模型。 |
| P2-01 | 管理端历史入口错误绑定 PENDING，完成审核后工作台无法追溯历史。 | `admin/UsersManage.vue`、`verificationPolicy.js`：显式历史读取与待审原始资料分离，作用域、脱敏与失败处理。 | `browser_identity_live.py`：批准/驳回/撤回后均可读历史，却不能查看已结束的当前原始资料；普通角色403。 |
| P2-02 | SSE 后端已有引用数据而前端只处理文本；缺少终止帧/公共回答约束。 | `ChatPanel.vue`、`utils/knowledgeSources.js`、`routers/chat_stream.py`、`AiClient.java`：完成公共回答后渲染有限来源字段，明确个人/截断/错误无来源。 | `ai-web-policy.test.mjs`、`live_ai_web.py`：真实 SSE 引用编号可展开，访客个人回答无引用。 |
| P2-03 | 创建订单 CTA 宣称确认付款，未区分创建与模拟支付，前端倒计时不具服务器权威。 | `Home.vue`、`Orders.vue`、`OrderController.java`、`OrderLifecycle.java`、`utils/paymentDeadline.js`：明确创建待付款订单、当前为模拟交易；支付窗口来自服务器剩余秒数与本地单调钟。 | `OrderPaymentDeadlineTest`、`payment-deadline.test.mjs`；真实 `customer_live.py` 创建待付款订单不自动支付，`dispute_real_e2e.py` 验证窗口及仿真交易。 |
| P2-04 | 使用 truthy 判断数值，0 元等价于 null，破坏预算语义。 | `Wanted.vue`、`WantedSquare.vue`、`utils/format.js`：0 为免费/零预算，null 为不限。 | `customer-policy.test.mjs`、实际 `customer_live.py` 两个页面真实 0 元和不限显示。 |
| P2-05 | 登录重定向只恢复页面，未保留用户商品/操作意图。 | `Home.vue`、`utils/goodsIntent.js`：验证正整数商品 ID 与 buy/contact 白名单，登录后恢复对话/下单入口，不自动执行变更。 | `customer_live.py`：真实访客登录后恢复同一商品购买/联系；显式点击才产生待付款订单。 |
| P2-06 | 临时地址刻意仅内存保留，但 UI 文案“保存”暗示长期账户存储。 | `User.vue`、`Home.vue`：说明当前标签页暂存、刷新清除，不增加不必要 PII 持久化或地址接口。 | 真实 `browser_identity_live.py` 地址流程：显示暂存说明、关闭重开仍在、刷新后消失、不写持久浏览器存储/地址 API，中文取消不删除。 |
| P2-07 | 隐藏 ChatPanel 仍发健康检查；健康与搜索共用限流，将 429 错识为离线，关键词退化无冷却。 | `App.vue`、`ChatPanel.vue`、`utils/aiHealth.js`、`Home.vue`、`utils/aiSearchBackoff.js`、`AuthInterceptor.java`：仅打开时探测、single-flight/cache/退避、限流与离线分离、独立健康桶及尊重 Retry-After 的关键词回退。 | `ai-web-policy.test.mjs`、`customer-policy.test.mjs`；`live_ai_web.py` 隐藏零请求、打开一次、重开复用、故障注入429不声称 offline；`customer_live.py` 注入1次429，之后2次真实关键词 GET 200，无重复AI。 |
| P3-01 | Element Plus 全局命令式弹窗未配置中文上下文。 | `frontend/src/main.js`：全局 zh-CN，包括 programmatic MessageBox。 | 真实管理端取消、真实地址取消、客户模态取消均显示中文并无意外变更；`browser_smoke.py`。 |
| P3-02 | 分类是 mouse-only 交互元素且缺少键盘语义。 | `Home.vue`：真实按钮、状态/焦点样式和 Enter/Space。 | `customer_ui.py` 键盘操作，`customer_live.py` 真实商品浏览/键盘。 |
| P3-03 | 文件 input 只能单选，批量文件校验和数量处理不明确。 | `Publish.vue`、`utils/goodsUploads.js`：multiple，独立校验并保留合格邻居，数量/字节上限、真实 FormData。 | `customer_ui.py` 六图 multipart、混入失败类型/超限；`customer_live.py` 真实批量上传两张不同 PNG，审核后可解码查看。 |
| 附加画廊 | 旧详情仅首图，空图/损坏图直接出现裂图。 | `Home.vue`、`utils/goodsIntent.js`、`directives/imgFallback.js`：按存储顺序呈现完整画廊、过渡错误占位与重复失败保护。 | 实际 MySQL + 上传文件：两张不同存储 URL 均 nativeWidth>0、可切换，空图占位、375px 基础响应式；`customer_live.py`；重复404在 `customer_ui.py` 验证。 |

## 可复现验证与防复发

本次合并后的本地结果：Java **72/72**（5 个独立测试 schema、真实 MySQL TLS、0 跳过），Python **133/133**（最终同义词更新后），Node **44/44**；合计 **249/249** 自动化用例；ESLint、Vite production build、三套 production-bundle mock browser 脚本（基础、会话、客户）通过。真实 Web 分组回归 **33/33**（会话2、纠纷14、客户6、身份/地址6、AI5）。部分分组因测试定位/观察器问题单独重跑；统计不把失败的测试工具本身算作业务缺陷，也不把 mock 当真实栈。真实 AI 429/断网场景采用显式故障注入，其余端到端接口是真实运行。

在独立测试库启动实际应用（参见仓库 Compose 和 `frontend/tests/README.md`），使用随机测试账号与专用 bootstrap 管理员；仅回环 URL、显式 disposable 守卫：

- `python frontend/tests/session_recovery_browser.py --base-url http://127.0.0.1:8091 --disposable`
- `python frontend/tests/browser_identity_live.py --isolated-test`
- `python frontend/tests/dispute_real_e2e.py`
- `python frontend/tests/customer_live.py`
- `python frontend/tests/live_ai_web.py http://127.0.0.1:8091`

各脚本所需环境变量见其文件头部，全部必须来自合成测试环境，不能借用用户/真实业务账号。CI 现在在既有真实 API、混合负载、TLS 持久化检查之后启动一套新的可丢弃 Compose 测试栈，顺序运行上述真实 Chromium 脚本，避免前一轮测试污染数据和耗尽注册限额；不降低真实限流、不伪造成功。此前 mock 和正式 API/安全检查仍保留，并新增客户专项 mock。实际 CI 的逐项结论以对应提交的 Actions 运行结果为准。

