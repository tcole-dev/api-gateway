# OpenTelemetry 链路追踪接入

网关的链路追踪采用 **OpenTelemetry Java Agent（零代码侵入）+ OTel API 轻量埋点** 的组合方案，
与 `hm-dianping` 的 `deploy/otel` 方式保持一致，链路可以端到端串联：
**客户端 → 网关 → 后端服务 → Redis/MySQL**。

## 1. 设计取舍

| 方案 | 说明 | 本项目选择 |
| --- | --- | --- |
| 纯 javaagent | 零代码，但网关自研 Netty 服务端只产出无路由信息的 span | 作为底座 |
| 纯 SDK 埋点 | 需引入 SDK、Exporter、依赖较重 | 不用 |
| **API 埋点 + agent 提供 SDK** | 代码只依赖 `opentelemetry-api`（几十 KB），未挂 agent 时为 no-op；挂 agent 后自动上报 | ✅ 采用 |

实现见 `gateway-core/src/main/java/org/gateway/core/tracing/Tracing.java`：

- `startServerSpan()`：从请求头提取 W3C `traceparent`，创建 `SERVER` 类型 span，
  打上 `http.request.method` / `url.path` / `network.peer.address` 属性；
- 请求结束时补 `gateway.route`（命中的路由 ID）与 `http.response.status_code`；
- `Tracing.makeCurrent()` 保证同步转发路径上 OpenTelemetry 对下游 HTTP 客户端的埋点
  以网关 span 为父级，从而串联后端链路；
- 未挂载 agent 时 `GlobalOpenTelemetry` 是 no-op 实现，埋点开销趋近于零，不影响吞吐。

> 由于网关自研 Netty 服务端的 `netty-4.1` 自动埋点会产生一个重复且无路由信息的服务端 span，
> 运行配置中通过 `OTEL_INSTRUMENTATION_NETTY_ENABLED=false` 关闭该模块，
> 只保留网关自建 span（同时过滤掉了 Redisson 的 Redis 命令噪音 span）。

## 2. 启动方式

### 2.1 本地启动（联调脚本）

```bash
export OTEL_SERVICE_NAME=gatewave-core
export OTEL_EXPORTER_OTLP_ENDPOINT=http://127.0.0.1:4317
export OTEL_EXPORTER_OTLP_PROTOCOL=grpc
export OTEL_TRACES_EXPORTER=otlp
export OTEL_METRICS_EXPORTER=none
export OTEL_LOGS_EXPORTER=none
export OTEL_INSTRUMENTATION_NETTY_ENABLED=false

java -javaagent:deploy/otel/opentelemetry-javaagent.jar \
     -DREDIS_ADDRESS=127.0.0.1 \
     -cp "gateway-core/target/classes:gateway-common/target/classes:<deps>" \
     org.gateway.core.server.GatewayServer
```

### 2.2 Docker Compose

`docker-compose.yml` 中 `gateway-core` 已预留参数，默认关闭：

```bash
# 1) 放入 agent
mkdir -p otel && cp <path>/opentelemetry-javaagent.jar otel/

# 2) 启用
OTEL_AGENT_OPTS=-javaagent:/otel/opentelemetry-javaagent.jar \
OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4317 \
docker compose up -d gateway-core
```

## 3. 验证

```bash
# 发起一次经过网关的请求
curl -s http://127.0.0.1:8080/shop/1 > /dev/null

# 查询链路（Jaeger UI: http://127.0.0.1:16686）
curl -s "http://127.0.0.1:16686/api/traces?service=gatewave-core&limit=5"
```

预期链路结构（实测）：

```
HTTP GET                      gatewave-core  server  gateway.route=shop
└── GET                       gatewave-core  client  async-http-client  (上游请求)
    └── GET /shop/{id}        hmdp-shop      server  tomcat
        ├── SELECT hmdp_shop.tb_shop  hmdp-shop client mysql
        └── EVALSHA / GET             hmdp-shop client redis
```

## 4. 关键环境变量

| 变量 | 说明 | 默认 |
| --- | --- | --- |
| `OTEL_SERVICE_NAME` | 服务名（Jaeger 中按此筛选） | `gatewave-core` |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | Collector 地址 | `http://127.0.0.1:4317` |
| `OTEL_EXPORTER_OTLP_PROTOCOL` | `grpc` / `http/protobuf` | `grpc` |
| `OTEL_TRACES_EXPORTER` | `otlp` / `none` | `otlp` |
| `OTEL_INSTRUMENTATION_NETTY_ENABLED` | 关闭重复的 Netty 服务端/Redis span | `false`（本项目推荐） |
| `OTEL_TRACES_SAMPLER` | 采样策略，生产建议 `parentbased_traceidratio` + `OTEL_TRACES_SAMPLER_ARG=0.1` | `parentbased_always_on` |

## 5. 与 hm-dianping 的差异

- 后端服务（Spring Boot）直接用 agent 自动埋点即可（Servlet/MyBatis/Redis 全自动）；
- 网关是自研 Netty 框架，服务端 entrypoint 由 `Tracing` 手工创建，因此需要 `opentelemetry-api` 编译依赖；
- 网关不做指标导出（`OTEL_METRICS_EXPORTER=none`），运行时指标仍由内置 `MetricCollector` 写入 Redis，
  再由 Admin 的 `/api/admin/metrics` 暴露给前端仪表盘。
