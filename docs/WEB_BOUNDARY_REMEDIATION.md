# Web 全功能边界整改与复验（2026-12-30）

## 审计基线与范围

上一轮审计基线：`4603eb97af4bc3b476b82d08cab75606332ed6a7`（原 GitHub CI 4/4 通过）。真实Web 706条矩阵记录：681通过、21业务失败、1阻塞、2未暴露、1准备；21失败归并 **17个根因（P1=1、P2=10、P3=6，无P0）**。本轮针对这些17根因和原阻塞路径修复，保留之前14项修复及交易/权限/隐私约束。没有将旧706记录冒充本轮重新执行的测试总数。

## 逐项根因、修复和真实复验

| 编号 | 原动态证据/真正原因 | 根因修复（源码） | 实际复验（PASS） |
|---|---|---|---|
| B01 P1 | I24/25/26：URL、121字符、11位数字证据绕过前端，实际管理员API200并写历史。服务端缺权威编号契约。 | `IdentityInput.java`、`AdminManageController.java`、`IdentityPrivacy.java`、`verificationPolicy.js`、`UsersManage.vue`：写入前统一Unicode、安全编号/私密形状校验；非法历史证据隐藏展示，保留原加密记录，不破坏审计链。 | 真实MySQL `AuthDatabaseIntegrationTest` 新用例验证无状态/历史变更及既有非法加密证据保留；`browser_identity_live.py` 同源API与真实UI拒绝URL/121字符/11位及Unicode/带分隔数字；合法120字符审核通过；通过/驳回/撤回后历史可见且普通角色403。 |
| B02 P2 | CAT06 emoji21字符真实503；CAT07负排序真实200。缺类型和范围校验。 | `CategoryInput.java`、`UnicodeInput.java`、`CategoryController.java`（create/update共用）、`categoryPolicy.js`、`CategoriesManage.vue`：名称20、图标8 Unicode code points、排序整数0–999；保持可选字段语义。 | 真实MySQL和管理Web/API：无效新增/修改 HTTP400且不改变行；图标过长、-1、1000、分数拒绝，Unicode名称20、图标8、排序999合法，合法0和复合emoji更新成功。 |
| B03 P2 | P29：前端9.5MiB/后台9MiB不一致；有效PNG 9.23MiB实际400。 | `GoodsUploadPolicy.java`、`GoodsController.java`、`goodsUploads.js`、`Publish.vue`：服务端权威只读策略，受权客户端读取；6张、单5MiB、总9MiB；传输预算10MiB不增大；先校验全批后解码。UI安全回退不放宽规则。 | `customer_upload_live.py`：实际上传有效PNG精确5+4MiB成功持久化二图；9MiB+1客户端拒绝；直接真实API超总量/单张+1/空文件/伪MIME/七张均拒绝且不增加商品行；旧真实多图发布/无图仍通过。 |
| B04 P3 | 同P29真实业务400同时显示服务器返回错误和网络错误，双层错误展示职责不清。 | `httpPolicy.js requestFailureMessage`、`Publish.vue`：发布单一错误所有者，业务/413/超时/连接失败分别归类；其他公共请求方式不改变。 | 真实图片解码400仅一个业务Toast；明确注入实际连接断开时只出现真实网络提示、按钮恢复；mock HTML413提示容量而非网络失败。 |
| B05 P3 | U13头像DIV无Tab/键盘焦点。 | `User.vue`：原生radio group及label、可见focus/checked，复用服务端头像白名单。 | 真实Chromium以Tab/方向键选择并保存，刷新后读取同一头像；专项mock验证空格及焦点状态。 |
| B06 P3 | I05纯间隔点“··”真实200 PENDING，姓名正则只按允许字符/长度，未约束结构。 | `IdentityInput.realName`、`UserController.java`、`verificationPolicy.js`：2–10 Unicode code points，Han姓名与仅位于姓名片段间的·/・，不允许纯点/首尾/连续分隔。 | 真实UI纯点零写入；直接API400，仍NONE；合法补充平面Han与内部中点提交PENDING，有效人工审核不变。 |
| B07 P2 | O20真实退款恢复后0.422s MySQL在售、关键词命中，旧AI非空检索却漏目标；4.469s后才收敛，旧UI仍需重搜。真实库存和异步索引的权威关系错误。 | `GoodsMapper.xml findPublicSearchPage`、`GoodsMapper.java`、`AiController.semanticSearch`、`GoodsController.list`、`Home.vue`：实时DB精确标题/课程优先，受控字面/全文与AI候选同一排名查询；在售/类别/价格实时条件、分页去重和过期请求取消；AI仅补充。 | 真实MySQL `TradeIntegrationTest` 强制非空过时AI候选覆盖审批/退款/重新上架也仍实时命中；真实Chromium `dispute_real_e2e.py` 在实际审批和模拟退款后第一次响应即精确产品靠前，无睡眠/索引等待。 |
| B08 P2 | Unicode字母+数字符合Java规则却被前端ASCII regex阻断、零POST。 | `sessionPolicy.js`、`PasswordPolicy.java`：Unicode letter/decimal digit，统一12–64 UTF16长度/72 UTF8字节、默认密码和非法代理字符拒绝。 | `session_boundaries_live.py` 实际Unicode注册、登录、自己改密（阿拉伯数字）、强制临时密码/全角数字改密；Java/Node对边界和值测试通过。 |
| B09 P2 | 有效数字但不存在的商品/联系人/API404，仍显示可发送假会话。 | `Messages.vue`：发起前校验真实在线商品/对方/权限，已授权历史与新发起分离；错误/不可联系/历史只读状态，代际隔离防止迟到响应覆盖。 | 真实404/403/403均无composer且不发POST，合法联系实际发送一次200，卖家历史可读；确定性mock覆盖禁用对方历史、旧请求延迟、浏览器前进后退、375px错误。 |
| B10 P3 | 求购导航DIV无role/tabIndex，鼠标专用。 | `SectionTabs.vue`：原生router-link导航、语义、当前路径、可见焦点。 | 真实Tab/Enter在求购mine/square间切换，保留窄屏布局；mock键盘焦点切换。 |
| B11 P2 | 501字符首页AI400后关键词200隐式裁100，页面说无匹配。 | `CatalogSearchQuery.java`、`GoodsController.java`、`AiController.java`、`catalogSearch.js`、`Home.vue`：统一500 Unicode code point且NUL无效；前端显式提示不发请求，直调用400；仅真实429/网络/上游5xx才回退，拒绝校验错误冒充空结果。 | 真实Web 501拒绝且零搜索HTTP，两个真实API均400；精确500接受；mock真实HTTP400不回退、迟到结果不覆盖、分页去重。 |
| B12 P2 | 访客问“我的微信零钱”触发Java个人分支，只提示登录，漏掉模拟能力声明。 | `AiController.java directAnswer`：直接个人不可用回复统一附公共模拟资金边界，流式delta与done一致，来源/个人数据仍空或受授权；不重复Python关键词分歧。 | 实际访客金融能力咨询明确不支持真实转账；真实公共金融/个人查询、流式来源隐私回归通过。 |
| B13 P2 | 客服前端1000、后端500；真实501+Accept SSE返回500空body，异常处理器协商失败。 | `chatInput.js`、`ChatPanel.vue`、`AiController.aiFailure`、`ApiExceptionAdvice.java`：统一Unicode CP长度，完整历史安全截断到500 CP保留完整对话对；错误响应明确JSON内容型态。 | 真实500 CP可请求，501前端禁发，真实SSE Accept超界结构化HTTP400非500；明确注入长已完成历史后下轮真实请求正常，原正常SSE仍通过。 |
| B14 P2 | 点击停止后已接收done的文本效果仍播放405字与4引用，网络停止未终止呈现。 | `ChatPanel.vue stopStreaming`：统一流终态和播放取消，清队列、停止当前呈现、无成功引用，允许下一轮；仍区分实际断流。 | 真实流done已被处理且播放中，点击停止立即冻结、无完成引用，下一轮真实请求正常；确定性注入挂起传输取消和不同网络/呈现时序。 |
| B15 P2 | 实际会话“15点见面”被摘要成15元。价格regex无金额语义边界。 | `ai-service/app/assist.py`：锚定金额单位/价目上下文、时间排除，同时保留合理报价、合法金额校验。 | 真实Messages摘要不再将15点作为15元，保留会面时间/地点；Python正负金额回归。 |
| B16 P3 | 仅PNG魔数截断图在未配置模型时返回200未配置，没有先严格校验。 | `ai-service/app/routers/vision.py`：无论能力配置，验证数据/解码在availability分支前；Java仍守大小、MIME和格式。 | 实际Publish/vision截断PNG400；有效图片真实无key fallback并保留手动草稿。不声称真实付费视觉模型已测。 |
| B17 P3 | 0元赠送真实UI/API输出0元太贵、砍价话术。 | `ai-service/app/assist.py negotiate_scripts`：明确免费赠送语义，确认领取/成色/时间话术，正价仍按正常议价。 | 真实Messages赠送商品界面/API不出现压价或预算话术，正常价格模板回归。 |
| K01 原阻塞 | 原匿名合成问题未生成可补录记录；干净库同题曾正确拒答，复现相关第二问却低主题覆盖误命中R009。根因：TF-IDF相对置信度被单个弱相关候选抬高；另有测试/文案把隐私保护主题桶错当原始用户问题。 | `ai-service/app/retrieval.py lexical_support`：主题覆盖约束相对置信度，真实相关短问、返问和金融规则保留；`KbConsole.vue` 明确匿名主题语义；未改为保存原始查询。 | 第二问旧R009置信0.5432→拒答/no-sources，真实发布/退款/面交/校园卡正题仍命中；原合成问题真实拒答、管理统计refused递增并出现匿名其他问题主题，UI补录真实预填主题/空正文，原始问题未持久化。即原阻塞真实闭环已验证。 |

## 集成质量与复现范围

- 合并五个独立修复分支，保留每项源码及回归历史；完整本地 Java **90/90**（0跳过，真实MySQL8.0.32 + TLS，V1–V7及认证/交易/隐私/历史数据）；Python **146/146**（TF-IDF/提取式、外部生成和视觉密钥明确禁用）；Node **58/58**，合计 **294/294**，ESLint、Vite production build通过。
- 真实 Chromium + 同源真实 API/Java/MySQL/FastAPI 场景分组 **61/61**：客户新6+旧6、交易/纠纷17、管理/身份/KB10、会话新7+原会话恢复2、AI新8+旧5；每个实际栈独立DB和AI知识/索引，不能跨业务污染。部分场景明确注入网络断开、429、SSE时序来验证真实UI恢复；剩余交易/查询/审核等给真实服务执行。分组包含原14项修复不回归，不能等同于任意输入穷举，更不能声称本轮重跑原706行。
- 独立协议安全与真实限流复测 **53/53**：真实Cookie、CSRF/CORS、普通/管理员权限、公开资料最小化、伪造/重复Cookie/Header凭据、撤销后重放、真实注册第11次429、登录第31次429、单账号与改密第6次429、Retry-After、假转发IP不绕过。测试用Vite进程曾中途停止，复验保留真实后端状态/限额并只重启隔离Web入口完成剩余4项（不重置后端，不复用生产）。真实跨源浏览器POST被浏览器阻止；没有把测试进程连接重置算成产品HTTP失败。合计61个真实业务场景与53个实际协议场景；不与HTTP请求数、单元测试混加。
- 六套生产bundle + 明确mock/故障合约脚本通过：`browser_smoke.py`、`session_recovery_browser.py`、`customer_ui.py`、`customer_upload_ui.py`、`message_navigation_browser.py`、`catalog_search_ui.py`。Vue过渡临时隐藏标签、重复帮助/Toast文案、SSE客户端主动取消后的Playwright等待均通过修正测试定位/等待复验，不隐去实际业务失败。
- CI 保留之前的后端/AI/前端/API/混合负载/实际HTTPS持久化检查；增加目标真实Web脚本及独立新Compose测试库，避免注册额度受前轮测试污染，不降低真实限制。最终远程CI结果应以提交对应的实际Actions运行记录为准。

### 复现实测（仅明确可丢弃的回环测试库）

构建前端、启动真实 Java、MySQL、FastAPI 和合成管理员。环境变量见 `frontend/tests/README.md` 和各脚本头。禁止使用生产库或真实用户资料；合成账户、图片、订单和审计记录保留于隔离测试环境，不进行实际支付/退款。

- `python frontend/tests/customer_upload_live.py`、`python frontend/tests/customer_live.py`
- `python frontend/tests/dispute_real_e2e.py`
- `python frontend/tests/browser_identity_live.py --isolated-test --include-miss-draft`
- `python frontend/tests/session_boundaries_live.py`、`python frontend/tests/session_recovery_browser.py --base-url http://127.0.0.1:8091 --disposable`
- `python frontend/tests/live_ai_boundaries_fixed.py`、`python frontend/tests/live_ai_web.py http://127.0.0.1:8091`

不可声称真实支付/学校权威核验/实际外部LLM与视觉供应商、多实例生产容量、长期运行、所有输入排列已穷举。Web基础响应式保留；本次不做原生移动端。旧非法证据记录仅安全隐藏展示，不作未经授权的历史删除/重写。匿名知识盲区只保留主题聚合，不以补录功能之名泄漏原始用户问题。
