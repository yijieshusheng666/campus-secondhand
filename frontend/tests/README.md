# 前端自动化检查

- 在 frontend/ 执行 npm ci、npm test、npm run lint、npm run build。Node 内置测试覆盖会话失效/账号切换竞态、安全路由和重定向、密码策略、模拟资金显示、CSRF 与错误口径、增量 SSE 帧和异常/截断识别。
- 可选浏览器回归：安装 Python Playwright 后执行 python tests/browser_smoke.py（先构建 dist）。默认使用本机 Google Chrome 无头模式；如使用 Playwright 自带 Chromium，执行 python -m playwright install chromium，再将环境变量 PLAYWRIGHT_BROWSER_CHANNEL 设为空字符串并运行脚本。
- 浏览器脚本仅启动临时 127.0.0.1 mock API 与静态 Web 文件，使用独立 Chrome 上下文和虚构账户数据。检查受保护页面的登录跳转、HttpOnly Strict Cookie、前端无持久化 token、普通角色 403、404、跨标签退出、强制改密、实际 SSE 正常/截断、个人对话不进入后续历史、人工实名管理入口。
- mock 只能验证前端交互与 API 契约，不能证明实际 Java/MySQL 身份认证、加密、并发事务或真实生产部署；这些需要后端/部署测试。
