# 与 hm-dianping 全链路联调记录

> 联调对象：hm-dianping（hmdp-shop:8081、hmdp-seckill:8082，均注册在 Nacos group=HMDP）
> 链路形态：客户端 → gateway-core:8080 →（Nacos 实例选择）→ 具体服务

## 1. 路由配置（由 Admin 发布，非手写 Redis）

| 路由 ID | 匹配路径 | 服务发现绑定 | 认证模式 |
| --- | --- | --- | --- |
| `shop` | `/shop/**` | hmdp-shop | PASS_THROUGH |
| `shop-type` | `/shop-type/**` | hmdp-shop | PASS_THROUGH |
| `user` | `/user/**` | hmdp-shop | PASS_THROUGH |
| `blog` | `/blog/**` | hmdp-shop | PASS_THROUGH |
| `follow` | `/follow/**` | hmdp-shop | PASS_THROUGH |
| `voucher` | `/voucher/**` | hmdp-seckill | PASS_THROUGH |
| `voucher-order` | `/voucher-order/**` | hmdp-seckill | PASS_THROUGH |

实例来源为 Nacos 快照（`DiscoveryManager` 每 5s 轮询），Admin 侧通过
`GET /api/admin/discovery/services` 可见同样的服务与实例列表。

## 2. 验证过的请求

| 场景 | 请求（全经网关 8080） | 结果 |
| --- | --- | --- |
| 店铺详情 | `GET /shop/1` | 200，返回店铺 JSON |
| 商铺类型 | `GET /shop-type/list` | 200 |
| 发送验证码 | `POST /user/code?phone=13788887777` | 200 `{"success":true}` |
| 登录 | `POST /user/login {phone,code}` | 200，返回 opaque token（`uuid:userId`，41 字符） |
| 查询本人信息 | `GET /user/me` + `authorization: <token>` | 200，返回用户信息（token 原样透传到后端校验） |
| 未登录访问 | `GET /user/me`（无 token） | 401（与直连后端完全一致，空 body） |
| 优惠券列表 | `GET /voucher/list/1` | 200 |
| 秒杀下单 | `POST /voucher-order/seckill/10` + token | 200 `{"success":true,"data":"1018:10"}` |
| 订单状态 | `GET /voucher-order/status/{ticketId}` | 401（无有效用户时，符合后端预期） |
| 关注列表 | `GET /follow/or/not/2` + token | 200 |

> hm-dianping 使用 **opaque token**（`authorization` 裸头 + Redis `login:token:{token}` 会话），
> 网关 PASS_THROUGH 模式只做格式识别后原样透传，由后端完成校验，未出现 401 误判。

## 3. 联调中发现并修复的问题

1. **查询参数被重复拼接**（严重）：
   `ProxyService.buildTargetUrl` 已把 query 拼进 URL，`HttpClient` 又用 `addQueryParam` 追加一次，
   导致上游收到 `?phone=13788887777&a=1&phone=13788887777`，
   表现为 `POST /user/code?phone=...` 返回「手机号格式错误」。
   修复：URL 只拼路径，查询参数统一由 AHC `addQueryParam` 追加，且把追加动作前移到流式分支之前，
   避免 SSE 请求丢失 query。
2. **响应帧格式非法**：上游 `Transfer-Encoding: chunked` 与网关生成的 `Content-Length` 并存，
   严格客户端（aiohttp/Go）直接报错；已通过过滤逐跳头修复（详见 docs/benchmark.md）。

## 4. 复现命令

```bash
# 直连对照
curl -s http://127.0.0.1:8081/shop/1
# 经网关
curl -s http://127.0.0.1:8080/shop/1

# 登录（验证码从后端 Redis 取，dev 环境不真发短信）
curl -s -X POST "http://127.0.0.1:8080/user/code?phone=13788887777"
CODE=$(python3 -c "…redis GET login:code:13788887777…")
TOKEN=$(curl -s -X POST http://127.0.0.1:8080/user/login \
  -H 'Content-Type: application/json' -d "{\"phone\":\"13788887777\",\"code\":\"$CODE\"}" \
  | python3 -c "import json,sys;print(json.load(sys.stdin)['data'])")
curl -s http://127.0.0.1:8080/user/me -H "authorization: $TOKEN"
curl -s -X POST http://127.0.0.1:8080/voucher-order/seckill/10 -H "authorization: $TOKEN"
```
