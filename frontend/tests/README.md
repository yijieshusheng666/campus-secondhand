# 前端自动化检查

- 在 frontend/ 执行 npm ci、npm test、npm run lint、npm run build。Node 内置测试覆盖会话失效/账号切换竞态、安全路由和重定向、密码策略、模拟资金显示、CSRF 与错误口径、增量 SSE 帧和异常/截断识别、身份状态一致性、管理员列表字段白名单和脱敏、单人资料类型校验、撤回状态和编号资料最小披露。
- 可选浏览器回归：安装 Python Playwright 后执行 python tests/browser_smoke.py（先构建 dist）。默认使用本机 Google Chrome 无头模式；如使用 Playwright 自带 Chromium，执行 python -m playwright install chromium，再将环境变量 PLAYWRIGHT_BROWSER_CHANNEL 设为空字符串并运行脚本。
- 浏览器脚本仅启动临时 127.0.0.1 mock API 与静态 Web 文件，使用独立 Chrome 上下文和虚构账户数据。检查受保护页面的登录跳转、HttpOnly Strict Cookie、前端无持久化 token、普通角色 403、404、跨标签退出、强制改密、实际 SSE 正常/截断、个人对话不进入后续历史、人工身份核验的撤回与重提（取消不发请求、撤回不删账号）、手机宽度操作按钮、管理端列表无明文身份资料、显式单独读取待审资料、审核记录留存/已清除状态、关闭弹窗立即清除资料、拒绝自由文本或原始证件形状的证据以及真实编号人工审核流程。
- mock 只能验证前端交互与 API 契约，不能证明实际 Java/MySQL 身份认证、加密、并发事务或真实生产部署；这些需要后端/部署测试。

- 客户端专项浏览器回归：构建 dist 后运行 python tests/customer_ui.py（复用上述 Chromium 环境，以独立临时 mock API 和合成图片验证）。覆盖键盘分类/商品详情、全图浏览与重复裂图/无图占位、登录后恢复指定商品购买/联系但不自动创建订单、明确模拟付款/创建待付款订单、0 元预算与不限、中文确认与取消，以及批量图片选择、类型/数量校验与六图 multipart 提交、375px 基础布局。真实订单、人工审核、持久化图片仍需部署实际后端后复测。
