# 前端自动化检查

- 在 frontend/ 执行 npm ci、npm test、npm run lint、npm run build。Node 内置测试覆盖会话失效/账号切换竞态、安全路由和重定向、密码策略、模拟资金显示、CSRF 与错误口径、增量 SSE 帧和异常/截断识别、身份状态一致性、管理员列表字段白名单和脱敏、单人资料类型校验、撤回状态和编号资料最小披露。
- 可选浏览器回归：安装 Python Playwright 后执行 python tests/browser_smoke.py（先构建 dist）。默认使用本机 Google Chrome 无头模式；如使用 Playwright 自带 Chromium，执行 python -m playwright install chromium，再将环境变量 PLAYWRIGHT_BROWSER_CHANNEL 设为空字符串并运行脚本。
- 浏览器脚本仅启动临时 127.0.0.1 mock API 与静态 Web 文件，使用独立 Chrome 上下文和虚构账户数据。检查受保护页面的登录跳转、HttpOnly Strict Cookie、前端无持久化 token、普通角色 403、404、跨标签退出、强制改密、实际 SSE 正常/截断、个人对话不进入后续历史、人工身份核验的撤回与重提（取消不发请求、撤回不删账号）、手机宽度操作按钮、管理端列表无明文身份资料、显式单独读取待审资料、审核记录留存/已清除状态、关闭弹窗立即清除资料、拒绝自由文本或原始证件形状的证据以及真实编号人工审核流程。
- mock 只能验证前端交互与 API 契约，不能证明实际 Java/MySQL 身份认证、加密、并发事务或真实生产部署；这些需要后端/部署测试。

- 客户端专项浏览器回归：构建 dist 后运行 python tests/customer_ui.py（复用上述 Chromium 环境，以独立临时 mock API 和合成图片验证）。覆盖键盘分类/商品详情、全图浏览与重复裂图/无图占位、登录后恢复指定商品购买/联系但不自动创建订单、明确模拟付款/创建待付款订单、0 元预算与不限、中文确认与取消，以及批量图片选择、类型/数量校验与六图 multipart 提交、375px 基础布局。真实订单、人工审核、持久化图片仍需部署实际后端后复测。
- 身份/地址真实栈回归：在独立本机测试实例启动后设置 CAMPUS_E2E_URL（仅回环地址）、CAMPUS_E2E_ADMIN_STUID、CAMPUS_E2E_ADMIN_PASSWORD（仅合成测试管理员），执行 python tests/browser_identity_live.py --isolated-test。脚本实际注册一名随机合成学生，通过 Chromium 完成申请、人工通过/驳回、历史读取、本人撤回与临时地址操作，并验证普通角色无权读取历史。只允许可丢弃的测试库，测试后保留该合成账号及历史审核记录，勿对生产库运行。
- 身份状态读写与撤回回归涵盖待审核、已通过、已驳回三类状态；不因审核完成丢失管理员显式审计入口。地址暂存不写入浏览器持久存储或地址 API，刷新后清除，且验证命令式默认确认按钮为中文。

- 真实隔离栈客户专项（仅可在可丢弃的本地测试数据库运行）：先启动已构建的前端、真实 Java/MySQL/AI 服务和专用测试管理员，显式设置 `CAMPUS_TEST_ISOLATED=1`、`CAMPUS_BASE=http://127.0.0.1:<测试端口>`、`WEB_ADMIN_STUID`、`WEB_ADMIN_PASSWORD`，运行 `python tests/customer_live.py`（需要 Python Playwright 和 Chrome）。可设置 `CAMPUS_TEST_ARTIFACTS` 保存测试结果及截图；默认写入临时目录。该脚本创建随机合成买卖双方账号、真实审核商品、求购和一个未付款订单，不付款或调用付费服务；最后一个 429 场景仅故障注入一条 AI 响应，不实际耗尽共享限额，随后验证真实关键词接口。勿指向真实业务数据库。

- 图片/头像专项：构建后运行 python tests/customer_upload_ui.py（隔离 mock HTTP；字节级真实 PNG 文件，验证服务端策略收紧、9 MiB+1 拒绝、精确 9 MiB 提交、400/413/网络错误各自仅一次提示、原生头像单选键盘操作）。真实 Java/MySQL 回归：显式设置 CAMPUS_TEST_ISOLATED=1 和 CAMPUS_BASE=http://127.0.0.1:<测试端口> 后运行 python tests/customer_upload_live.py；使用随机合成学生账号，真实校验上传策略鉴权、精确5+4 MiB、后端绕过前端+1字节/非法MIME/空文件/7张、真实图片解码400、单次网络故障注入、头像刷新持久化。不得对正式业务数据库执行，默认输出到临时目录（可选 CAMPUS_TEST_ARTIFACTS）。
