-- Stormworks addon simulator for PolarScript tests.
--
-- new(path) loads script.lua into a fresh sandbox shaped like the game's addon environment
-- (base lib = ipairs, next, pairs, tonumber, tostring, type; math/table/string; no pcall) and
-- returns a world object with helpers to drive it. Every test gets its own world, so tests are
-- isolated from one another. Engine behaviour modelled after the decompiled game where known:
--   * a runtime error in a callback is recorded as a failure (in-game it stops the addon)
--   * killCharacter lands on the next tick and fires onPlayerDie
--   * respawning creates a new character id
--   * kickPlayer / banPlayer disconnect the peer on the next tick (onPlayerLeave)
--   * despawnVehicleGroup fires onVehicleDespawn for every body synchronously
local M = {}
local unpack = table.unpack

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
local function M_invert(m)
    local r = { m[1],m[5],m[9],0, m[2],m[6],m[10],0, m[3],m[7],m[11],0, 0,0,0,1 }
    local x, y, z = m[13], m[14], m[15]
    r[13] = -(r[1]*x + r[5]*y + r[9]*z); r[14] = -(r[2]*x + r[6]*y + r[10]*z); r[15] = -(r[3]*x + r[7]*y + r[11]*z)
    return r
end
M.translation = M_translation
M.multiply = M_mul

-- Teleport zone positions (x, z) as reported by server.getZones("teleport") on a live
-- v1.15.23 dedicated server with Arid enabled.
M.ZONES = {
    { 11895.2, -1891.8 }, { 12388.0, -2151.9 }, { 15797.8, -34024.6 }, { 4112.9, -5921.6 },
    { -5915.6, -6106.0 }, { 1320.6, -3765.5 }, { 1293.8, -3594.4 }, { -31136.0, 91260.0 },
    { -30782.1, 91260.2 }, { -15802.1, -25250.7 }, { -4913.0, -28870.5 }, { -5229.0, -28074.4 },
    { 1815.4, -25893.7 }, { 2273.2, -26043.9 }, { 1767.0, -26418.7 }, { -16948.8, -35106.5 },
}
function M.zonePos(i) return M.ZONES[i][1], 0, M.ZONES[i][2] end

local sourceCache = {}

function M.new(path, opts)
    opts = opts or {}
    local w = {
        clock = 100000, players = {}, groups = {}, vehicles = {}, objects = {},
        nextGid = 1, nextVid = 1, nextChar = 900, frameMs = 16, frameFn = nil,
        errors = {}, stats = { announce = 0, popup = 0, notify = 0, despawnGroup = 0, httpGet = 0, revives = 0,
            deliberateUndone = 0, explosions = 0, deadTouched = 0 },
        announces = {}, notifies = {}, popups = {}, mapObjects = {}, mapLines = {}, kicked = {}, banned = {},
        pendingKills = {}, pendingDisconnect = {}, httpRequests = {}, cpuMax = 0, cpuMaxName = "",
        inHealCmd = false,
    }
    local server, env = {}, nil
    w.server = server
    local matrix = {
        translation = M_translation, multiply = M_mul, rotationY = M_rotY, invert = M_invert,
        position = function(m) return m[13], m[14], m[15] end,
    }

    local function call(name, ...)
        local fn = env[name]
        if not fn then return end
        local n, args = select("#", ...), { ... }
        local t0 = os.clock()
        local ok, err = xpcall(function() return fn(unpack(args, 1, n)) end, debug.traceback)
        local dt = (os.clock() - t0) * 1000
        if dt > w.cpuMax then w.cpuMax, w.cpuMaxName = dt, name end
        if not ok then
            local t = {}
            for i = 1, n do t[i] = tostring(args[i]) end
            w.errors[#w.errors + 1] = name .. "(" .. table.concat(t, ", ") .. "): " .. err
        end
        return ok
    end
    w.call = call

    -- server API
    server.getTimeMillisec = function() return w.clock end
    server.announce = function(n, m, p)
        w.stats.announce = w.stats.announce + 1
        w.announces[#w.announces + 1] = { name = n, msg = m, peer = p }
    end
    server.notify = function(p, t, m, k)
        w.stats.notify = w.stats.notify + 1
        w.notifies[#w.notifies + 1] = { peer = p, title = t, msg = m, kind = k }
    end
    server.setPopupScreen = function(p, id, name, show, text)
        w.stats.popup = w.stats.popup + 1
        w.popups[tostring(p) .. ":" .. tostring(id)] = { show = show, text = text }
    end
    server.removePopup = function(p, id) w.popups[tostring(p) .. ":" .. tostring(id)] = nil end
    server.getPlayers = function()
        local l = {}
        for id, p in pairs(w.players) do
            l[#l + 1] = { id = id, name = p.name, admin = p.admin, auth = p.auth, steam_id = tonumber(p.steam_id) }
        end
        return l
    end
    server.getPlayerPos = function(peer)
        local p = w.players[peer]; if not p then return nil, false end
        local o = w.objects[p.char]
        return o and o.pos or M_translation(0, 0, 0), true
    end
    server.setPlayerPos = function(peer, m)
        local p = w.players[peer]; if not p then return end
        local o = w.objects[p.char]; if o then o.pos = m end
    end
    server.getPlayerCharacterID = function(peer)
        local p = w.players[peer]; if not p or not p.char then return nil, false end
        return p.char, true
    end
    server.getObjectData = function(id)
        local o = w.objects[id]; if not o then return nil end
        return { hp = o.hp, dead = o.dead, incapacitated = o.incapacitated, interactable = o.interactable ~= false,
            ai = o.ai, creature_type = o.creature_type, object_type = o.object_type or 2 }
    end
    server.reviveCharacter = function(id)
        local o = w.objects[id]; if not o then return end
        if o.dead and not w.inHealCmd then w.stats.deadTouched = w.stats.deadTouched + 1 end
        if o.dead or o.incapacitated then
            w.stats.revives = w.stats.revives + 1
            if o.deliberate and not w.inHealCmd then w.stats.deliberateUndone = w.stats.deliberateUndone + 1 end
        end
        o.dead, o.incapacitated, o.hp, o.deliberate = false, false, 100, nil
    end
    server.setCharacterData = function(id, hp, interactable)
        local o = w.objects[id]; if not o then return end
        if o.dead and not w.inHealCmd then w.stats.deadTouched = w.stats.deadTouched + 1 end
        if not o.dead then o.hp = hp end
        o.interactable = interactable
    end
    server.killCharacter = function(id)
        w.pendingKills[#w.pendingKills + 1] = id
        if w.objects[id] then w.objects[id].deliberate = true end
    end
    server.despawnObject = function(id) w.objects[id] = nil end
    server.addAuth = function(p) if w.players[p] then w.players[p].auth = true end end
    server.removeAuth = function(p) if w.players[p] then w.players[p].auth = false end end
    server.addAdmin = function(p) if w.players[p] then w.players[p].admin = true end end
    server.banPlayer = function(p) w.banned[p] = true; w.pendingDisconnect[p] = true end
    server.kickPlayer = function(p) w.kicked[p] = true; w.pendingDisconnect[p] = true end
    server.setGameSetting = function() end
    server.getZones = function(tag)
        local z = {}
        if opts.noZones then return z end
        if tag == "cargo" then
            for name, zp in pairs(opts.cargoZones or {}) do
                z[#z + 1] = { name = name, transform = M_translation(zp[1], zp[2], zp[3]) }
            end
            return z
        end
        for i = 1, 16 do
            local zp = M.ZONES[i]
            z[#z + 1] = { name = tostring(i), transform = M_translation(zp[1], 0, zp[2]) }
        end
        return z
    end
    server.getVehicleGroup = function(gid)
        local g = w.groups[gid]; if not g then return {}, false end
        return g.vids, true
    end
    server.getVehicleComponents = function(vid)
        local v = w.vehicles[vid]; if not v or not v.loaded then return nil, false end
        local comps = { seats = {} }
        for i, sn in ipairs(v.seats or { "Pilot Seat" }) do
            comps.seats[i] = { name = sn, seated_id = (v.occupied and v.occupied[sn]) or -1 }
        end
        if v.madeBy then comps.signs = { { name = "Made by " .. v.madeBy } } end
        return { voxels = v.voxels, mass = v.mass, components = comps }, true
    end
    server.getVehicleData = function(vid)
        local v = w.vehicles[vid]; if not v then return nil, false end
        return { authors = v.authors or {} }, true
    end
    server.getVehiclePos = function(vid)
        local v = w.vehicles[vid]; if not v then return nil, false end
        return v.pos, true
    end
    server.setVehiclePos = function(vid, m) local v = w.vehicles[vid]; if v then v.pos = m end end
    server.setGroupPosSafe = function() end
    server.getVehicleSimulating = function(vid)
        local v = w.vehicles[vid]; if not v then return false, false end
        return v.sim, true
    end
    server.setVehicleEditable = function(vid, e) local v = w.vehicles[vid]; if v then v.editable = e end end
    server.setVehicleInvulnerable = function(vid, i) local v = w.vehicles[vid]; if v then v.invulnerable = i end end
    server.setVehicleTooltip = function(vid, t) local v = w.vehicles[vid]; if v then v.tooltip = t end end
    server.resetVehicleState = function(vid) local v = w.vehicles[vid]; if v then v.repaired = (v.repaired or 0) + 1 end end
    server.setVehicleTank = function() end
    server.despawnVehicleGroup = function(gid)
        w.stats.despawnGroup = w.stats.despawnGroup + 1
        local g = w.groups[gid]; if not g then return end
        w.groups[gid] = nil
        for _, vid in ipairs(g.vids) do
            w.vehicles[vid] = nil
            call("onVehicleDespawn", vid, g.peer)
        end
    end
    server.cleanVehicles = function()
        local ids = {}
        for gid in pairs(w.groups) do ids[#ids + 1] = gid end
        for _, gid in ipairs(ids) do server.despawnVehicleGroup(gid, true) end
    end
    server.addMapObject = function(...)
        local a = { ... }
        local n = select("#", ...)
        if n ~= 13 and n ~= 17 then w.errors[#w.errors + 1] = "addMapObject: wrong number of args (" .. n .. ")" end
        if a[3] == 1 and (type(a[9]) ~= "number" or not w.vehicles[a[9]]) then
            w.errors[#w.errors + 1] = "addMapObject: vehicle marker on a vehicle that doesn't exist (" .. tostring(a[9]) .. ")"
        end
        if a[7] ~= 0 or a[8] ~= 0 then w.errors[#w.errors + 1] = "addMapObject: non-zero parent offset " .. tostring(a[7]) .. "," .. tostring(a[8]) end
        w.mapObjects[a[2]] = { target = a[1], ptype = a[3], marker = a[4], x = a[5], z = a[6], vid = a[9], oid = a[10],
            label = a[11], radius = a[12], hover = a[13] }
    end
    server.addMapLine = function(target, id, m1, m2, width)
        w.mapLines[id] = { target = target, x1 = m1[13], z1 = m1[15], x2 = m2[13], z2 = m2[15], width = width }
    end
    server.removeMapLine = function(target, id) w.mapLines[id] = nil end
    server.removeMapObject = function(target, id) w.mapObjects[id] = nil end
    server.spawnExplosion = function() w.stats.explosions = w.stats.explosions + 1 end
    server.dlcWeapons = function() return opts.noDlc ~= true end
    server.httpGet = function(port, path) w.stats.httpGet = w.stats.httpGet + 1; w.httpRequests[#w.httpRequests + 1] = path end
    server.getCharacterItem = function(cid, slot)
        local o = w.objects[cid]; if not o then return 0 end
        return (o.items and o.items[slot]) or 0
    end
    server.setCharacterItem = function(cid, slot, eq)
        local o = w.objects[cid]; if not o or opts.itemsFail then return false end
        o.items = o.items or {}
        o.items[slot] = eq
        return true
    end
    server.setSeated = function(cid, vid, seat)
        local o = w.objects[cid]; if o then o.seatedIn = vid; o.seatName = seat end
    end
    -- The addon's own playlist.xml, parsed for its locations and components, so the tests exercise
    -- the real component ids/tags that tools/make_containers.py wrote (not a copy of them).
    w.addon = { locations = {} }
    do
        local dir = path:match("^(.*)/[^/]*$") or "."
        local fh = io.open(opts.playlist or (dir .. "/playlist.xml"))
        local text = fh and fh:read("a") or ""
        if fh then fh:close() end
        for lbody in text:gmatch("<l [^>]*>(.-)</l>") do
            local loc = {}
            for attrs in lbody:gmatch('<c ([^>]*)>') do
                loc[#loc + 1] = { id = tonumber(attrs:match(' id="(%d+)"')), tags_full = attrs:match(' name="([^"]*)"') or "",
                    display_name = attrs:match('display_name="([^"]*)"') or "", type = tonumber(attrs:match('component_type="(%d+)"')) }
            end
            w.addon.locations[#w.addon.locations + 1] = loc
        end
    end
    server.getAddonIndex = function() return 0, true end
    server.getAddonData = function(i)
        if i ~= 0 then return nil end
        return { name = "PolarScript", location_count = #w.addon.locations }
    end
    server.getLocationData = function(i, li)
        local loc = i == 0 and w.addon.locations[li + 1]
        if not loc then return nil, false end
        return { name = "loc" .. li, component_count = #loc }, true
    end
    server.getLocationComponentData = function(i, li, ci)
        local loc = i == 0 and w.addon.locations[li + 1]
        local c = loc and loc[ci + 1]
        if not c then return nil, false end
        return { id = c.id, tags_full = c.tags_full, display_name = c.display_name, type = c.type }, true
    end
    server.spawnAddonComponent = function() return nil, false end
    -- Like the engine: an addon vehicle spawns with peer_id -1, fires the spawn callbacks, and
    -- returns vehicle_id, is_success, vehicle_ids, group_id. Only vehicle components (type 3) spawn.
    server.spawnAddonVehicle = function(m, addonIndex, componentId)
        local found
        for _, loc in ipairs(w.addon.locations) do
            for _, c in ipairs(loc) do if c.id == componentId and c.type == 3 then found = c end end
        end
        if addonIndex ~= 0 or not found or opts.addonSpawnFails then return -1, false, {}, -1 end
        local gid = w.nextGid; w.nextGid = gid + 1
        local vid = w.nextVid; w.nextVid = vid + 1
        w.vehicles[vid] = { voxels = 500, mass = 1000, pos = m, sim = true, loaded = true, addon = true,
            component = componentId, tags = found.tags_full }
        w.groups[gid] = { vids = { vid }, peer = -1, addon = true }
        w.stats.addonSpawns = (w.stats.addonSpawns or 0) + 1
        call("onGroupSpawn", gid, -1, m[13], m[14], m[15], 0)
        call("onVehicleSpawn", vid, -1, m[13], m[14], m[15], 0, gid)
        call("onVehicleLoad", vid)
        return vid, true, { vid }, gid
    end
    server.despawnVehicle = function(vid)
        local v = w.vehicles[vid]; if not v then return end
        w.vehicles[vid] = nil
        for gid, g in pairs(w.groups) do
            for i, x in ipairs(g.vids) do if x == vid then table.remove(g.vids, i) break end end
            if #g.vids == 0 then w.groups[gid] = nil end
        end
        call("onVehicleDespawn", vid, -1)
    end
    -- containers this world has spawned for cargo, vid -> vehicle
    function w.containers()
        local out = {}
        for vid, v in pairs(w.vehicles) do if v.addon then out[vid] = v end end
        return out
    end
    function w.moveVehicle(vid, x, y, z) local v = w.vehicles[vid]; if v then v.pos = M_translation(x, y, z) end end

    env = {
        ipairs = ipairs, next = next, pairs = pairs, tonumber = tonumber, tostring = tostring, type = type,
        math = math, table = table, string = string, server = server, matrix = matrix,
    }
    w.env = env
    if not sourceCache[path] then sourceCache[path] = assert(io.open(path)):read("a") end
    local source = sourceCache[path]
    -- opts.http: the PolarManager link on, with the test token (the shipped CONFIG has it off).
    if opts.http then
        source = source:gsub("HTTP_ENABLED(%s*)= false", "HTTP_ENABLED%1= true", 1)
        source = source:gsub('HTTP_TOKEN(%s*)= ""', 'HTTP_TOKEN%1= "' .. M.TOKEN .. '"', 1)
    end
    if opts.save then server.save = function() w.stats.saves = (w.stats.saves or 0) + 1 end end
    local chunk = assert(load(source, "=script.lua", "t", env))
    local ok, err = xpcall(chunk, debug.traceback)
    if not ok then w.errors[#w.errors + 1] = "LOAD: " .. err end

    -- world helpers
    local function newChar(pos)
        w.nextChar = w.nextChar + 1
        w.objects[w.nextChar] = { hp = 100, dead = false, ai = false, interactable = true, pos = pos or M_translation(0, 0, 0) }
        return w.nextChar
    end

    function w.join(peer, steam, name, admin)
        w.players[peer] = { name = name, admin = admin == true, auth = false, steam_id = tostring(steam),
            char = newChar(M_translation(peer * 10, 0, 0)) }
        call("onPlayerJoin", tonumber(steam) or steam, name, peer, admin == true, false)
        return peer
    end
    function w.leave(peer)
        local p = w.players[peer]; if not p then return end
        call("onPlayerLeave", tonumber(p.steam_id) or p.steam_id, p.name, peer, p.admin, p.auth)
        w.players[peer] = nil
    end
    function w.respawn(peer)
        local p = w.players[peer]; if not p then return end
        local pos = w.objects[p.char] and w.objects[p.char].pos
        w.objects[p.char] = nil
        p.char = newChar(pos)
    end
    function w.char(peer) local p = w.players[peer]; return p and w.objects[p.char] end
    function w.pos(peer) local o = w.char(peer); if o then return o.pos[13], o.pos[14], o.pos[15] end end
    function w.setPos(peer, x, y, z) local o = w.char(peer); if o then o.pos = M_translation(x, y, z) end end

    function w.cmd(peer, line)
        local toks = {}
        for t in line:gmatch("%S+") do toks[#toks + 1] = t end
        local p = w.players[peer]
        w.inHealCmd = line:find("heal") ~= nil
        w.lastNotifyIdx, w.lastAnnounceIdx = #w.notifies, #w.announces
        call("onCustomCommand", line, peer, p and p.admin or false, p and p.auth or false, toks[1], toks[2], toks[3], toks[4])
        w.inHealCmd = false
    end
    -- everything shown to a peer (announce or notify) since the last w.cmd
    function w.output(peer)
        local out = {}
        for i = (w.lastAnnounceIdx or 0) + 1, #w.announces do
            local a = w.announces[i]
            if a.peer == peer or a.peer == -1 then out[#out + 1] = tostring(a.name) .. " " .. tostring(a.msg) end
        end
        for i = (w.lastNotifyIdx or 0) + 1, #w.notifies do
            local n = w.notifies[i]
            if n.peer == peer or n.peer == -1 then out[#out + 1] = tostring(n.title) .. ": " .. tostring(n.msg) end
        end
        return table.concat(out, "\n")
    end

    function w.tick(n)
        for _ = 1, (n or 1) do
            w.clock = w.clock + (w.frameFn and w.frameFn() or w.frameMs)
            local k = w.pendingKills; w.pendingKills = {}
            for _, id in ipairs(k) do
                local o = w.objects[id]
                if o and not o.dead then
                    o.dead, o.hp = true, 0
                    for peer, p in pairs(w.players) do
                        if p.char == id then call("onPlayerDie", tonumber(p.steam_id), p.name, peer, p.admin, p.auth) end
                    end
                end
            end
            local d = w.pendingDisconnect; w.pendingDisconnect = {}
            for peer in pairs(d) do w.leave(peer) end
            call("onTick", 1)
        end
    end

    -- Spawns a creation of `bodies` bodies. o: voxels, mass, sim (default true), stallMs, streamTicks,
    -- authors, madeBy, seats, occupied, noLoad.
    function w.spawn(peer, bodies, o)
        o = o or {}
        local gid = w.nextGid; w.nextGid = gid + 1
        local g = { vids = {}, peer = peer }
        local px, py, pz = 0, 0, 0
        if w.players[peer] and w.char(peer) then px, py, pz = w.pos(peer) end
        for i = 1, bodies do
            local vid = w.nextVid; w.nextVid = vid + 1
            local vox = o.voxels or 1000
            w.vehicles[vid] = { voxels = vox, mass = o.mass or vox * 2, pos = M_translation(px + i, py + 5, pz),
                sim = o.sim ~= false, loaded = false, authors = o.authors, madeBy = o.madeBy, seats = o.seats,
                occupied = o.occupied }
            g.vids[#g.vids + 1] = vid
        end
        w.groups[gid] = g
        call("onGroupSpawn", gid, peer, px, py, pz, 0)
        for _, vid in ipairs(g.vids) do call("onVehicleSpawn", vid, peer, px, py, pz, 0, gid) end
        if o.stallMs then w.clock = w.clock + o.stallMs end
        if not o.noLoad then
            for _, vid in ipairs(g.vids) do
                if o.streamTicks then w.tick(o.streamTicks) end
                if w.vehicles[vid] then
                    w.vehicles[vid].loaded = true
                    call("onVehicleLoad", vid)
                end
            end
        end
        return gid
    end
    function w.damage(gid, amount)
        local g = w.groups[gid]
        if g then call("onVehicleDamaged", g.vids[1], amount or 10, 0, 0, 0, 0) end
    end
    function w.exists(gid) return w.groups[gid] ~= nil end
    function w.groupCount(peer)
        local n = 0
        for _, g in pairs(w.groups) do if peer == nil or g.peer == peer then n = n + 1 end end
        return n
    end
    function w.wallet(steam) return w.env.g_savedata.wallet[tostring(steam)] end
    function w.chat(peer, msg)
        local p = w.players[peer]
        call("onChatMessage", peer, p and p.name or "?", msg)
    end
    -- Answers the newest unanswered request whose path contains `match` (default: the poll)
    -- with `reply`, like PolarManager would. Returns false if there is no such request.
    function w.http(reply, match)
        match = match or "/stormworks/v1/poll"
        for i = #w.httpRequests, 1, -1 do
            local path = w.httpRequests[i]
            if path:find(match, 1, true) then
                table.remove(w.httpRequests, i)
                call("httpReply", 8080, path, reply)
                return true
            end
        end
        return false
    end
    -- The event records of the newest poll request (decoded, one string each), or nil.
    function w.lastPoll()
        for i = #w.httpRequests, 1, -1 do
            local path = w.httpRequests[i]
            if path:find("/stormworks/v1/poll", 1, true) then
                local batch = path:match("[?&]events=([^&]*)") or ""
                batch = batch:gsub("%%(%x%x)", function(h) return string.char(tonumber(h, 16)) end)
                local out = {}
                for rec in batch:gmatch("[^\n]+") do out[#out + 1] = rec end
                return out, path
            end
        end
        return nil
    end

    -- A dedicated server (the default, like the live setup) lists itself as a player: steam_id 0,
    -- named "Server", no character. Verified on a real v1.15.23 server under Wine.
    if opts.dedicated ~= false then
        w.players[100] = { name = "Server", admin = true, auth = true, steam_id = "0" }
    end
    -- Like the engine (verified in the binary): the script chunk has already run; a saved
    -- g_savedata is loaded over the top afterwards, then onCreate runs.
    if opts.savedata then
        local function copy(t)
            if type(t) ~= "table" then return t end
            local c = {}
            for k, v in pairs(t) do c[k] = copy(v) end
            return c
        end
        env.g_savedata = copy(opts.savedata)
    end
    call("onCreate", opts.worldCreate ~= false and not opts.savedata)
    if opts.dedicated ~= false then call("onPlayerJoin", 0, "Server", 100, true, true) end
    return w
end

M.TOKEN = "test-token-0123456789abcdefghijklmnopqrstuvwxyz-0123456789abcd"
M.OWNER = "76561198305443102"
return M
