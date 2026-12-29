# Idea Refinement Engine

JDK 25、Maven 3.9+、Vert.x 5.1.10。单进程运行四种角色，使用本地文件保存不可变会话快照。测试无需外部模型或密钥。

## 构建和启动

本机直接执行 `./start.sh`，脚本会读取项目根目录 `.env` 中的 `LLM_BASE_URL`、`LLM_MODEL`、`LLM_API_KEY` 并启动服务。`.env` 使用可信的 shell 赋值语法，权限设为 `600`，请勿提交或分享。直接运行 Maven 或 Java 时需要自行导出环境变量。

```sh
# 本机默认 Maven 使用 JDK 21，按实际安装路径切换
export JAVA_HOME="$HOME/bin/jdk-25.0.2+10/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
mvn -v
mvn test

# 通过环境或密钥管理器设置 LLM_API_KEY
export LLM_BASE_URL='https://api.openai.com/v1'
export LLM_MODEL='gpt-4o-mini'
mvn compile exec:java
```

独立 JVM 启动方式（macOS/Linux，Ctrl+C 触发停机钩子）：

```sh
mvn compile dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/cp.txt
java -cp "target/classes:$(cat target/cp.txt)" com.refiner.Main
```

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `PORT` | `8080` | HTTP 端口 |
| `DATA_DIR` | `data` | 快照目录，需支持同目录原子移动 |
| `LLM_BASE_URL` | `https://api.openai.com/v1` | 自动追加 `/chat/completions` |
| `LLM_API_KEY` | 空 | 非空时发送 Bearer 凭据 |
| `LLM_MODEL` | `gpt-4o-mini` | 模型名 |
| `LLM_STREAM` | `false` | 设为 `true` 请求 OpenAI 流式响应及用量统计，适用于长响应易触发网关超时的服务 |
| `LLM_TIMEOUT_MS` | `60000` | 单次请求超时（毫秒） |
| `REFINER_AUTH_TOKEN` | 空 | 访问口令；非空时开启单口令鉴权，留空则鉴权关闭并在启动时打印 WARN |
| `REFINER_AUTH_COOKIE_TTL_SECONDS` | `604800` | 登录 Cookie 有效期（秒），默认 7 天 |

可将 `LLM_` 替换为 `PROPOSER_`、`CRITIC_`、`EXPANDER_`、`SYNTHESIZER_`，例如 `CRITIC_MODEL` 和 `SYNTHESIZER_TIMEOUT_MS`。若为角色指定独立 `BASE_URL`，请同时设置该角色的 `API_KEY`；不会向新地址转发全局密钥。服务应返回 `choices[0].message.content` 字符串，以及 `usage.prompt_tokens` 和 `usage.completion_tokens`。未报告用量按 0 计，会影响预算判断。

## Web 控制台

启动后打开 [http://localhost:8080](http://localhost:8080)（若修改了 PORT，请替换端口）。网页由 Vert.x 直接提供，所有样式、脚本与图标均在本地，无需前端构建或 CDN。完全离线打磨时，还需将模型地址指向本地运行的 OpenAI 兼容服务。

1. 在左栏输入想法和约束（每行一条），按需展开高级参数，点击「开始打磨」或按 Ctrl+Enter / ⌘+Enter。
2. 在看板查看阶段、轮次、累计 Token 和评审裁决。切换提案版本可查看并复制对应的 Markdown。展开「驳回记录」查看过往拒绝原因。
3. 出现人工拍板提示时，填写新增约束后继续，或直接定稿。历史会话可随时切换，进行中的会话自动订阅 SSE。

`GET /api/v1/sessions` 返回摘要数组，按快照文件修改时间  `updatedAt`（Unix 毫秒）倒序排列。每项含 id、title（未生成提案时取想法前 40 个字符）、status、round、totalTokens 和 terminationReason。列表按需读取本地快照，损坏文件将记录警告并跳过。

## 单口令鉴权

设置非空 `REFINER_AUTH_TOKEN` 即自动开启保护。API、SSE 与 Web 控制台共用同一个口令，无须额外依赖或签名服务：

- 公开访问：首页与静态资源、`GET /api/v1/auth/status`、`POST /api/v1/auth/login`、`POST /api/v1/auth/logout`。
- 受保护访问：`/api/v1/sessions` 及其全部子路径（包括快照、`/resume` 与 SSE `/events`）。
- API 可发送 `Authorization: Bearer <token>`；Web 控制台在登录后使用 `HttpOnly` 的无状态 HMAC Cookie `refiner_auth`。
- 未携带或携带无效凭据返回 `401`，响应体为 `{"error":"UNAUTHORIZED","message":"Authentication required"}`。
- 未设置或留空 `REFINER_AUTH_TOKEN` 时鉴权关闭，所有请求自动放行。

```sh
export REFINER_AUTH_TOKEN='请替换为强口令'
# 可选：Cookie 有效期，默认 604800 秒
export REFINER_AUTH_COOKIE_TTL_SECONDS=604800
```

带鉴权的 API 与 SSE 示例：

```sh
base=http://127.0.0.1:8080/api/v1/sessions
# 方式一：直接携带 Bearer 口令
curl -fsS "$base" -H "Authorization: Bearer $REFINER_AUTH_TOKEN"
curl -N "$base/$id/events" -H "Authorization: Bearer $REFINER_AUTH_TOKEN"

# 方式二：登录获取 Cookie（保存到 cookie.jar）后访问
curl -fsS -c cookie.jar http://127.0.0.1:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' -d "{\"token\":\"$REFINER_AUTH_TOKEN\"}"
curl -fsS -b cookie.jar "$base"
curl -N -b cookie.jar "$base/$id/events"

# 查看鉴权状态与退出
curl -fsS http://127.0.0.1:8080/api/v1/auth/status
curl -fsS -b cookie.jar -X POST http://127.0.0.1:8080/api/v1/auth/logout -o /dev/null -w '%{http_code}\n'
```

## curl 操作

在另一终端执行。示例用 `jq` 提取会话 ID，也可手动复制响应中的 `sessionId`。若已设置 `REFINER_AUTH_TOKEN`，请为以下请求增加 `-H "Authorization: Bearer $REFINER_AUTH_TOKEN"` 或登录后附带 Cookie。

```sh
base=http://127.0.0.1:8080/api/v1/sessions
created=$(curl -fsS "$base" -H 'Content-Type: application/json' -d '{
  "rawIdea":"帮社区小店减少临期食品浪费",
  "humanConstraints":["试点限两家门店","不采集顾客手机号"],
  "config":{"maxRounds":3,"maxTotalTokens":40000,"minDiffRatio":0.08,"oscillationSimilarityThreshold":0.92}
}')
echo "$created"  # 202: {"sessionId":"...","status":"INIT"}
id=$(echo "$created" | jq -r .sessionId)
curl -N "$base/$id/events"
# 挂起时 SSE 保持连接，可按 Ctrl+C 结束观察，会话仍保留
curl -fsS "$base/$id" | jq .
```

`rawIdea` 必须为非空字符串；约束为非空字符串组成的数组。`config` 允许部分覆盖，默认值如上；轮数 1–3，预算正整数，两个比率在 [0,1]。请求体上限 64 KiB。非法输入返回 400，找不到会话返回 404。

仅 `AWAITING_HUMAN` 可恢复，以下两个操作任选其一。写入成功返回 202，状态冲突返回 409。并发提交同一个待决会话时只有一个请求能取得本次处理权。

```sh
# 增加约束，从下一轮评审继续，沿用原预算
curl -i "$base/$id/resume" -H 'Content-Type: application/json' \
  -d '{"newConstraints":["预算上限一万元，优先减少损耗"],"finalizeNow":false}'
# 或立即锁定当前提案，无额外模型调用
curl -i "$base/$id/resume" -H 'Content-Type: application/json' \
  -d '{"newConstraints":["按当前版本实施"],"finalizeNow":true}'
```

SSE 先发送当前状态，随后转发 `refiner.events.<sessionId>` 实时事件。每 15 秒发送 `: ping`，连接关闭后注销消费者和计时器。终态事件后结束流。无历史事件回放；重连时用快照核对最新状态。慢客户端写队列满时断开。

```text
event: STAGE_CHANGED
data: {"type":"STAGE_CHANGED","sessionId":"...","status":"DRAFTING","round":0,"payload":null}

```

`STAGE_CHANGED` 携带当前提案，`REVIEWS_READY` 携带评审数组，`ROUND_SYNTHESIZED` 携带轮次归档，`HUMAN_INPUT_REQUIRED` 携带待决项，`SESSION_FINALIZED` 携带定稿，`SESSION_FAILED` 携带原因。详细终止原因见 GET 快照的 `terminationReason`。

## 执行与数据语义

- `Main` 依次部署虚拟线程 `RefinementVerticle` 和事件循环 `HttpApiVerticle`。前者处理 EventBus 命令，后者异步处理 REST/SSE。`FileSessionStore` 用 Vert.x FileSystem 写临时文件并原子替换 `<id>.json`。
- `RefinementEngine` 驱动 `INIT → DRAFTING → CRITIQUING → SYNTHESIZING → GATE_CHECK`。每轮 `Future.all` 并发评审，两方只读取当前提案、约束和拒绝账本。合成仅接收当前提案、约束和本轮评审。`history` 留在本地。轮次归档的 `proposalSnapshot` 是该轮输入 vN，最新输出 v(N+1) 在 `currentProposal`。拒绝账本追加，`deferredItems` 保留当前待决项；旧裁决可从归档查询。
- 请求会携带 `CommandCode-Session-Id` 头（值为当前会话 id），以兼容要求稳定会话标识的模型服务商；同一会话的起草、评审、合成与重试复用同一值，不同会话互不混用。
- `AgentClient` 对内容解析或业务校验失败附带错误重试至多两次，累计各次已报告用量。HTTP 502、503、504 分别在 1 秒、2 秒后最多重试两次；其他 HTTP 错误保留状态码并直接走失败处理。评审角色失败降级为空数组，提案或合成失败落盘为 `ABORTED`。四份角色指令位于 `src/main/resources/prompts/`。
- `StructuralDiffCalculator` 忽略版本号。英文按小写单词、连续汉字按相邻二元组（单字保留）切分，各字段取集合 Jaccard 距离。标题、一句话、目标场景、假设、设计、边界、风险的权重分别为 5%、10%、15%、15%、30%、10%、15%。

`GateEvaluator` 逐项判断，首次命中即返回：

1. 轮数或累计用量达到上限，定稿。预算在整轮合成后检查，最后一轮可能超额。
2. 连续两轮同字段 DEFER，或出现高优先级取舍，挂起。当前将高优先级取舍定义为 DEFER 的 P0 或 DEFER 的 P1 `ALTERNATIVE_PATH`，普通 P1 延期待两轮再升级。
3. 本轮无 P0 且 ACCEPT 的 P1 少于两条，定稿。
4. 本轮距离严格小于 `minDiffRatio`，定稿。
5. 从第二轮起，当前输出与上一轮输入的相似度 `1 - diff` 达到震荡阈值，定稿。否则进入下一轮。

## 验证与运行边界

`EngineTest` 使用 VertxExtension、MockAgentTransport、临时文件、随机端口及真实 HTTP/SSE，覆盖多轮收敛、墓碑、低改动、震荡、预算、人工恢复与并发冲突、纠错降级、接口、直接定稿和关键角色失败。`TransportTest` 用本地 HTTP 服务验证实际 WebClient 请求和纠错过程。

适用于单实例。重启后可读取快照并恢复待人工会话；没有启动时自动重跑中断轮次的机制。快照含原始想法及评审明文，请限制数据目录权限。HTTP 已内置单口令鉴权，但未内置 TLS；对公网部署请在前置代理上启用 HTTPS，并设置非空 `REFINER_AUTH_TOKEN`（HTTPS 请求下登录 Cookie 会自动附加 `Secure`）。
