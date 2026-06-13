-- KEYS[1]  = rate_limiter:{routeId}
-- ARGV[1]  = capacity    (桶容量)
-- ARGV[2]  = rate        (令牌填充速率，个/秒)
-- ARGV[3]  = now_ms      (当前时间戳，毫秒)
-- ARGV[4]  = requested   (本次请求消耗的令牌数，通常=1)
-- 返回：{allowed, remaining_tokens}

local key = KEYS[1]
local capacity = tonumber(ARGV[1])
local rate = tonumber(ARGV[2])
local now = tonumber(ARGV[3])
local requested = tonumber(ARGV[4])

-- 1. 读取当前状态
local tokens = tonumber(redis.call('HGET', key, 'tokens'))
local last_refill = tonumber(redis.call('HGET', key, 'last_refill'))

-- 2. 首次访问，初始化满桶
if tokens == nil then
    tokens = capacity
    last_refill = now
end

-- 3. 计算时间差，补充令牌
local elapsed = (now - last_refill) / 1000.0
local refill = elapsed * rate
tokens = math.min(capacity, tokens + refill)

-- 4. 判断并扣减
local allowed = 0
local new_tokens = tokens
if tokens >= requested then
    allowed = 1
    new_tokens = tokens - requested
end

-- 5. 写回状态
redis.call('HSET', key, 'tokens', new_tokens)
redis.call('HSET', key, 'last_refill', now)

-- 6. 设置过期时间（兜底清理，防止冷路由永驻内存）
local ttl = math.ceil(capacity / rate) * 2
if ttl < 60 then ttl = 60 end
redis.call('EXPIRE', key, ttl)

return { allowed, math.floor(new_tokens) }
