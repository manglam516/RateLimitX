-- One token = 1,000,000 units. TIME gives microseconds. Keep BIGINT versions as decimal strings.
local key = KEYS[1]
local unit = 1000000
local rate, capacity = tonumber(ARGV[1]), tonumber(ARGV[2])
local plan, assignment, revision = ARGV[3], ARGV[4], ARGV[5]
local function integer(s, low, high)
    assert(s and s:match('^%d+$'), 'invalid integer')
    local n = tonumber(s)
    assert(n and n >= low and n <= high and n == math.floor(n), 'invalid bucket')
    return n
end
local function bigint(s)
    assert(s and s:match('^%d+$') and (#s == 1 or s:sub(1,1) ~= '0')
           and (#s < 19 or (#s == 19 and s <= '9223372036854775807')), 'invalid bigint')
end
local function older(a, b)
    return #a < #b or (#a == #b and a < b)
end
local time = redis.call('TIME')
local now = tonumber(time[1]) * unit + tonumber(time[2])
local stamp, balance = now, capacity * unit
if redis.call('EXISTS', key) == 1 then
    local v = redis.call('HMGET', key, 'tokens', 'last_refill_ms', 'sub_ms', 'rate',
                         'capacity', 'plan', 'assignment_revision', 'policy_revision')
    -- Validate even when a newer assignment makes version comparison unnecessary.
    bigint(v[6])
    assert(v[6] ~= '0', 'invalid plan')
    bigint(v[7])
    bigint(v[8])
    local oldRate = integer(v[4], 1, unit)
    local oldCap = integer(v[5], 1, unit) * unit
    local previous = integer(v[1], 0, oldCap)
    local last = integer(v[2], 0, 8000000000000) * 1000 + integer(v[3], 0, 999)
    if older(assignment, v[7]) or (assignment == v[7] and
        (plan ~= v[6] or older(revision, v[8]) or
        (revision == v[8] and (rate ~= oldRate or balance ~= oldCap)))) then
        return {-1, 0, 0}
    end
    stamp = math.max(now, last)
    local elapsed = stamp - last
    -- Only multiply if the result fits inside the old capacity.
    if elapsed < math.ceil((oldCap - previous) / oldRate) then
        balance = math.min(balance, previous + elapsed * oldRate)
    end
end
local allowed, retry = 0, 0
if balance >= unit then
    allowed, balance = 1, balance - unit
else
    retry = math.ceil((stamp - now + math.ceil((unit - balance) / rate)) / unit)
end
local millis = math.floor(stamp / 1000)
local function decimal(n) return string.format('%.0f', n) end
redis.call('HSET', key, 'tokens', decimal(balance), 'last_refill_ms', decimal(millis),
           'sub_ms', stamp % 1000, 'rate', rate, 'capacity', capacity, 'plan', plan,
           'assignment_revision', assignment, 'policy_revision', revision)
-- Full refill horizon from the high-water mark, rounded outwards to milliseconds.
redis.call('PEXPIREAT', key, decimal(millis + 1 + math.ceil(capacity * 1000 / rate)))
return {allowed, math.floor(balance / unit), retry}
