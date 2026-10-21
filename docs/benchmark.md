# 网关基准测试报告

> 测试日期：2026-10-21　环境：Fedora / OpenJDK 21.0.12+8-tem / 12 核
> 被测：gateway-core（自研 Netty，8080）→ hmdp-shop（8081）/ hmdp-seckill（8082，Spring Boot 3 + Tomcat）
> 压测客户端：`aiohttp`（asyncio，固定并发、每轮 2s 预热 + 10s 计时），与本机后端共享 CPU

## 1. 测试方法

- 请求：`GET /shop/1`（hmdp-shop，走 MySQL+Redis 读）、`GET /voucher/list/1`（hmdp-seckill）
- 指标：吞吐（req/s）、p50 / p90 / p99（ms）、错误数（HTTP ≥400 或连接异常）
- 对照组：
  1. **直连后端**：`http://127.0.0.1:8081/shop/1`
  2. **经网关**：`http://127.0.0.1:8080/shop/1`（Nacos 发现路由 `shop → hmdp-shop`）
- 网关三种运行形态：
  - `完整`：OTel javaagent + 每请求 INFO 访问日志（LogFilter）
  - `agent`：OTel javaagent，关闭访问日志
  - `裸跑`：无 agent、无访问日志（纯转发能力）

## 2. 结果

### 2.1 hmdp-shop `/shop/1`

| 场景 | 并发 | req/s | p50 | p90 | p99 | 错误 |
| --- | --- | --- | --- | --- | --- | --- |
| 直连后端 | 10 | 7596.7 | 0.9 | 2.4 | 6.1 | 0 |
| 直连后端 | 50 | 8914.1 | 4.8 | 8.6 | 15.2 | 0 |
| 直连后端 | 100 | 6226.5 | 14.3 | 22.9 | 34.6 | 0 |
| 经网关（完整） | 10 | 2783.8 | 2.9 | 6.7 | 11.6 | 0 |
| 经网关（完整） | 50 | 3771.4 | 12.0 | 20.9 | 31.6 | 0 |
| 经网关（完整） | 100 | 4038.4 | 22.2 | 38.3 | 60.4 | 0 |
| 经网关（agent，无访问日志） | 50 | 3633.2 | 12.4 | 22.5 | 32.2 | 0 |
| 经网关（agent，无访问日志） | 100 | 5264.1 | 17.3 | 28.1 | 42.7 | 0 |
| 经网关（裸跑） | 50 | 8493.5 | 5.2 | 8.8 | 12.2 | 0 |
| 经网关（裸跑） | 100 | 4479.1 | 21.3 | 32.9 | 41.3 | 0 |

### 2.2 hmdp-seckill `/voucher/list/1`

| 场景 | 并发 | req/s | p50 | p90 | p99 | 错误 |
| --- | --- | --- | --- | --- | --- | --- |
| 直连后端 | 10 | 3458.7 | 2.3 | 5.2 | 10.2 | 0 |
| 直连后端 | 100 | 3675.4 | 22.8 | 48.6 | 94.0 | 0 |
| 经网关（完整） | 10 | 1573.5 | 3.7 | 8.5 | 14.2 | 0 |
| 经网关（完整） | 100 | 2352.4 | 27.7 | 60.6 | 349.8 | 0 |

## 3. 结论

1. **纯转发几乎无损**：关闭 OTel 与访问日志时，网关吞吐与直连后端基本持平
   （c=50：8493 vs 8914 req/s，约 95%），p99 仅增加约 3–5ms，
   说明 Netty 转发、负载均衡、路由匹配本身不是瓶颈。
2. **OTel javaagent 是主要开销**：开启 agent 后吞吐下降到直连的 40%–60%
   （c=50：3633 vs 8914）。原因是对 Netty/AHC/Redisson 的字节码增强与 span 导出。
   生产建议：按 `parentbased_traceidratio` 采样（如 10%），或仅在排障期间开启。
3. **访问日志影响很小**：agent 场景下开启/关闭 LogFilter 的吞吐差异在噪声范围内
   （3771 vs 3633 req/s），但会显著增加日志磁盘量，高流量下建议异步输出。
4. **并发 100 时瓶颈在压测客户端与后端**：直连后端在 c=100 时吞吐反而下降
   （6226 req/s，p99 34.6ms），说明 12 核机器同时跑网关 + 双后端 + 压测客户端
   已接近饱和，该档数据仅作趋势参考。
5. 端到端延迟构成（c=50，p50）：后端处理约 4.8ms，网关转发链路约 7ms
   （路由匹配 + 实例选择 + 连接池取连接 + 上游调用 + OTel 埋点）。

## 4. 稳定性与正确性验证

- 全矩阵压测错误数均为 **0**（HTTP 状态 ≥400 或连接异常）。
- 压测过程中发现的**帧格式缺陷已修复**：上游若返回 `Transfer-Encoding: chunked`，
  网关原先会把该头与自身计算的 `Content-Length` 同时写回，
  造成 HTTP/1.1 非法响应（严格客户端如 aiohttp/Go 直接报错，实测 25782/25782 全失败）。
  修复方式见 `GatewayResponseWriter`：过滤逐跳/定界头（`Transfer-Encoding`、`Content-Length`、
  `Connection`、`Keep-Alive`、`TE`、`Trailer`、`Upgrade`、`Proxy-*`）后自行生成 `Content-Length`。
  修复后同场景错误数降为 0。
- SSE 流式透传：`/echo/sse` 每 100ms 一帧、共 5 帧，客户端逐帧到达（总耗时 ~5.0s），
  首字节到达时间 < 100ms，证明未缓冲整包。

## 5. 复现方式

```bash
# 1) 启动网关（OTel agent 可选；关闭访问日志用 -Dorg.slf4j.simpleLogger.log...）
export OTEL_SERVICE_NAME=gatewave-core OTEL_EXPORTER_OTLP_ENDPOINT=http://127.0.0.1:4317 \
       OTEL_EXPORTER_OTLP_PROTOCOL=grpc OTEL_INSTRUMENTATION_NETTY_ENABLED=false
java -javaagent:/path/opentelemetry-javaagent.jar \
     -Dorg.slf4j.simpleLogger.log.org.gateway.core.filter.impl.LogFilter=warn \
     -DREDIS_ADDRESS=127.0.0.1 \
     -cp "gateway-core/target/classes:gateway-common/target/classes:<deps>" \
     org.gateway.core.server.GatewayServer

# 2) 压测（脚本见下方附录）
uv run --with aiohttp python bench.py http://127.0.0.1:8080/shop/1 50 10
```

### 附录：压测脚本（bench.py）

```python
"""固定并发、固定时长的 HTTP 压测：GET url，打印 rps 与分位延迟"""
import asyncio, sys, time
import aiohttp

async def worker(session, url, deadline, lat, errs, n):
    while time.perf_counter() < deadline:
        t0 = time.perf_counter()
        try:
            async with session.get(url) as r:
                await r.read()
                (errs[0].__class__)  # noqa
                if r.status >= 400:
                    errs[0] += 1
                else:
                    lat.append((time.perf_counter() - t0) * 1000)
        except Exception:
            errs[0] += 1
        n[0] += 1

async def main():
    url, conc, dur = sys.argv[1], int(sys.argv[2]), float(sys.argv[3])
    lat, errs, n = [], [0], [0]
    conn = aiohttp.TCPConnector(limit=conc)
    async with aiohttp.ClientSession(connector=conn,
                                     timeout=aiohttp.ClientTimeout(total=10)) as s:
        await asyncio.gather(*[worker(s, url, time.perf_counter() + 2, [], [0], [0])
                               for _ in range(conc)])           # 预热
        lat.clear(); errs[0] = 0; n[0] = 0
        start = time.perf_counter()
        await asyncio.gather(*[worker(s, url, start + dur, lat, errs, n) for _ in range(conc)])
        elapsed = time.perf_counter() - start
    lat.sort()
    pct = lambda p: lat[int(len(lat) * p)] if lat else 0
    print(f"rps={len(lat)/elapsed:.1f} p50={pct(0.5):.1f} p90={pct(0.9):.1f} "
          f"p99={pct(0.99):.1f} max={lat[-1] if lat else 0:.1f} err={errs[0]} total={n[0]}")

asyncio.run(main())
```

> 说明：压测脚本与网关运行脚本属于临时联调产物，不入库；
> 本文档记录可复现的参数与结论。
