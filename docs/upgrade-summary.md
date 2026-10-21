# 本次升级总览

本次升级围绕「注册中心联动 + 认证双模式 + 流式透传 + 可观测性 + 前端重构」五条主线完成，
不改动既有分层（gateway-core / gateway-admin / gateway-common）与 Redis 发布链路。

## 1. 变更清单

| 能力 | 说明 | 关键代码 | 详细文档 |
| --- | --- | --- | --- |
| Nacos 服务发现 | 网关按服务名轮询 Nacos OpenAPI，健康实例热替换进路由；失败保留上次快照，可配静态兜底 | `core/discovery/{NacosDiscoveryClient,DiscoveryManager}`、`RouteManager.rebuild()` | 本文 §2 |
| 兜底路由 | 未命中业务路由时匹配 `nacos.fallbackRoutes`，避免 404 抖动 | `RouteManager.matchRoute()` | 本文 §2 |
| Admin 感知 Nacos | 新增服务发现 API，路由可绑定 `discoveryServiceId`，发布时随路由下发 | `admin/service/NacosClientService`、`controller/DiscoveryController` | 本文 §2 |
| 认证双模式 | `PASS_THROUGH`（默认，验签透传）/ `INLINE`（解析 JWT 注入 `X-User-Id` 等，覆盖伪造头） | `filter/impl/AuthFilter`、`util/JwtUtil` | 本文 §3 |
| SSE / chunked 透传 | `Accept: text/event-stream` 或路由 `streaming=true` 时逐块转发，不缓冲整包 | `client/HttpClient#forwardStreaming`、`handler/NettyHttpServerHandler` | 本文 §4 |
| OpenTelemetry | javaagent 零代码 + API 埋点，全链路贯通到后端与 Redis/MySQL | `core/tracing/Tracing` | [opentelemetry.md](opentelemetry.md) |
| 响应帧修复 | 过滤逐跳头，避免 chunked 与 Content-Length 并存导致非法帧 | `codec/GatewayResponseWriter` | [benchmark.md](benchmark.md) |
| 查询参数修复 | 查询参数统一由 AHC 追加，避免重复拼接 | `proxy/ProxyService`、`client/HttpClient` | [integration.md](integration.md) |
| Admin 前端重写 | Vue3 单页（本地内置运行时），路由/实例/服务发现/用户管理，操作后自动重载 | `admin/src/main/resources/static/*` | 本文 §5 |

## 2. 注册中心联动（Nacos → Admin → Core）

```
Admin 页面（服务发现页）
   └─ GET /api/admin/discovery/services ──► NacosClientService ──► Nacos OpenAPI
        └─ 路由表单选择 discoveryServiceId，随路由写入 MySQL
             └─ 发布：RedisSyncService ─► Redis ROUTE:LIST + ROUTE:UPDATE
                  └─ Core：RouteManager 热更新；DiscoveryManager 每 5s 拉取该服务实例快照
                       └─ 健康实例替换路由实例列表（空则保留静态兜底 / 上次快照）
```

配置（`GatewayConfig.yaml`）：

```yaml
nacos:
  enabled: false                 # 也可用 NACOS_DISCOVERY_ENABLED=true 覆盖
  serverAddr: "${NACOS_ADDR:127.0.0.1:8848}"
  namespace: ""
  group: "HMDP"
  pollIntervalMs: 5000
  defaultScheme: http
  keepStaleSnapshot: true        # 拉取失败时保留上次快照
  fallbackRoutes: []             # 兜底路由（path 通配，最多一条生效）
```

Admin 侧（`application.yml`）同名 `nacos` 配置，供服务发现页展示与绑定下拉使用。

## 3. 认证双模式

| 模式 | 行为 | 适用 |
| --- | --- | --- |
| `PASS_THROUGH`（默认） | 校验令牌合法性后原样透传；非 JWT（如 hm-dianping 的 opaque token）不解析，交给上游校验 | 后端已有鉴权体系 |
| `INLINE` | 解析 JWT 后注入 `X-User-Id` / `X-User-Name` / `X-Auth-Claims`，并覆盖客户端同名头防伪造 | 后端信任网关注入的身份 |

路由表单可直接选择模式；认证路径留空表示不需要认证，`*` 表示全路径。

## 4. 流式透传（SSE / chunked）

触发条件：请求 `Accept` 包含 `text/event-stream`，或路由 `streaming=true`。
实现要点：上游 `setRequestTimeout(0).setReadTimeout(0)`；逐 `BodyPart` 回调写出
`DefaultHttpContent`，`LastHttpContent` 后关闭连接（以 close 划界），并移除空闲/读写超时 handler。

实测：`/echo/sse` 每 100ms 一帧、共 5 帧，客户端总耗时约 5.0s 且逐帧到达，说明未缓冲整包。

## 5. Admin 前端

- Vue 3 单文件渲染（运行时 `vue.global.prod.js` 本地内置，不依赖 CDN，适合离线环境）
- 页面：仪表盘（概览 + 路由维度指标 + 自动刷新）、路由管理（搜索/筛选/增删改/启停/详情/实例）、
  服务发现（Nacos 服务与实例、自动刷新、一键绑定到新路由）、用户管理（增删/改密）
- 所有增删改与启停操作完成后**立即重载当前页数据**，无需手动刷新；
  保存路由/实例后自动触发 `POST /api/admin/routes/publish`
- 服务发现页可把 Nacos 服务直接带入新建路由表单（预填 `routeId` 与 `discoveryServiceId`）

## 6. 验证结论

- 单元测试：63 个用例全部通过
- 与 hm-dianping 全链路：登录、鉴权透传、店铺/优惠券查询、秒杀下单均经网关正常返回（详见 [integration.md](integration.md)）
- 压测：关闭 OTel 与访问日志时网关吞吐约为直连后端的 95%（详见 [benchmark.md](benchmark.md)）
- Admin UI：真实浏览器验证登录、路由增删改与启停、实例增删、服务发现绑定、用户增删，均自动刷新生效
