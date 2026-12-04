# AIC Scala

用 Scala 2.12 + Apache Pekko HTTP 重建的聊天服务，第一版跑通聊天主链路，沿用原项目 `D:\aiagten\new-agten\static\dist` 的 React 构建产物作为界面。

## 特性

- `POST /api/chat`：NDJSON 流式对话，事件格式与 Python 版一致（`start` / `text` / `reasoning` / `tool_call` / `tool_result` / `usage` / `error` / `done`）
- 上游走 OpenAI 兼容接口，配置从 `D:\aicscala\.env`（优先）或 `D:\aiagten\new-agten\.env` 读取
- 本地确定性工具：计算器、日期时间（无需模型 tool_calls 解析）
- 会话 API：`GET/POST /api/conversations`、`GET/PATCH/DELETE /api/conversations/{id}`
- `GET /api/health`：健康检查
- 静态资源直接服务 React 构建产物

## 启动

双击 `start.bat`，或手动执行：

```bat
cd /d D:\aicscala
set JAVA_HOME=C:\Java\jdk11
set PATH=C:\Java\jdk11\bin;%PATH%
java -Xms128m -Xmx768m -Dfile.encoding=UTF-8 -jar D:\aicscala\tools\sbt-launch.jar "compile" "run"
```

服务地址：`http://localhost:8003`

## 配置（三种方式，优先级从高到低）

**方式 1：命令行参数**（临时覆盖最方便）

```bat
start.bat [端口] [模型] [上游地址] [静态目录]
start.bat 8010 TestModel https://api.example.com/v1
```

**方式 2：`.env` 文件**（长期配置，推荐）—— 新建 `D:\aicscala\.env`：

```
DEEPSEEK_API_KEY=你的key
DEEPSEEK_API_BASE=https://api-maas.teleai.com.cn/v1
DEEPSEEK_MODEL=Xing4.1-Preview
DEEPSEEK_CONTEXT_WINDOW=65536
AICSCALA_PORT=8003
AICSCALA_STATIC_DIR=D:/aiagten/new-agten/static/dist
```

不建也能跑：会自动读原 Python 项目的 `.env`。

**方式 3：环境变量**（临时覆盖）

```bat
set AICSCALA_PORT=8010
set DEEPSEEK_MODEL=Xing4.1-Preview
```

优先级：命令行参数 > `.env` 文件 > 环境变量 > 代码默认值。

## 前端对接

现有 React 前端用相对路径 `/api/...`，默认指向 8000 端口。要切到 Scala 版 8003：

- 开发模式：把 `vite.config.ts` 的 proxy target 改为 `http://localhost:8003`
- 生产构建：由 Scala 服务直接托管 `static/dist`，访问 `http://localhost:8003` 即可

## 已知限制（第一版）

- 会话存内存，服务重启后清空
- 工具是关键词触发的本地实现，没有模型自主 tool_calls 循环
- 未移植知识库 RAG、混合检索、Agentic、语音、评估等模块
