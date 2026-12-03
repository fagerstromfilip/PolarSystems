-- Test harness: runs PolarScript inside a sandbox shaped like the Stormworks addon environment
-- (base lib = ipairs,next,pairs,tonumber,tostring,type; math/table/string; NO pcall) against a
-- simulated world, and fails loudly on any runtime error.
local SCRIPT = arg[1]
local unpack = table.unpack

local clock = 100000
local W = { players = {}, groups = {}, vehicles = {}, objects = {}, nextGid = 1, nextVid = 1 }
local stats = { announce = 0, popup = 0, despawnGroup = 0, notify = 0, httpGet = 0 }
local log = {}
local env

local function M_translation(x, y, z) return { 1,0,0,0, 0,1,0,0, 0,0,1,0, x,y,z,1 } end
local function M_mul(a, b)
    local r = {}
    for c = 0, 3 do for rr = 0, 3 do
        local s = 0
        for k = 0, 3 do s = s + a[k * 4 + rr + 1] * b[c * 4 + k + 1] end
        r[c * 4 + rr + 1] = s
    end end
    return r
end
local function M_rotY(a)
    local c, s = math.cos(a), math.sin(a)
    return { c,0,-s,0, 0,1,0,0, s,0,c,0, 0,0,0,1 }
end
local function M_invert(m) -- rigid-body inverse
    local r = { m[1],m[5],m[9],0, m[2],m[6],m[10],0, m[3],m[7],m[11],0, 0,0,0,1 }
    local x, y, z = m[13], m[14], m[15]
    r[13] = -(r[1]*x + r[5]*y + r[9]*z); r[14] = -(r[2]*x + r[6]*y + r[10]*z); r[15] = -(r[3]*x + r[7]*y + r[11]*z)
    return r
end
local matrix = {
    translation = M_translation, multiply = M_mul, rotationY = M_rotY, invert = M_invert,
    position = function(m) return m[13], m[14], m[15] end,
}

local server = {}
server.getTimeMillisec = function() return clock end
server.announce = function() stats.announce = stats.announce + 1 end
server.notify = function(p, t, m) stats.notify = stats.notify + 1; log[#log + 1] = "NOTIFY " .. tostring(p) .. " " .. tostring(t) .. ": " .. tostring(m) end
server.setPopupScreen = function() stats.popup = stats.popup + 1 end
server.removePopup = function() end
server.getPlayers = function()
    local l = {}
    for id, p in pairs(W.players) do l[#l + 1] = { id = id, name = p.name, admin = p.admin, auth = p.auth, steam_id = p.steam_id } end
    return l
end
server.getPlayerPos = function(peer) local p = W.players[peer]; if not p then return nil, false end return p.pos, true end
server.setPlayerPos = function(peer, m) local p = W.players[peer]; if p then p.pos = m end end
server.getPlayerCharacterID = function(peer) local p = W.players[peer]; if not p then return nil, false end return p.char, true end
server.getObjectData = function(id) return W.objects[id] end
local pendingKills = {}
inHealCmd = false
stats.revives = 0
server.reviveCharacter = function(id)
    local o = W.objects[id]; if not o then return end
    if o.dead or o.incapacitated then
        stats.revives = stats.revives + 1
        if o.deliberate and not inHealCmd then stats.deliberateUndone = (stats.deliberateUndone or 0) + 1 end
    end
    o.deliberate = nil
    o.dead, o.incapacitated, o.hp = false, false, 100
end
server.setCharacterData = function(id, hp, interactable)
    local o = W.objects[id]; if not o then return end
    if not o.dead then o.hp = hp end
    o.interactable = interactable
end
server.killCharacter = function(id)
    pendingKills[#pendingKills + 1] = id
    if W.objects[id] then W.objects[id].deliberate = true end
end
server.despawnObject = function(id) W.objects[id] = nil end
server.addAuth = function() end
server.removeAuth = function() end
server.addAdmin = function() end
server.banPlayer = function(p) log[#log + 1] = "BAN " .. tostring(p) end
server.kickPlayer = function(p) log[#log + 1] = "KICK " .. tostring(p) end
server.setGameSetting = function() end
server.getZones = function()
    local z = {}
    for i = 1, 16 do z[#z + 1] = { name = tostring(i), transform = M_translation(i * 1000, 0, 0) } end
    return z
end
server.getVehicleGroup = function(gid) local g = W.groups[gid]; if not g then return {}, false end return g.vids, true end
server.getVehicleComponents = function(vid)
    local v = W.vehicles[vid]; if not v or not v.loaded then return nil, false end
    return { voxels = v.voxels, mass = v.mass, components = { seats = { { name = "Pilot Seat", seated_id = -1 } } } }, true
end
server.getVehicleData = function(vid) local v = W.vehicles[vid]; if not v then return nil, false end return { authors = v.authors or {} }, true end
server.getVehiclePos = function(vid) local v = W.vehicles[vid]; if not v then return nil, false end return v.pos, true end
server.setVehiclePos = function(vid, m) local v = W.vehicles[vid]; if v then v.pos = m end end
server.setGroupPosSafe = function() end
server.getVehicleSimulating = function(vid) local v = W.vehicles[vid]; if not v then return false, false end return v.sim, true end
server.setVehicleEditable = function() end
server.setVehicleInvulnerable = function() end
server.setVehicleTooltip = function() end
server.resetVehicleState = function() end
server.setVehicleTank = function() end
server.despawnVehicleGroup = function(gid)
    stats.despawnGroup = stats.despawnGroup + 1
    local g = W.groups[gid]; if not g then return end
    W.groups[gid] = nil
    for _, vid in ipairs(g.vids) do W.vehicles[vid] = nil; env.onVehicleDespawn(vid, g.peer) end
end
server.cleanVehicles = function()
    local ids = {}
    for gid in pairs(W.groups) do ids[#ids + 1] = gid end
    for _, gid in ipairs(ids) do server.despawnVehicleGroup(gid, true) end
end
server.addMapObject = function() end
server.removeMapObject = function() end
server.spawnExplosion = function() end
server.dlcWeapons = function() return true end
server.httpGet = function() stats.httpGet = stats.httpGet + 1 end
server.getCharacterItem = function() return 0 end
server.setCharacterItem = function() return true end
server.setSeated = function() end
server.getAddonIndex = function() return 0, true end
server.spawnAddonComponent = function() return nil, false end

env = {
    ipairs = ipairs, next = next, pairs = pairs, tonumber = tonumber, tostring = tostring, type = type,
    math = math, table = table, string = string, server = server, matrix = matrix,
}
local src = assert(io.open(SCRIPT)):read("a")
local chunk = assert(load(src, "=script.lua", "t", env))

local failures = 0
local cpu
local function call(name, ...)
    local fn = env[name]
    if not fn then return end
    local n, args = select("#", ...), { ... }
    local t0 = os.clock()
    local ok, err = xpcall(function() return fn(unpack(args, 1, n)) end, debug.traceback)
    local dt = (os.clock() - t0) * 1000
    if cpu and dt > cpu.max then cpu.max, cpu.maxName = dt, name .. "(" .. tostring(args[1]) .. ")" end
    if cpu then cpu.total, cpu.calls = cpu.total + dt, cpu.calls + 1 end
    if not ok then
        failures = failures + 1
        local t = {}
        for i = 1, n do t[i] = tostring(args[i]) end
        print("RUNTIME ERROR in " .. name .. "(" .. table.concat(t, ", ") .. "):\n" .. err)
    end
    return ok
end
local function check(cond, msg)
    if not cond then failures = failures + 1; print("CHECK FAILED: " .. msg) else print("ok: " .. msg) end
end

local ok, err = xpcall(chunk, debug.traceback)
if not ok then print("LOAD ERROR " .. err); os.exit(1) end

-- world helpers
local function join(peer, steam, name, admin)
    W.players[peer] = { name = name, admin = admin, auth = false, steam_id = steam, pos = M_translation(peer * 10, 0, 0), char = 500 + peer }
    W.objects[500 + peer] = { hp = 100, dead = false, ai = false }
    call("onPlayerJoin", steam, name, peer, admin, false)
end
local function cmd(peer, line)
    local toks = {}
    for t in line:gmatch("%S+") do toks[#toks + 1] = t end
    local p = W.players[peer]
    inHealCmd = line:find("heal") ~= nil
    call("onCustomCommand", line, peer, p and p.admin or false, true, toks[1], toks[2], toks[3], toks[4])
    inHealCmd = false
end
local frameMs, frameFn = 16, nil
cpu = { max = 0, maxName = "", total = 0, calls = 0 }
local function applyKills()
    local k = pendingKills; pendingKills = {}
    for _, id in ipairs(k) do
        local o = W.objects[id]
        if o and not o.dead then
            o.dead, o.hp = true, 0
            for peer, p in pairs(W.players) do
                if p.char == id then call("onPlayerDie", p.steam_id, p.name, peer, p.admin, true) end
            end
        end
    end
end
local function tick(n)
    for _ = 1, n do
        clock = clock + (frameFn and frameFn() or frameMs)
        applyKills()
        call("onTick", 1)
    end
end
-- player presses "respawn": new character object, old body goes away
local nextChar = 900
local function respawn(peer)
    local p = W.players[peer]
    W.objects[p.char] = nil
    nextChar = nextChar + 1
    p.char = nextChar
    W.objects[nextChar] = { hp = 100, dead = false, ai = false, interactable = true }
end
local function spawn(peer, bodies, voxels, opts)
    opts = opts or {}
    local gid = W.nextGid; W.nextGid = gid + 1
    local g = { vids = {}, peer = peer }
    for i = 1, bodies do
        local vid = W.nextVid; W.nextVid = vid + 1
        W.vehicles[vid] = { voxels = voxels, mass = voxels * 2, pos = M_translation(peer * 10 + i, 5, 0),
            sim = opts.sim ~= false, loaded = false, authors = opts.authors }
        g.vids[#g.vids + 1] = vid
    end
    W.groups[gid] = g
    call("onGroupSpawn", gid, peer, 0, 0, 0, 0)
    for _, vid in ipairs(g.vids) do call("onVehicleSpawn", vid, peer, 0, 0, 0, 0, gid) end
    if opts.stallMs then clock = clock + opts.stallMs end
    for _, vid in ipairs(g.vids) do
        if opts.streamTicks then tick(opts.streamTicks) end
        if W.vehicles[vid] then
            W.vehicles[vid].loaded = true
            call("onVehicleLoad", vid)
        end
    end
    return gid
end
local function groupCount() local n = 0; for _ in pairs(W.groups) do n = n + 1 end return n end

-- scenarios
call("onCreate", true)
join(0, "76561198305443102", "Owner", true)
join(1, "76561190000000001", "Alice", false)
join(2, "76561190000000002", "Bob", false)
join(3, "76561190000000003", "Alfred", false)
tick(120)
cmd(1, "?noworkshop"); cmd(2, "?noworkshop"); cmd(3, "?noworkshop")
cmd(0, "?setlimit 5")
tick(60)

print("\n== spawn checks ==")
local streamed = spawn(1, 3, 2000, { streamTicks = 100 })
tick(10)
check(W.groups[streamed] ~= nil, "creation that streams in over 300 healthy ticks is NOT smitten")
local stalled = spawn(2, 1, 2000, { stallMs = 3000 })
tick(10)
check(W.groups[stalled] == nil, "creation whose load froze the server 3s IS smitten")
local hugeStall = spawn(2, 1, 2000, { stallMs = 8000 })
tick(10)
check(W.groups[hugeStall] == nil, "an 8s freeze (longer than the old 5s wall-clock grace) is also smitten")
local ws = spawn(3, 2, 500, { authors = { { steam_id = 123 } } })
tick(10)
check(W.groups[ws] == nil, "a workshop creation is blocked")
cmd(3, "?auth")

print("\n== chat traffic ==")
local a0 = stats.announce
cmd(1, "?balance")
check(stats.announce - a0 == 1, "a command reply costs 1 announce, not a full buffer reprint (got " .. (stats.announce - a0) .. ")")
a0 = stats.announce
for i = 1, 5 do call("onChatMessage", 1, "Alice", "hello " .. i) end
tick(30)
check(stats.announce - a0 <= 2 * 130, "5 chat lines in a burst cost at most 2 redraws (got " .. (stats.announce - a0) .. " announces)")

print("\n== hitch is not lag ==")
local before = groupCount()
local hitchDone = false
frameFn = function() if not hitchDone then hitchDone = true; return 2000 end return 16 end
tick(400)
frameFn = nil
check(groupCount() == before, "a single 2s hitch (autosave) culls nothing")

print("\n== normal tier: cull that doesn't help -> backoff ==")
spawn(1, 2, 5000)
spawn(3, 1, 1000)
tick(400)
local heavy = spawn(2, 1, 9000, { sim = false }) -- huge but not simulating: must never be blamed
tick(400)
local n0 = groupCount()
frameMs = 40 -- 25 TPS, and it stays that way whatever is removed
tick(60 * 30)
frameMs = 16
local removed = n0 - groupCount()
check(removed == 1, "lag that culling doesn't fix removes exactly 1 creation, then backs off (removed " .. removed .. ")")
check(W.groups[heavy] ~= nil, "a non-simulating creation is never blamed, however big")
cmd(0, "?root resetantilag")
tick(300)

print("\n== normal tier: cull that helps ==")
local culprit = spawn(1, 1, 15000)
check(W.groups[culprit] ~= nil, "15000-voxel creation passes the spawn checks")
tick(400)
local n1 = groupCount()
frameFn = function() return W.groups[culprit] and 40 or 16 end
tick(60 * 15)
frameFn = nil
check(W.groups[culprit] == nil and groupCount() == n1 - 1, "normal tier removes the heaviest simulating creation and nothing else")
tick(300)

print("\n== critical tier stops once TPS recovers ==")
local c1 = spawn(1, 1, 30000)
local c2 = spawn(3, 1, 7000)
local c3 = spawn(0, 1, 100)
tick(400)
frameFn = function() return W.groups[c1] and 150 or 16 end
tick(60 * 20)
frameFn = nil
check(W.groups[c1] == nil, "critical tier removed the creation causing the lag")
check(W.groups[c2] ~= nil and W.groups[c3] ~= nil, "critical tier stopped after TPS recovered (others survive)")
tick(200)

print("\n== flip keeps a multi-body creation together ==")
local fg = spawn(1, 2, 3000)
tick(10)
do
    local g = W.groups[fg]
    local a, b = W.vehicles[g.vids[1]], W.vehicles[g.vids[2]]
    -- upside-down: rotate both bodies 180 deg about X around body 1's origin
    local flipX = { 1,0,0,0, 0,-1,0,0, 0,0,-1,0, 0,0,0,1 }
    local function around(m, o) return M_mul(M_translation(o[1], o[2], o[3]), M_mul(flipX, M_mul(M_translation(-o[1], -o[2], -o[3]), m))) end
    a.voxels = 5000 -- body 1 is the hull
    W.vehicles[g.vids[1]].voxels = 5000
    b.pos = M_translation(a.pos[13], a.pos[14] + 2, a.pos[15]) -- turret 2m above the hull
    local o = { a.pos[13], a.pos[14], a.pos[15] }
    a.pos = around(a.pos, o); b.pos = around(b.pos, o)        -- capsized: turret now 2m below
    cmd(1, "?f " .. fg)
    local dy = b.pos[14] - a.pos[14]
    check(a.pos[6] > 0.99 and b.pos[6] > 0.99 and math.abs(dy - 2) < 1e-6,
        "?f rights the whole creation: turret back 2m ABOVE the hull (dy=" .. string.format("%.2f", dy) .. ")")
end

print("\n== every command with hostile arguments ==")
local CMDS = { "?help", "?h", "?man", "?noworkshop", "?auth", "?ui", "?die", "?heal", "?admins", "?rules", "?tp", "?c", "?cleanup",
    "?r", "?repair", "?f", "?flip", "?vtp", "?goto", "?as", "?antisteal", "?pvp", "?hide", "?tool", "?balance", "?pay",
    "?requestpay", "?accept", "?decline", "?cargo", "?deliver", "?warn", "?kill", "?ban", "?unban", "?msg", "?tpp",
    "?bring", "?freeze", "?unfreeze", "?hold", "?crash", "?revoke", "?dsp", "?despawn", "?setlimit", "?nuke",
    "?hypernuke", "?meganuke", "?flares", "?announce", "?dbg", "?perf", "?antilag", "?zzz", "?hepl" }
local ARGS = { "", " abc", " 1", " 1e999", " -5", " 0", " Alice", " al", " 2 1e999", " 3 hello world", " v 1", " p 1",
    " 76561190000000002", " nan", " inf", " 1 2 3 4 5" }
for _, c in ipairs(CMDS) do
    for _, a in ipairs(ARGS) do
        cmd(3, c .. a)
        if c ~= "?crash" and c ~= "?ban" and c ~= "?dsp" and c ~= "?despawn" and c ~= "?revoke" and c ~= "?warn" then
            cmd(0, c .. a)
        end
        tick(1)
    end
end
cmd(2, "?pay Owner 1e999")
cmd(0, "?f && ?tp 3 && ?balance")
cmd(1, "?r1&&?f")
tick(120)

print("\n== rank protection ==")
cmd(0, "?root addadmin 76561190000000001")
W.players[1].admin = true
cmd(1, "?ban Owner")
cmd(1, "?warn Owner x")
cmd(1, "?ban 76561198305443102")
local banned = false
for _, l in ipairs(log) do if l == "BAN 0" then banned = true end end
check(not banned, "an admin cannot ban the owner")
W.players[1].admin = false
cmd(0, "?root removeadmin 76561190000000001")

print("\n== every root command with hostile arguments ==")
local ROOT = { "tphere", "goto", "kill", "heal", "god", "sethp", "forceauth", "forceadmin", "forcerevoked", "setpvp", "sethidden",
    "setdbg", "setbalance", "addbalance", "dumpplayer", "vtphere", "vteleport", "vdespawn", "vinv", "settank", "vcost",
    "vblock", "chown", "chmod", "forcecull", "dumpgroup", "forcetps", "antinormaltps", "maxlagcost", "maxspawntime",
    "anticrittps", "anticritsustain", "resetantilag", "uimove", "uishow", "uihide", "uidump", "cfgset", "cfgget",
    "explode", "setlimit", "announce", "reseed", "dump", "help" }
local RARGS = { "", " abc", " abc def ghi jkl", " 1", " 1 abc", " 1 2 3 4 5", " nan nan nan nan", " 1e999 1 1 1" }
for _, r in ipairs(ROOT) do
    for _, a in ipairs(RARGS) do cmd(0, "?root " .. r .. a); tick(2) end
end
cmd(0, "?root resetantilag")
cmd(0, "?root cfgset ANTILAG_CRITICAL_TPS abc")
cmd(0, "?root cfgset NOPE 3")
cmd(0, "?root cfgset ANTILAG_ENABLED maybe")
cmd(0, "?root cfgset OWNERS 1")
cmd(0, "?root forcetps 25"); tick(60 * 15); cmd(0, "?root forcetps off"); tick(120)
cmd(0, "?root forcetps 5"); tick(60 * 12); cmd(0, "?root forcetps off"); tick(120)
cmd(0, "?root tp 3")
cmd(0, "?root resetantilag")
cmd(0, "?root setlimit 1")
tick(300)

cmd(1, "?noworkshop"); spawn(1, 1, 3000); tick(400); cmd(0, "?antilag trigger"); cmd(0, "?perf"); tick(400)
print("\n== relay replies ==")
-- Replies to requests this world never sent are ignored (the link is off here).
call("httpReply", 8080, "/stormworks/v1/poll", "v=1
t=chat&origin=discord&name=bob&text=hi
t=ban
")
call("httpReply", 8080, "/hb", "garbage")
call("httpReply", 8080, "/hb", "")
tick(60)

print("\n== leave / reload ==")
call("onPlayerDie", "76561190000000002", "Bob", 2, false, false)
tick(120)
call("onPlayerLeave", "76561190000000002", "Bob", 2, false, false); W.players[2] = nil
tick(120)
cmd(0, "?dsp all")
tick(60)
call("onCreate", false)
tick(120)

print("\n== death / revive component ==")
join(5, "76561190000000005", "Dora", false)
tick(60)
cmd(5, "?noworkshop")
local d = W.players[5]
-- 1. ?die with PvP off: stays dead, never revived, until respawn
local r0 = stats.revives
cmd(5, "?die")
tick(600)
check(W.objects[d.char] and W.objects[d.char].dead, "?die with PvP off: character stays dead (no auto-revive loop)")
check(stats.revives == r0, "?die with PvP off: zero revives of the dead body (got " .. (stats.revives - r0) .. ")")
respawn(5)
tick(120)
check(not W.objects[d.char].dead, "after respawn the new character is alive and untouched")
-- 2. PvP off: going down (incapacitated) is undone within frames; a full death is left alone so the
-- respawn screen works (touching a dead body is what caused the respawn loop)
local accidental = d.char
W.objects[accidental].incapacitated, W.objects[accidental].hp = true, 0
tick(8)
check(not W.objects[accidental].incapacitated, "incapacitated with PvP off is revived within a few frames")
local rDead = stats.revives
W.objects[accidental].dead, W.objects[accidental].hp = true, 0
call("onPlayerDie", d.steam_id, d.name, 5, false, true)
tick(600)
check(W.objects[accidental].dead and stats.revives == rDead, "a full death with PvP off is left alone (no respawn loop)")
respawn(5)
tick(30)
-- 3. moderator/owner ?kill sticks
cmd(0, "?kill Dora")
tick(600)
check(W.objects[d.char].dead, "?kill on a PvP-off player sticks")
-- 4. ?heal after ?kill brings them back and ends the exemption
cmd(5, "?heal")
tick(60)
check(not W.objects[d.char].dead, "?heal revives after ?kill")
W.objects[d.char].incapacitated = true
tick(10)
check(not W.objects[d.char].incapacitated, "after ?heal, a later fall is auto-revived again")
-- 5. ?die where the kill never lands: exemption expires
server.killCharacter = function() end
cmd(5, "?die")
tick(60 * 7)
W.objects[d.char].incapacitated = true
tick(10)
check(not W.objects[d.char].incapacitated, "a ?die that never landed doesn't leave a permanent exemption")
server.killCharacter = function(id)
    pendingKills[#pendingKills + 1] = id
    if W.objects[id] then W.objects[id].deliberate = true end
end
-- 6. ?die with PvP on: dies, no revive
cmd(5, "?pvp")
r0 = stats.revives
cmd(5, "?die")
tick(300)
check(W.objects[d.char].dead and stats.revives == r0, "?die with PvP on: dead, not revived")
respawn(5)
cmd(5, "?pvp")
tick(60)

print("\n== chaos: every component at once ==")
math.randomseed(12345)
local names = { "Owner", "Alice", "Alfred", "Dora", "al", "zz" }
local chaosCmds = { "?c", "?c all", "?r", "?f", "?vtp", "?goto", "?as", "?pvp", "?hide", "?ui", "?die", "?heal", "?tp 3",
    "?tool 4", "?tool pistol", "?balance", "?pay %s 10", "?requestpay %s 5", "?accept", "?decline", "?cargo", "?deliver",
    "?help", "?man pay", "?admins", "?rules", "?c && ?tp 2 && ?r", "?kill %s", "?warn %s spam", "?freeze %s",
    "?hold %s", "?unfreeze %s", "?bring %s", "?tpp %s", "?setlimit %s 3", "?nuke p %s", "?dbg 5", "?perf",
    "?antilag trigger", "?antilag 30", "?flares", "?msg %s hi", "?root dump", "?root forcetps 20", "?root forcetps off" }
local peers = { 0, 1, 3, 5 }
local maxAnnPerTick, annBefore = 0, 0
local chaosStart = clock
for step = 1, 6000 do
    local r = math.random()
    local peer = peers[math.random(#peers)]
    if not W.players[peer] then
        -- rejoin someone who was kicked/left
        local ids = { [0] = "76561198305443102", [1] = "76561190000000001", [3] = "76561190000000003", [5] = "76561190000000005" }
        join(peer, ids[peer], ({ [0] = "Owner", [1] = "Alice", [3] = "Alfred", [5] = "Dora" })[peer], peer == 0)
        cmd(peer, "?noworkshop")
    elseif r < 0.10 then
        local c = chaosCmds[math.random(#chaosCmds)]
        cmd(peer, (c:gsub("%%s", names[math.random(#names)])))
    elseif r < 0.13 then
        spawn(peer, math.random(1, 4), math.random(100, 12000), { sim = math.random() < 0.8,
            stallMs = math.random() < 0.1 and math.random(100, 4000) or nil })
    elseif r < 0.15 then
        call("onChatMessage", peer, W.players[peer].name, "msg " .. step)
    elseif r < 0.16 then
        local o = W.objects[W.players[peer].char]
        if o then o.dead = true; call("onPlayerDie", W.players[peer].steam_id, W.players[peer].name, peer, false, true) end
    elseif r < 0.17 and W.objects[W.players[peer].char] and W.objects[W.players[peer].char].dead then
        respawn(peer)
    elseif r < 0.175 and peer ~= 0 then
        local p = W.players[peer]
        call("onPlayerLeave", p.steam_id, p.name, peer, false, true)
        W.players[peer] = nil
    end
    -- lag phases: sometimes 30 TPS, sometimes a hitch
    if step % 1500 < 200 then frameMs = 33 else frameMs = 16 end
    if step % 977 == 0 then clock = clock + 1500 end
    annBefore = stats.announce
    tick(1)
    if stats.announce - annBefore > maxAnnPerTick then maxAnnPerTick = stats.announce - annBefore end
end
frameMs = 16
cmd(0, "?root forcetps off")
cmd(0, "?root resetantilag")
tick(600)

-- invariants
check((stats.deliberateUndone or 0) == 0, "chaos run: no ?die/?kill was ever undone by auto-revive (got " ..
    tostring(stats.deliberateUndone or 0) .. ")")
check(maxAnnPerTick <= 6 * 130, "worst single tick sent " .. maxAnnPerTick .. " announces (bounded by one redraw)")
print(string.format("script CPU: max %.2f ms in %s, avg %.4f ms over %d callbacks", cpu.max, cpu.maxName, cpu.total / cpu.calls, cpu.calls))
check(cpu.max < 50, "no single callback took 50 ms or more (max " .. string.format("%.2f", cpu.max) .. ")")

print(string.format("\nstats: announce=%d popup=%d notify=%d despawnGroup=%d", stats.announce, stats.popup, stats.notify, stats.despawnGroup))
print(failures == 0 and "ALL PASSED" or (failures .. " FAILURE(S)"))
os.exit(failures == 0 and 0 or 1)
