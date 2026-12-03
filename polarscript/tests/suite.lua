-- PolarScript test suite: every component on its own, then all of them together.
-- Usage: lua tests/suite.lua script.lua [filter]
-- Each test runs in a brand-new simulated world (tests/simlib.lua). A test fails if an assertion
-- fails, if any callback raised a runtime error (fatal in-game), or if one callback used 50 ms+.
local DIR = arg[0]:match("^(.*[/\\])") or "./"
local sim = dofile(DIR .. "simlib.lua")
local SCRIPT = arg[1] or "script.lua"
local FILTER = arg[2]

local OWNER, ALICE, BOB, CARL = sim.OWNER, "76561190000000001", "76561190000000002", "76561190000000003"
local results, failures, byComp, order = 0, {}, {}, {}

local function A(cond, msg) if not cond then error(msg or "assertion failed", 2) end end
local function has(s, needle) return s:find(needle, 1, true) ~= nil end

local function T(comp, name, fn)
    if FILTER and not (comp .. ": " .. name):find(FILTER, 1, true) then return end
    if not byComp[comp] then byComp[comp] = { pass = 0, fail = 0 }; order[#order + 1] = comp end
    local worlds = {}
    local function new(opts)
        local w = sim.new(SCRIPT, opts)
        worlds[#worlds + 1] = w
        return w
    end
    local ok, err = xpcall(function() fn(new) end, debug.traceback)
    if ok then
        for _, w in ipairs(worlds) do
            if #w.errors > 0 then ok, err = false, "runtime error: " .. w.errors[1]; break end
            if w.cpuMax >= 50 then ok, err = false, string.format("callback %s took %.1f ms", w.cpuMaxName, w.cpuMax); break end
        end
    end
    results = results + 1
    if ok then
        byComp[comp].pass = byComp[comp].pass + 1
    else
        byComp[comp].fail = byComp[comp].fail + 1
        failures[#failures + 1] = comp .. ": " .. name .. "\n    " .. tostring(err):gsub("\n", "\n    ")
    end
end

-- Owner(0, admin), Alice(1) + Bob(2) authed players, Carl(3) game admin, Dave(4) unauthed guest.
-- Vehicle limit raised to 10 so tests that spawn several creations aren't fighting the limit.
local function std(new, opts)
    local w = new(opts)
    w.join(0, OWNER, "Owner", true)
    w.join(1, ALICE, "Alice", false)
    w.join(2, BOB, "Bob", false)
    w.join(3, CARL, "Carl", true)
    w.join(4, "76561190000000004", "Dave", false)
    w.tick(5)
    w.cmd(1, "?noworkshop"); w.cmd(2, "?noworkshop")
    w.cmd(0, "?setlimit 10")
    w.tick(30)
    return w
end
local RANKPEER = { guest = 4, player = 1, admin = 3, owner = 0 }
local LEVEL = { guest = 0, player = 0, admin = 2, owner = 3 }

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 1. PERMISSIONS: every command x every rank
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local TIER = {
    ["?help"] = "everyone", ["?h"] = "everyone", ["?man"] = "everyone", ["?ui"] = "everyone", ["?die"] = "everyone",
    ["?heal"] = "everyone", ["?admins"] = "everyone", ["?rules"] = "everyone", ["?tp"] = "everyone",
    ["?c"] = "authed", ["?cleanup"] = "authed", ["?r"] = "authed", ["?repair"] = "authed", ["?f"] = "authed",
    ["?flip"] = "authed", ["?vtp"] = "authed", ["?goto"] = "authed", ["?as"] = "authed", ["?antisteal"] = "authed",
    ["?pvp"] = "authed", ["?hide"] = "authed", ["?tool"] = "authed", ["?balance"] = "authed", ["?pay"] = "authed",
    ["?requestpay"] = "authed", ["?accept"] = "authed", ["?decline"] = "authed", ["?cargo"] = "authed",
    ["?deliver"] = "authed",
    ["?warn"] = "moderator", ["?kill"] = "moderator", ["?ban"] = "moderator", ["?unban"] = "moderator",
    ["?msg"] = "moderator",
    ["?tpp"] = "admin", ["?bring"] = "admin", ["?freeze"] = "admin", ["?unfreeze"] = "admin", ["?hold"] = "admin",
    ["?crash"] = "admin", ["?revoke"] = "admin", ["?dsp"] = "admin", ["?despawn"] = "admin", ["?setlimit"] = "admin",
    ["?nuke"] = "admin", ["?hypernuke"] = "admin", ["?meganuke"] = "admin", ["?flares"] = "admin",
    ["?announce"] = "admin", ["?dbg"] = "admin", ["?perf"] = "admin", ["?antilag"] = "admin", ["?workshop"] = "admin",
}
local function allowed(rank, tier)
    if tier == "everyone" then return true end
    if tier == "authed" then return rank ~= "guest" end
    return rank == "admin" or rank == "owner"
end
local cmdNames = {}
for c in pairs(TIER) do cmdNames[#cmdNames + 1] = c end
table.sort(cmdNames)
for _, c in ipairs(cmdNames) do
    for _, rank in ipairs({ "guest", "player", "admin", "owner" }) do
        T("permissions", c .. " as " .. rank, function(new)
            local w = std(new)
            local peer = RANKPEER[rank]
            w.cmd(peer, c)
            local out = w.output(peer)
            local denied = has(out, "?noworkshop first") or has(out, "isn't a command")
            if allowed(rank, TIER[c]) then
                A(not denied, "allowed command was denied: " .. out)
            else
                A(denied, "forbidden command ran, output: " .. out)
            end
            w.tick(5)
        end)
    end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 2. ECONOMY
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local amounts = { "1", "10", "250", "499", "500", "501", "1000", "0", "-1", "-100", "1.9", "abc", "1e999", "-1e999",
    "0x10", "nan", "inf", "99999999999999" }
for _, amt in ipairs(amounts) do
    for _, payer in ipairs({ "player", "admin" }) do
        for _, tgt in ipairs({ "Bob", "self", "nobody" }) do
            T("economy/pay", payer .. " pays " .. tgt .. " " .. amt, function(new)
                local w = std(new)
                local pp = payer == "player" and 1 or 0
                local ps = payer == "player" and ALICE or OWNER
                local target = tgt == "self" and (pp == 1 and "Alice" or "Owner") or (tgt == "nobody" and "Zed" or "Bob")
                local before, bobBefore = w.wallet(ps), w.wallet(BOB)
                w.cmd(pp, "?pay " .. target .. " " .. amt)
                local after, bobAfter = w.wallet(ps), w.wallet(BOB)
                local n = tonumber(amt)
                local valid = n and n == n and n ~= math.huge and n ~= -math.huge and math.abs(n) <= 1e12
                n = valid and math.floor(n) or nil
                for _, v in ipairs({ after, bobAfter }) do
                    A(v == v and v ~= math.huge and v >= 0, "wallet became invalid: " .. tostring(v))
                end
                if tgt ~= "Bob" or not n or n == 0 then
                    A(after == before and bobAfter == bobBefore, "money moved on an invalid ?pay")
                elseif payer == "player" then
                    if n > 0 and n <= before then
                        A(after == before - n and bobAfter == bobBefore + n, "player pay not conserved")
                    else
                        A(after == before and bobAfter == bobBefore, "player pay should have been refused")
                    end
                else
                    A(after == before, "admin pay must not cost the admin")
                    A(bobAfter == math.max(0, bobBefore + n), "admin injection wrong: " .. bobAfter)
                end
            end)
        end
    end
end

local REQ = {
    { "accept", function(w) w.cmd(2, "?accept") end, function(w, a, b) return a == 550 and b == 450 end },
    { "decline", function(w) w.cmd(2, "?decline") end, function(w, a, b) return a == 500 and b == 500 end },
    { "expired", function(w) w.clock = w.clock + 301000; w.cmd(2, "?accept") end, function(w, a, b) return a == 500 and b == 500 end },
    { "requester left", function(w) w.leave(1); w.cmd(2, "?accept") end, function(w, a, b) return b == 500 end },
    { "double accept", function(w) w.cmd(2, "?accept"); w.cmd(2, "?accept") end, function(w, a, b) return a == 550 and b == 450 end },
    { "accept after spending", function(w) w.cmd(2, "?pay Owner 480"); w.cmd(2, "?accept") end, function(w, a, b) return a == 500 and b == 20 end },
    { "decline then accept", function(w) w.cmd(2, "?decline"); w.cmd(2, "?accept") end, function(w, a, b) return a == 500 and b == 500 end },
    { "accept with no request", function(w) w.cmd(1, "?accept") end, function(w, a, b) return a == 500 and b == 500 end },
}
for _, r in ipairs(REQ) do
    T("economy/requestpay", r[1], function(new)
        local w = std(new)
        w.cmd(1, "?requestpay Bob 50")
        r[2](w)
        A(r[3](w, w.wallet(ALICE), w.wallet(BOB)), "balances wrong: alice=" .. tostring(w.wallet(ALICE)) .. " bob=" .. tostring(w.wallet(BOB)))
    end)
end
for _, amt in ipairs({ "0", "-5", "abc", "501", "1e999", "500" }) do
    T("economy/requestpay", "request " .. amt, function(new)
        local w = std(new)
        w.cmd(1, "?requestpay Bob " .. amt)
        w.cmd(2, "?accept")
        local ok = amt == "500"
        A(w.wallet(BOB) == (ok and 0 or 500), "bob=" .. tostring(w.wallet(BOB)))
    end)
end

T("economy/requestpay", "never reveals the target's balance", function(new)
    local w = std(new); w.cmd(1, "?requestpay Bob 9999"); A(not has(w.output(1), "500"), w.output(1))
end)
T("economy/requestpay", "a second requester can't overwrite a pending request", function(new)
    local w = std(new); w.cmd(1, "?requestpay Bob 50"); w.cmd(0, "?requestpay Bob 400")
    A(has(w.output(0), "already has a pending request"), w.output(0))
    w.cmd(2, "?accept"); A(w.wallet(ALICE) == 550 and w.wallet(BOB) == 450, "wrong request paid")
end)
T("economy/requestpay", "same requester can update their own request", function(new)
    local w = std(new); w.cmd(1, "?requestpay Bob 50"); w.cmd(1, "?requestpay Bob 70"); w.cmd(2, "?accept")
    A(w.wallet(ALICE) == 570, "update not applied")
end)
T("economy/requestpay", "requester who left and a stranger took their peer id", function(new)
    local w = std(new); w.cmd(1, "?requestpay Bob 50"); w.leave(1); w.join(1, "76561190000000055", "Alice", false); w.tick(3)
    w.cmd(2, "?accept"); A(w.wallet(BOB) == 500 and (w.wallet("76561190000000055") or 500) == 500, "paid a stranger")
end)
T("economy/requestpay", "pending request from someone who left can be replaced", function(new)
    local w = std(new); w.cmd(1, "?requestpay Bob 50"); w.leave(1); w.cmd(0, "?requestpay Bob 30"); w.cmd(2, "?accept")
    A(w.wallet(BOB) == 470, "stale request blocked a new one")
end)
T("vehicles/settings", "?as is saved across rejoin", function(new)
    local w = std(new); w.cmd(1, "?as"); w.leave(1); w.join(1, ALICE, "Alice", false); w.tick(3); w.cmd(1, "?auth")
    local g = w.spawn(1, 1); w.tick(30)
    A(w.vehicles[w.groups[g].vids[1]].editable == true, "antisteal reset to default after rejoin")
end)
local EQUIP = { 1, 2, 3, 4, 5, 29, 74, 75, 76, 77, 78, 79, 80, 149, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20,
    21, 22, 23, 24, 25, 26, 27, 28, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 72, 73, 81 }
local OUTFIT = { [1] = 1, [2] = 1, [3] = 1, [4] = 1, [5] = 1, [29] = 1, [74] = 1, [75] = 1, [76] = 1, [77] = 1, [78] = 1, [79] = 1, [80] = 1, [149] = 1 }
local WEAPON = { [13] = 1, [14] = 1, [31] = 1, [32] = 1, [33] = 1, [34] = 1, [35] = 1, [36] = 1, [37] = 1, [38] = 1, [39] = 1, [40] = 1, [41] = 1 }
for _, id in ipairs(EQUIP) do
    T("economy/tool", "buy id " .. id, function(new)
        local w = std(new)
        w.cmd(1, "?tool " .. id)
        local AMMO = { [14] = 1, [34] = 1, [36] = 1, [38] = 1, [40] = 1 }
        local price = AMMO[id] and 25 or (OUTFIT[id] and 150 or (WEAPON[id] and 100 or 40))
        A(w.wallet(ALICE) == 500 - price, "charged wrong: " .. tostring(w.wallet(ALICE)))
        local items = w.char(1).items or {}
        local slot = OUTFIT[id] and 10 or 1
        A(items[slot] == id, "item not in slot " .. slot)
    end)
    T("economy/tool", "id " .. id .. " with no free slot is free", function(new)
        local w = std(new, { itemsFail = true })
        w.cmd(1, "?tool " .. id)
        A(w.wallet(ALICE) == 500, "charged for a failed give")
    end)
end
for _, nm in ipairs({ "first aid kit", "diving suit", "Hazmat Suit", "C4 detonator", "diving", "fire_extinguisher", "fire extinguisher", "FIRE_EXTINGUISHER", "pistol", "coal", "ore",
    "ingot", "night_vision_binoculars", "space_suit_exploration", "flaregun_ammo", "c4_detonator" }) do
    T("economy/tool", "buy by name " .. nm, function(new)
        local w = std(new)
        w.cmd(1, "?tool " .. nm)
        A(w.wallet(ALICE) < 500, "name not resolved: " .. w.output(1))
    end)
end
for _, nm in ipairs({ "laser", "999", "-1", "0", "pistolx", "1e999" }) do
    T("economy/tool", "unknown tool " .. nm, function(new)
        local w = std(new)
        w.cmd(1, "?tool " .. nm)
        A(w.wallet(ALICE) == 500 and has(w.output(1), "I don't have anything called"), w.output(1))
    end)
end
T("economy/tool", "?tool list shows names and prices", function(new)
    local w = std(new); w.cmd(1, "?tool"); local out = w.output(1)
    A(has(out, "first aid kit  $40") and has(out, "pistol ammo  $25") and has(out, "diving suit  $150"), out:sub(1, 300))
end)
T("economy/tool", "can't afford", function(new)
    local w = std(new)
    w.cmd(1, "?pay Bob 450")
    w.cmd(1, "?tool 1")
    A(w.wallet(ALICE) == 50 and not (w.char(1).items or {})[10], "bought without money")
end)
T("economy/tool", "fills the first empty slot, then the next", function(new)
    local w = std(new)
    w.cmd(1, "?tool 15"); w.cmd(1, "?tool 16")
    local it = w.char(1).items
    A(it[1] == 15 and it[2] == 16, "slots wrong")
end)

-- cargo: helpers -------------------------------------------------------------------------------
-- The cargo data table exactly as script.lua carries it (between its CARGO_DATA markers).
local DATA = (function()
    local src = assert(io.open(SCRIPT)):read("a")
    local block = src:match("%-%- CARGO_DATA:BEGIN[^\n]*\n(.-)    %-%- CARGO_DATA:END")
    return assert(load("return {" .. block .. "}"))()
end)()
local function placeNamed(name)
    for i, p in ipairs(DATA.PLACES) do if p.name == name then return i, p end end
end
local function placeWith(pred)
    for i, p in ipairs(DATA.PLACES) do if pred(p) then return i, p end end
end
local function vehiclesTagged(w, prefix)
    local out = {}
    for vid, v in pairs(w.vehicles) do
        if v.addon and v.tags:sub(1, #prefix) == prefix then out[#out + 1] = { vid = vid, v = v } end
    end
    table.sort(out, function(a, b) return a.vid < b.vid end)
    return out
end
local function containersOf(w)
    local out = vehiclesTagged(w, "polar_cargo=")
    for _, c in ipairs(vehiclesTagged(w, "polar_air=")) do out[#out + 1] = c end
    table.sort(out, function(a, b) return a.vid < b.vid end)
    return out
end
local function job(w) return w.env.g_savedata.cargo[ALICE] end
-- stand at a place, but 20 m off the end of its platform (not on it: that blocks the slots, as it should)
local function stand(w, peer, p)
    if p.pad then
        local c = p.pad[3]
        w.setPos(peer, c[1] + math.sin(p.pad.yaw) * 20, p.pad.y, c[2] + math.cos(p.pad.yaw) * 20)
    else
        w.setPos(peer, p.x, p.y, p.z)
    end
end
-- drive a vehicle to a world point in honest steps (well under CARGO_MAX_SPEED between checks)
local function driveTo(w, vid, x1, z1)
    local v = w.vehicles[vid]
    if not v then return end
    local x0, z0 = v.pos[13], v.pos[15]
    local steps = math.ceil(math.sqrt((x1 - x0) ^ 2 + (z1 - z0) ^ 2) / 150) + 1
    for i = 1, steps do
        if not w.vehicles[vid] then return end
        w.moveVehicle(vid, x0 + (x1 - x0) * i / steps, 3, z0 + (z1 - z0) * i / steps)
        w.tick(60)
    end
end
local function deliverAll(w)
    local j = job(w)
    if not j then return end
    local d = DATA.PLACES[j.dest]
    for _, c in ipairs(containersOf(w)) do driveTo(w, c.vid, d.x, d.z) end
end
local function km(a, b) return math.sqrt((a.x - b.x) ^ 2 + (a.z - b.z) ^ 2) / 1000 end
-- The addon's files next to script.lua. The vehicle_*.xml creations (25 MB) live only in the
-- server's addon folder, not in the repository: their tests run where they are present.
local ROOT = SCRIPT:match("^(.*[/\\])") or ""
local function asset(name)
    local fh = io.open(ROOT .. name)
    if not fh then return nil end
    local text = fh:read("a")
    fh:close()
    return text
end
local HAVE_VEHICLES = asset("vehicle_46.xml") ~= nil
local HZ = { short = 9, standard = 14, extended = 21, hc = 21 }
local MULT = { short = 1.0, standard = 1.6, extended = 2.2, hc = 2.5 }
local ALL_I, ALL = placeWith(function(p) return p.pad and p.lanes and p.water and p.rail and p.rail.len >= 50 end)
local AIR_I, AIR = placeWith(function(p) return p.air and p.pad and p.region ~= "other" end)

for cid = 46, HAVE_VEHICLES and 53 or 45 do
    T("economy/cargo", "container vehicle_" .. cid .. " is a working Container Preset (8 electric connectors etc.)", function()
        local f = assert(asset("vehicle_" .. cid .. ".xml"), "vehicle_" .. cid .. ".xml missing")
        local function count(d) local n = 0 for _ in f:gmatch('<c d="' .. d .. '"') do n = n + 1 end return n end
        A(count("connector_electric") == 8, "electric connectors: " .. count("connector_electric"))
        A(count("microprocessor") == 1 and f:find('name="Container Controller"', 1, true), "no container controller")
        A(count("button_push") == 4 and count("instrument_display") == 4, "buttons/displays missing")
        A(count("connector_hardpoint_b") == 5 and count("connector_hardpoint_a") == 1, "hardpoints missing")
        A(count("rope_hook") == 4 and count("physics_flooder") == 2, "rope anchors/flooders missing")
        A(count("connector_slider_track") >= 24, "slider rail missing")
        local links = 0 for _ in f:gmatch("<logic_node_link[ >]") do links = links + 1 end
        A(links == 46, "logic links: " .. links)
        A(count("sign_na") > 40, "no logo")
        -- every size is exactly the preset's 2.75 m wide (x -5..5); only the high cube is taller
        for x in f:gmatch('<vp[^/]-x="(-?%d+)"') do A(math.abs(tonumber(x)) <= 5, "wider than 2.75 m: x=" .. x) end
        local ymax = -99
        for y in f:gmatch('<vp[^/]-y="(-?%d+)"') do ymax = math.max(ymax, tonumber(y)) end
        A(ymax == ((cid == 52 or cid == 53) and 11 or 5), "height: top at y=" .. ymax)
        -- every painted sign on a side wall must face out of that side: a sign's painted face is its
        -- local +y, which is the second column of r (identity faces straight up)
        for attrs, vp in f:gmatch('<c d="sign_na"><o ([^>]*)>(<vp[^/]*/>)') do
            local x = tonumber(vp:match('x="(-?%d+)"') or "0")
            if math.abs(x) == 5 then
                local r = attrs:match('r="([^"]*)"') or "1,0,0,0,1,0,0,0,1"
                local v = {}
                for n in r:gmatch("[^,]+") do v[#v + 1] = tonumber(n) end
                A(v[4] == x / 5 and v[5] == 0 and v[6] == 0, "sign at x=" .. x .. " faces " .. v[4] .. "," .. v[5] .. "," .. v[6])
            end
        end
    end)
end
T("economy/cargo", "every size has two liveries in the playlist", function()
    local pl = assert(asset("playlist.xml"), "playlist.xml missing")
    for _, size in ipairs({ "short", "standard", "extended", "hc" }) do
        local n = 0 for _ in pl:gmatch('name="polar_cargo=' .. size .. '"') do n = n + 1 end
        A(n == 2, size .. ": " .. n .. " components")
    end
end)
-- cargo: the data --------------------------------------------------------------------------------
T("economy/cargo", "every place: on Sawyer, Arid or a ?tp island, with something to do, unique name", function()
    local names, tps = {}, 0
    A(#DATA.PLACES >= 60, #DATA.PLACES .. " places")
    for _, p in ipairs(DATA.PLACES) do
        A(not names[p.name], "two places called " .. p.name)
        names[p.name] = true
        A(p.region == "sawyer" or p.region == "arid" or p.region == "other", p.name .. ": region " .. tostring(p.region))
        A(p.pad or p.lanes or p.water or p.rail, p.name .. " can't do anything")
        if p.tp then tps = tps + 1 end
        if p.pad then A(#p.pad == 5, p.name .. ": " .. #p.pad .. " pad slots") end
        if p.lanes then A(#p.lanes == 3 and p.lanes.len >= 16, p.name .. ": lanes") end
    end
    A(tps == 16, tps .. " ?tp places")
    A(ALL and AIR, "no place offers everything / no airfield")
end)
T("economy/cargo", "the ?tp places keep the platforms tools/find_pads.py found (outside the hangar)", function()
    local f = assert(asset("tools/pads.json"), "tools/pads.json missing")
    for id, body in f:gmatch('"(%d+)": (%b{})') do
        local nums = {}
        for v in body:match('"slots": (%b[])'):gmatch("[-%d.]+") do nums[#nums + 1] = tonumber(v) end
        local _, p = placeWith(function(q) return q.tp == tonumber(id) end)
        A(p and p.pad, "?tp place " .. id .. " has no pad")
        A(math.abs(p.pad[1][1] - nums[1]) < 0.01 and math.abs(p.pad[1][2] - nums[3]) < 0.01, "pad moved at ?tp " .. id)
    end
end)
T("economy/cargo", "trailer, barge and train tables: every chain of 1-3 chassis, 4 barges, 3 trains", function()
    local n = 0
    for key, t in pairs(DATA.TRAILERS) do
        n = n + 1
        local parts = {}
        for c in key:gmatch("%a+") do parts[#parts + 1] = c end
        A(#t == #parts, key .. ": " .. #t .. " trailers")
        A(t[1].kingpin == 0 and t[1].front == 5, key .. ": lead trailer layout")
        for i = 2, #t do A(t[i].kingpin < t[i - 1].kingpin, key .. ": trailers out of order") end
    end
    A(n == 14, n .. " trailer chains")
    A(DATA.BARGES[1] and DATA.BARGES[2] and DATA.BARGES[4] and DATA.BARGES[6], "barges")
    A(DATA.WAGONS[1] and DATA.WAGONS[2] and DATA.WAGONS[3], "trains")
end)
for cid = 60, HAVE_VEHICLES and 73 or 59 do
    T("economy/cargo", "trailer vehicle_" .. cid .. ": SIBTaT kingpin, legs, brakes and the SIBTaT electrics on every trailer", function()
        local f = assert(asset("vehicle_" .. cid .. ".xml"), "vehicle_" .. cid .. ".xml missing")
        local function count(d) local n = 0 for _ in f:gmatch('<c d="' .. d .. '"') do n = n + 1 end return n end
        local trailers = select(2, f:gsub("<body ", "")) / 2
        A(count("microprocessor") == 2 * trailers, "controllers: " .. count("microprocessor"))
        A(f:find('name="UCT Trailer"', 1, true) and f:find('name="Simple Trailer Controller"', 1, true), "controller missing")
        A(count("small_light") == 8, "rear lights: " .. count("small_light"))
        A(count("multibody_compact_pivot_robotic_a") == 2 * trailers and count("wheel_advanced_5") >= 4 * trailers, "legs/wheels")
        A(count("wheel_advanced_3") == 0, "small wheels are back")
        -- one kingpin per trailer: an electric connector facing down, its centre 6.32 voxels above the ground
        -- the 5x5 wheels at y = -5 stand on (radius 2.32): 2 above a SIBTaT tractor's fifth wheel (connectors mate 2 apart)
        local kingpins = 0
        for _ in f:gmatch('<c d="connector_electric"><o r="%-1,0,0,0,%-1,0,0,0,1"') do kingpins = kingpins + 1 end
        A(kingpins == trailers, "kingpins: " .. kingpins)
        for y in f:gmatch('<c d="wheel_advanced_5"><o[^>]*><vp[^/]-y="(%-?%d+)"') do A(tonumber(y) >= -5 and tonumber(y) <= -3, "wheel at y=" .. y) end
        for x in f:gmatch('<c d="wheel_advanced_5"><o[^>]*><vp x="(%-?%d+)"') do A(math.abs(tonumber(x)) == 3, "wheel at x=" .. x) end
    end)
end

-- cargo: base at every ?tp place -------------------------------------------------------------------
for zone = 1, 16 do
    T("economy/cargo", "?tp place " .. zone .. ": container on slot 1 of its platform, lined up, paid at the destination", function(new)
        local w = std(new)
        w.setPos(1, sim.zonePos(zone))
        w.cmd(1, "?cargo")
        local j = job(w)
        A(j and j.mode == "base", "no job: " .. w.output(1))
        local _, origin = placeWith(function(q) return q.tp == zone end)
        local c = containersOf(w)[1]
        local s1 = origin.pad[1]
        A(math.abs(c.v.pos[13] - s1[1]) < 0.05 and math.abs(c.v.pos[15] - s1[2]) < 0.05, "not on slot 1")
        A(math.abs(c.v.pos[9] - math.sin(origin.pad.yaw)) < 1e-6 and math.abs(c.v.pos[11] - math.cos(origin.pad.yaw)) < 1e-6,
            "not lined up with the platform")
        A(c.v.invulnerable == true, "container can be shot up")
        local dest = DATA.PLACES[j.dest]
        A(km(origin, dest) >= 2 and dest.pad, "bad destination " .. dest.name)
        local size = c.v.tags:match("=(%w+)")
        local pay = j.containers[c.vid].payout
        A(pay == math.min(2500, math.floor((20 + km(origin, dest) * 15) * MULT[size])), "payout " .. pay)
        A(w.mapObjects[900008] and w.mapObjects[900008].vid == c.vid and w.mapObjects[900013].radius == 40, "markers")
        deliverAll(w)
        A(w.wallet(ALICE) == 500 + pay and not job(w) and not w.vehicles[c.vid], "not paid / not cleaned up")
    end)
end

-- cargo: each mode at a place that offers everything ----------------------------------------------
T("economy/cargo", "?cargo triple truck extended standard short: one pre-coupled B-train, boxes on the right trailers' front locks", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo triple truck extended standard short")
    local j = job(w)
    A(j and j.mode == "truck" and #j.carriers == 1, "no truck job: " .. w.output(1))
    local tr = vehiclesTagged(w, "polar_trailer=")
    A(#tr == 1 and tr[1].v.tags == "polar_trailer=ext-std-std", "trailer set: " .. tostring(tr[1] and tr[1].v.tags))
    local chain, t = DATA.TRAILERS["ext-std-std"], tr[1].v.pos
    local boxes = containersOf(w)
    A(#boxes == 3, #boxes .. " containers")
    local want = { "extended", "standard", "short" }
    for i, b in ipairs(boxes) do
        A(b.v.tags == "polar_cargo=" .. want[i], "container " .. i .. " is " .. b.v.tags)
        -- distance along the set from the kingpin (trailer +z) to the container centre, in voxels
        local along = ((b.v.pos[13] - t[13]) * t[9] + (b.v.pos[15] - t[15]) * t[11]) / 0.25
        A(math.abs(along - (chain[i].front - HZ[want[i]])) < 0.01, "container " .. i .. " not on its trailer: " .. along)
        A(math.abs((b.v.pos[14] - t[14]) / 0.25 - 6 - chain[i].lift) < 0.01, "container " .. i .. " not resting on its locks")
    end
    A(has(w.output(1), "SIBTaT") and has(w.output(1), "already coupled"), w.output(1))
end)
T("economy/cargo", "truck: the set faces the open ground of its lane and fits inside it", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo double truck extended extended")
    local t = vehiclesTagged(w, "polar_trailer=")[1].v.pos
    local L = ALL.lanes
    A(math.abs(t[9] - math.sin(L.yaw)) < 1e-6 and math.abs(t[11] - math.cos(L.yaw)) < 1e-6, "set not lined up with the lane")
    local lengthM = (5 - DATA.TRAILERS["ext-ext"].rear) * 0.25
    A(lengthM <= L.len, "set longer than the lane")
end)
T("economy/cargo", "ship: containers locked onto a barge sized for them, floating at the quay", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo double ship 40 20")
    local b = vehiclesTagged(w, "polar_barge=")
    A(#b == 1 and b[1].v.tags == "polar_barge=4", "barge: " .. tostring(b[1] and b[1].v.tags) .. " " .. w.output(1))
    A(math.abs(b[1].v.pos[14] - 0.3) < 0.01, "barge not at the waterline")
    A(#containersOf(w) == 2 and job(w).mode == "ship", "containers")
    local d = DATA.PLACES[job(w).dest]
    A(d.water, "ship destination without water: " .. d.name)
end)
T("economy/cargo", "train: coupled flatcars on the straight track, destination on the same island's rails", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo triple train")
    local t = vehiclesTagged(w, "polar_wagon=")
    A(#t == 1 and t[1].v.tags == "polar_wagon=3", "train: " .. w.output(1))
    A(math.abs(t[1].v.pos[14] - (ALL.rail.y + 1.73)) < 0.01, "train not above the rail")
    local d = DATA.PLACES[job(w).dest]
    A(d.rail and d.island == ALL.island, "train destination " .. d.name)
end)
T("economy/cargo", "plane: light air-freight boxes, airfield to airfield only", function(new)
    local w = std(new); stand(w, 1, AIR); w.cmd(1, "?cargo plane 20")
    local c = containersOf(w)
    A(#c == 1 and c[1].v.tags == "polar_air=standard", "air box: " .. w.output(1))
    A(DATA.PLACES[job(w).dest].air, "plane destination isn't an airfield")
    local _, ground = placeWith(function(p) return not p.air and p.pad and p.region ~= "other" end)
    local w2 = std(new); stand(w2, 1, ground); w2.cmd(1, "?cargo plane")
    A(has(w2.output(1), "airfield") and #containersOf(w2) == 0, w2.output(1))
end)
T("economy/cargo", "truck destinations stay on the island", function(new)
    for _ = 1, 10 do
        local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo truck")
        A(DATA.PLACES[job(w).dest].island == ALL.island, "truck sent off the island")
    end
end)
T("economy/cargo", "a place without truck lanes / water / rails says so", function(new)
    local _, dry = placeWith(function(p) return not p.water and p.pad and p.lanes end)
    local w = std(new); stand(w, 1, dry); w.cmd(1, "?cargo ship")
    A(has(w.output(1), "doesn't do barge cargo") and #containersOf(w) == 0, w.output(1))
end)

-- cargo: parsing -------------------------------------------------------------------------------------
for _, case in ipairs({
    { "?cargo", "base", 1 }, { "?cargo 40", "base", 1 }, { "?cargo double", "base", 2 }, { "?cargo triple base 10 20 40", "base", 3 },
    { "?cargo truck", "truck", 1 }, { "?cargo truck double 20 40", "truck", 2 }, { "?cargo 40 20 double truck", "truck", 2 },
    { "?cargo ship", "ship", 1 }, { "?cargo boat triple", "ship", 3 }, { "?cargo train double 40 40", "train", 2 },
}) do
    T("economy/cargo", "parses \"" .. case[1] .. "\"", function(new)
        local w = std(new); stand(w, 1, ALL); w.cmd(1, case[1])
        local j = job(w)
        A(j and j.mode == case[2] and #containersOf(w) == case[3], w.output(1))
    end)
end
for _, case in ipairs({ { "?cargo double 40 20 10", "sizes for 2" }, { "?cargo flying", "don't know" },
    { "?cargo route train", "ship or plane" } }) do
    T("economy/cargo", "rejects \"" .. case[1] .. "\"", function(new)
        local w = std(new); stand(w, 1, ALL); w.cmd(1, case[1])
        A(has(w.output(1), case[2]) and not job(w) and #containersOf(w) == 0, w.output(1))
    end)
end

-- cargo: never spawn into anything --------------------------------------------------------------------
T("economy/cargo", "a vehicle parked in the truck lanes blocks them; nothing spawns into it", function(new)
    local w = std(new)
    for k = 1, 3 do
        local l = ALL.lanes[k]
        w.setPos(2, l[1], ALL.lanes.y, l[2]); local g = w.spawn(2, 1); w.tick(5)
        w.vehicles[w.groups[g].vids[1]].pos = sim.translation(l[1], ALL.lanes.y + 1, l[2])
    end
    w.setPos(2, 0, 0, 0)
    stand(w, 1, ALL); w.cmd(1, "?cargo truck")
    A(has(w.output(1), "blocked") and has(w.output(1), "a vehicle") and #containersOf(w) == 0 and not job(w), w.output(1))
end)
T("economy/cargo", "every body of a creation counts, not just its first", function(new)
    local w = std(new)
    local s = ALL.pad[1]
    w.setPos(2, 0, 0, 0); local g = w.spawn(2, 3); w.tick(5)
    -- body 1 far away, body 3 right on slot 1
    w.vehicles[w.groups[g].vids[3]].pos = sim.translation(s[1], ALL.pad.y + 1, s[2])
    for k = 2, 5 do
        local sk = ALL.pad[k]
        w.setPos(3, sk[1], ALL.pad.y, sk[2]); local g2 = w.spawn(3, 1); w.tick(5)
        w.vehicles[w.groups[g2].vids[1]].pos = sim.translation(sk[1], ALL.pad.y + 1, sk[2])
    end
    w.setPos(3, 0, 0, 0)
    stand(w, 1, ALL); w.cmd(1, "?cargo")
    A(#containersOf(w) == 0 and has(w.output(1), "in the way"), "spawned into a creation: " .. w.output(1))
end)
T("economy/cargo", "someone standing on the platform keeps that slot empty", function(new)
    local w = std(new)
    local s = ALL.pad[1]
    w.setPos(2, s[1], ALL.pad.y, s[2])
    stand(w, 1, ALL); w.cmd(1, "?cargo")
    local c = containersOf(w)[1]
    A(c and (math.abs(c.v.pos[13] - s[1]) > 1 or math.abs(c.v.pos[15] - s[2]) > 1), "spawned on top of someone")
end)
T("economy/cargo", "a barge already at the quay blocks the next one", function(new)
    local w = std(new)
    stand(w, 1, ALL); w.cmd(1, "?cargo ship 20")
    stand(w, 2, ALL); w.cmd(2, "?cargo ship 20")
    A(has(w.output(2), "isn't clear") and #vehiclesTagged(w, "polar_barge=") == 1, w.output(2))
end)
T("economy/cargo", "a trailer set already in a lane: the next set takes another lane", function(new)
    local w = std(new)
    stand(w, 1, ALL); w.cmd(1, "?cargo truck 40")
    stand(w, 2, ALL); w.cmd(2, "?cargo truck 40")
    local tr = vehiclesTagged(w, "polar_trailer=")
    A(#tr == 2, "second set refused: " .. w.output(2))
    local d = math.sqrt((tr[1].v.pos[13] - tr[2].v.pos[13]) ^ 2 + (tr[1].v.pos[15] - tr[2].v.pos[15]) ^ 2)
    A(d > 3, "two sets in the same lane")
end)

-- cargo: route (truck -> ship/plane -> truck) -----------------------------------------------------------
for _, via in ipairs({ "ship", "plane" }) do
    T("economy/cargo", "route via " .. via .. ": three legs, the next carrier waits at each stop, paid at the end", function(new)
        local w = std(new)
        local _, start = placeWith(function(p)
            if not p.lanes or p.region == "other" then return false end
            for _, q in ipairs(DATA.PLACES) do
                if q.island == p.island and q ~= p and (via == "ship" and q.water or via == "plane" and q.air and q.pad) then return true end
            end
        end)
        stand(w, 1, start); w.cmd(1, "?cargo route " .. via .. " 20")
        local j = job(w)
        A(j and j.legs and #j.legs == 3 and j.leg == 1 and j.mode == "truck", "no route: " .. w.output(1))
        local hubA, hubB, final = DATA.PLACES[j.legs[1].dest], DATA.PLACES[j.legs[2].dest], DATA.PLACES[j.legs[3].dest]
        A(hubA.island == start.island and hubB.island ~= hubA.island and final.island == hubB.island, "islands wrong")
        local pay = j.containers[containersOf(w)[1].vid].payout
        deliverAll(w)
        j = job(w)
        A(j and j.leg == 2 and j.mode == via and w.wallet(ALICE) == 500, "leg 1 didn't hand over")
        if via == "ship" then A(#vehiclesTagged(w, "polar_barge=") == 1, "no barge waiting at " .. hubA.name) end
        deliverAll(w)
        j = job(w)
        A(j and j.leg == 3 and j.mode == "truck", "leg 2 didn't hand over")
        deliverAll(w)
        A(not job(w) and w.wallet(ALICE) == 500 + pay, "route not paid")
        A(#vehiclesTagged(w, "polar_trailer=") == 0 and #vehiclesTagged(w, "polar_barge=") == 0, "carriers left behind")
    end)
end

-- cargo: lifecycle ------------------------------------------------------------------------------------
T("economy/cargo", "?cargo cancel removes containers, trailers and markers", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo double truck 40 20")
    w.cmd(1, "?cargo cancel")
    A(#containersOf(w) == 0 and #vehiclesTagged(w, "polar_trailer=") == 0 and not job(w), "leftovers")
    for id = 900008, 900014 do A(not w.mapObjects[id] and not w.mapLines[id], "marker " .. id .. " left") end
end)
T("economy/cargo", "the carrier goes when the last container is delivered", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo ship 20")
    deliverAll(w)
    A(not job(w) and #vehiclesTagged(w, "polar_barge=") == 0, "barge left behind")
end)
T("economy/cargo", "leaving ends the job and clears everything it spawned", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo triple train")
    w.leave(1); w.tick(5)
    A(#containersOf(w) == 0 and #vehiclesTagged(w, "polar_wagon=") == 0, "left behind")
end)
T("economy/cargo", "script reload keeps the job, its carriers and markers; it still pays", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo truck 20")
    local pay = job(w).containers[containersOf(w)[1].vid].payout
    w.call("onCreate", false); w.tick(5)
    A(job(w) and #job(w).carriers == 1 and w.mapObjects[900008], "lost in reload")
    deliverAll(w)
    A(w.wallet(ALICE) == 500 + pay and #vehiclesTagged(w, "polar_trailer=") == 0, "not paid / trailers left")
end)
T("economy/cargo", "server restart ends jobs; an old-format job is cleared, not crashed on", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo")
    local w2 = new({ savedata = w.env.g_savedata })
    A(not next(w2.env.g_savedata.cargo) and #w2.errors == 0, "job kept")
    local w3 = new({ savedata = { cargo = { [ALICE] = { size = "small", vid = 77, dest = 3, payout = 10 } } } })
    w3.join(1, ALICE, "Alice"); w3.call("onCreate", false); w3.tick(70)
    A(#w3.errors == 0 and not next(w3.env.g_savedata.cargo), "old job: " .. tostring(w3.errors[1]))
end)
T("economy/cargo", "up to 5 base containers on one job; the sixth is refused", function(new)
    local w = std(new); stand(w, 1, ALL)
    w.cmd(1, "?cargo triple"); w.cmd(1, "?cargo double")
    A(#containersOf(w) == 5, #containersOf(w) .. " containers: " .. w.output(1))
    w.cmd(1, "?cargo"); A(has(w.output(1), "already got 5"), w.output(1))
end)
T("economy/cargo", "a truck job can't be topped up; cooldown between jobs", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo truck")
    w.cmd(1, "?cargo truck"); A(has(w.output(1), "already on a job"), w.output(1))
    w.cmd(1, "?cargo cancel"); w.cmd(1, "?cargo"); A(has(w.output(1), "Take a breather"), w.output(1))
end)
T("economy/cargo", "teleported container doesn't pay; a destroyed one ends only its own part", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo double")
    local c = containersOf(w); local d = DATA.PLACES[job(w).dest]
    w.call("onVehicleTeleport", c[1].vid, 1, d.x, 3, d.z); w.moveVehicle(c[1].vid, d.x, 3, d.z); w.tick(120)
    A(w.wallet(ALICE) == 500, "teleport paid")
    w.env.server.despawnVehicle(c[2].vid)
    A(job(w) and has(w.output(1), "gone"), "job ended early")
end)
T("economy/cargo", "not at a cargo place: nothing spawns; ?cargo places lists the closest", function(new)
    local w = std(new); w.setPos(1, 500, 0, 0); w.cmd(1, "?cargo")
    A(has(w.output(1), "Cargo starts at a cargo place") and #containersOf(w) == 0, w.output(1))
    w.cmd(1, "?cargo places"); A(has(w.output(1), "Closest cargo places"), w.output(1))
end)
T("economy/cargo", "spawn failure: nothing changes, no cooldown", function(new)
    local w = std(new, { addonSpawnFails = true }); stand(w, 1, ALL); w.cmd(1, "?cargo truck")
    A(has(w.output(1), "wouldn't spawn") and not job(w), w.output(1))
end)
T("economy/cargo", "containers and carriers are invisible to the vehicle tracker", function(new)
    local w = std(new); stand(w, 1, ALL); w.cmd(1, "?cargo truck 20")
    A(not next(w.env.g_savedata.groups), "tracked as someone's group")
end)
T("economy/cargo", "server-wide cap on containers", function(new)
    local w = std(new)
    for peer = 5, 13 do w.join(peer, tostring(76561198000000000 + peer), "P" .. peer); w.cmd(peer, "?noworkshop") end
    local made = 0
    for _, peer in ipairs({ 5, 6, 7, 8, 9, 10, 11, 12, 13 }) do
        local _, p = placeWith(function(q) return q.pad and q.tp == peer end)
        if p then stand(w, peer, p); w.cmd(peer, "?cargo triple"); made = made + #vehiclesTagged(w, "polar_cargo=") end
    end
    A(#containersOf(w) <= 30, "cap broken")
end)
T("economy/cargo", "map without zones", function(new)
    local w = std(new, { noZones = true }); w.cmd(1, "?cargo"); w.cmd(1, "?deliver"); w.cmd(1, "?cargo status"); w.cmd(1, "?tp 3")
end)
T("economy/tool", "outfit you already wear is free", function(new)
    local w = std(new); w.cmd(1, "?tool 1"); w.cmd(1, "?tool 1"); A(w.wallet(ALICE) == 350, "charged twice")
end)
T("economy/tool", "locked mid-fight with pvp on", function(new)
    local w = std(new); w.cmd(1, "?pvp"); w.tick(40); w.char(1).hp = 20; w.cmd(1, "?tool 11")
    A(w.wallet(ALICE) == 500 and has(w.output(1), "opens up again"), w.output(1))
end)

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 3. VEHICLES: limit, ?c, ?r, ?f, ?vtp, ?goto, settings
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
for limit = 1, 10 do
    for extra = 0, 3 do
        T("vehicles/limit", "global " .. limit .. ", spawn " .. (limit + extra), function(new)
            local w = std(new)
            w.cmd(0, "?setlimit " .. limit)
            w.tick(30)
            local ids = {}
            for i = 1, limit + extra do ids[i] = w.spawn(1, 1, { voxels = 100 }); w.tick(3) end
            w.tick(60)
            A(w.groupCount(1) == limit, "owns " .. w.groupCount(1) .. " with limit " .. limit)
            for i = extra + 1, limit + extra do A(w.exists(ids[i]), "newest creation " .. i .. " was removed") end
        end)
    end
end
for limit = 1, 5 do
    T("vehicles/limit", "per-player limit " .. limit .. " overrides global", function(new)
        local w = std(new)
        w.cmd(0, "?setlimit 1")
        w.cmd(0, "?setlimit Alice " .. limit)
        for _ = 1, 6 do w.spawn(1, 1); w.tick(3) end
        for _ = 1, 3 do w.spawn(2, 1); w.tick(3) end
        w.tick(60)
        A(w.groupCount(1) == limit and w.groupCount(2) == 1, w.groupCount(1) .. "/" .. w.groupCount(2))
    end)
end
for _, v in ipairs({ "0", "-3", "abc", "11", "1e999" }) do
    T("vehicles/limit", "?setlimit " .. v, function(new)
        local w = std(new); w.cmd(0, "?setlimit " .. v); w.tick(30)
        for _ = 1, 12 do w.spawn(1, 1); w.tick(2) end
        w.tick(60)
        A(w.groupCount(1) >= 1 and w.groupCount(1) <= 10, "count " .. w.groupCount(1))
    end)
end
local CCASES = {
    { "?c removes the oldest", function(w, a, b) w.cmd(1, "?c") return not w.exists(a) and w.exists(b) end },
    { "?c <id>", function(w, a, b) w.cmd(1, "?c " .. b) return w.exists(a) and not w.exists(b) end },
    { "?c all", function(w, a, b) w.cmd(1, "?c all") return w.groupCount(1) == 0 end },
    { "?cleanup a", function(w, a, b) w.cmd(1, "?cleanup a") return w.groupCount(1) == 0 end },
    { "?c on someone else's id", function(w, a, b, o) w.cmd(1, "?c " .. o) return w.exists(o) end },
    { "?c bad id", function(w, a, b) w.cmd(1, "?c 999") return w.exists(a) and w.exists(b) end },
    { "?c text", function(w, a, b) w.cmd(1, "?c zz") return w.exists(a) and w.exists(b) end },
    { "?c twice", function(w, a, b) w.cmd(1, "?c"); w.cmd(1, "?c") return w.groupCount(1) == 0 end },
    { "?c three times", function(w, a, b) w.cmd(1, "?c"); w.cmd(1, "?c"); w.cmd(1, "?c") return w.groupCount(1) == 0 end },
}
for _, c in ipairs(CCASES) do
    T("vehicles/?c", c[1], function(new)
        local w = std(new)
        local a = w.spawn(1, 2); w.tick(5)
        local b = w.spawn(1, 1); w.tick(5)
        local o = w.spawn(2, 1); w.tick(5)
        A(c[2](w, a, b, o), "wrong result")
        A(w.exists(o), "other player's creation touched")
    end)
end
for _, c in ipairs({ "?r", "?f", "?vtp", "?goto" }) do
    for _, arg in ipairs({ "", " 1", " 2", " 99", " x" }) do
        T("vehicles/" .. c, c .. arg, function(new)
            local w = std(new)
            w.spawn(1, 2); w.spawn(2, 1); w.tick(30)
            w.cmd(1, c .. arg); w.tick(120)
            A(w.exists(2), "touched another player's creation")
        end)
    end
end
T("vehicles/?c", "?c tells the owner and doesn't toast every other player", function(new)
    local w = std(new); local g = w.spawn(1, 1); w.tick(5); local n0 = #w.notifies
    w.cmd(1, "?c"); A(has(w.output(1), "Put away vehicle #" .. g), w.output(1))
    for i = n0 + 1, #w.notifies do A(w.notifies[i].peer == 1, "toast sent to peer " .. tostring(w.notifies[i].peer)) end
end)
T("vehicles/?r", "repairs every body of every owned creation", function(new)
    local w = std(new); w.spawn(1, 3); w.spawn(1, 2); w.tick(30)
    w.cmd(1, "?r")
    local n = 0
    for _, v in pairs(w.vehicles) do n = n + (v.repaired or 0) end
    A(n == 5, "repaired " .. n)
end)
T("vehicles/?vtp", "moves the creation to the player", function(new)
    local w = std(new); local g = w.spawn(1, 2); w.tick(30)
    w.setPos(1, 5000, 0, 5000); w.cmd(1, "?vtp"); w.tick(60)
    local v = w.vehicles[w.groups[g].vids[1]]
    A(math.abs(v.pos[13] - 5000) < 20 and math.abs(v.pos[15] - 5000) < 20, "not moved")
end)
T("vehicles/?goto", "seats the player in the pilot seat", function(new)
    local w = std(new); w.spawn(1, 1, { seats = { "Passenger", "Pilot Seat" } }); w.tick(30)
    w.cmd(1, "?goto")
    A(w.char(1).seatName == "Pilot Seat", "seat " .. tostring(w.char(1).seatName))
end)
T("vehicles/?goto", "skips an occupied main seat", function(new)
    local w = std(new); w.spawn(1, 1, { seats = { "Passenger", "Pilot Seat" }, occupied = { ["Pilot Seat"] = 7 } }); w.tick(30)
    w.cmd(1, "?goto")
    A(w.char(1).seatName == "Passenger", "seat " .. tostring(w.char(1).seatName))
end)
for _, flag in ipairs({ "?as", "?pvp" }) do
    T("vehicles/settings", flag .. " applies to every body", function(new)
        local w = std(new); local g = w.spawn(1, 3); w.tick(30)
        w.cmd(1, flag); w.tick(30)
        for _, vid in ipairs(w.groups[g].vids) do
            local v = w.vehicles[vid]
            if flag == "?as" then A(v.editable == true, "antisteal not turned off") else A(v.invulnerable == false, "pvp not on") end
        end
    end)
end
T("vehicles/settings", "?pvp is saved across rejoin", function(new)
    local w = std(new); w.cmd(1, "?pvp"); w.leave(1); w.join(1, ALICE, "Alice", false); w.tick(5)
    A(w.env.g_savedata.pvp[ALICE] == true, "pvp not saved")
end)

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 4. MODERATION / RANK PROTECTION
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local MOD = {
    { "?warn", function(w, t, s) return (w.env.g_savedata.warns[s] or 0) > 0 end },
    { "?kill", function(w, t) w.tick(2); local o = w.char(t); return o ~= nil and o.dead == true end },
    { "?ban", function(w, t, s) return w.env.g_savedata.bans[s] == true and w.kicked[t] == true end },
    { "?freeze", function(w) return has(w.lastOut, "is frozen in place") end },
    { "?hold", function(w) return has(w.lastOut, "Now holding") end },
    { "?crash", function(w, t) local x = w.pos(t); return x ~= x end },
    { "?revoke", function(w) return has(w.lastOut, "can't build until") end },
    { "?despawn", function(w, t) return w.groupCount(t) == 0 end },
}
local TARGETS = { player = { 2, BOB }, admin = { 3, CARL }, owner = { 0, OWNER } }
for _, m in ipairs(MOD) do
    for _, caller in ipairs({ "player", "admin", "owner" }) do
        for _, target in ipairs({ "player", "admin", "owner" }) do
            if caller ~= target or caller == "player" then
                T("moderation", caller .. " " .. m[1] .. " " .. target, function(new)
                    local w = std(new)
                    local cp = caller == "player" and 1 or RANKPEER[caller]
                    local tp, ts = TARGETS[target][1], TARGETS[target][2]
                    w.spawn(tp, 1); w.tick(10)
                    w.cmd(cp, m[1] .. " " .. w.players[tp].name .. " test")
                    w.lastOut = w.output(cp)
                    local did = m[2](w, tp, ts)
                    local should = allowed(caller, "admin") and LEVEL[caller] > LEVEL[target]
                    A(did == should, (should and "should have happened" or "must not happen") .. "; output: " .. w.lastOut)
                end)
            end
        end
    end
end
for n = 1, 9 do
    T("moderation/escalation", n .. " warnings", function(new)
        local w = std(new)
        for _ = 1, n do
            if not w.players[2] then w.join(2, BOB, "Bob", false); w.tick(2) end
            w.cmd(0, "?warn Bob x"); w.tick(3)
        end
        local kicks = w.env.g_savedata.kicks[BOB] or 0
        A(kicks == math.floor(n / 3), "kicks " .. kicks)
        if n >= 9 then A(w.env.g_savedata.bans[BOB] == true, "not banned after 3 kicks") end
    end)
end
T("moderation", "ban survives a script reload without the relay", function(new)
    local w = std(new); w.cmd(0, "?ban Bob x"); w.tick(5); w.call("onCreate", false); w.tick(5)
    w.join(2, BOB, "Bob", false); w.tick(5); A(w.players[2] == nil, "ban lost on reload")
end)
T("moderation", "?unban fully lifts a ban, including for someone banned while online", function(new)
    local w = std(new); w.cmd(0, "?ban Bob x"); w.tick(5); w.cmd(0, "?unban " .. BOB)
    w.join(2, BOB, "Bob", false); w.tick(5); A(w.players[2] ~= nil, "still blocked")
end)
for _, c in ipairs({ { "?warn Bob", "spamming the chat over and over again", BOB }, { "?ban Bob", "griefing three bases in a row", BOB } }) do
    T("moderation", c[1] .. " keeps the whole multi-word reason", function(new)
        local w = std(new); local a = #w.announces; w.cmd(0, c[1] .. " " .. c[2]); w.tick(3)
        local found = false
        for i = a + 1, #w.announces do if has(tostring(w.announces[i].msg), c[2]) then found = true end end
        A(found, "reason was cut")
    end)
end
T("moderation", "?msg sends the whole message", function(new)
    local w = std(new); local a = #w.announces; w.cmd(0, "?msg Alice please come to the hangar now")
    local found = false
    for i = a + 1, #w.announces do if w.announces[i].peer == 1 and has(tostring(w.announces[i].msg), "please come to the hangar now") then found = true end end
    A(found, "message was cut")
end)
T("moderation", "?announce sends the whole message", function(new)
    local w = std(new); local a = #w.announces; w.cmd(0, "?announce server restarts in five minutes, save your work")
    local found = false
    for i = a + 1, #w.announces do if has(tostring(w.announces[i].msg), "save your work") then found = true end end
    A(found, "announcement was cut")
end)
T("moderation", "banned player is rejected on rejoin", function(new)
    local w = std(new); w.cmd(0, "?ban Bob x"); w.tick(5)
    A(w.players[2] == nil, "still connected")
    w.join(2, BOB, "Bob", false); w.tick(5)
    A(w.players[2] == nil, "banned player got back in")
end)
T("moderation", "?ban by steam id of an offline player", function(new)
    local w = std(new); w.cmd(0, "?ban 76561190000000099 x"); w.join(7, "76561190000000099", "Eve", false); w.tick(5)
    A(w.players[7] == nil, "offline ban not enforced")
end)
T("moderation", "?unban lets them back", function(new)
    local w = std(new); w.cmd(0, "?ban Bob x"); w.tick(5); w.cmd(0, "?unban " .. BOB)
    w.join(2, BOB, "Bob", false); w.tick(5)
    A(w.players[2] ~= nil, "still banned")
end)
T("moderation", "?revoke then ?auth", function(new)
    local w = std(new); w.spawn(1, 1); w.cmd(0, "?revoke Alice"); w.tick(3)
    A(w.groupCount(1) == 0 and not w.players[1].auth, "revoke incomplete")
    w.cmd(1, "?noworkshop"); A(not w.players[1].auth, "?noworkshop must refuse after revoke")
    w.cmd(1, "?auth"); A(w.players[1].auth, "?auth failed")
end)
T("moderation", "?auth before ever being revoked refuses", function(new)
    local w = std(new); w.cmd(4, "?auth"); A(not w.players[4].auth, "?auth worked for a new player")
    w.cmd(4, "?noworkshop"); A(w.players[4].auth, "?noworkshop failed")
end)
T("moderation", "workshop creation warns and is removed", function(new)
    local w = std(new); local g = w.spawn(1, 2, { authors = { { steam_id = 123 } } }); w.tick(5)
    A(not w.exists(g) and (w.env.g_savedata.warns[ALICE] or 0) == 1, "workshop not caught")
end)
local WS = { authors = { { steam_id = 123 } } }
T("workshop", "off by default: workshop vehicle is removed", function(new)
    local w = std(new); local g = w.spawn(1, 1, WS); w.tick(5); A(not w.exists(g), "workshop allowed by default")
end)
T("workshop", "?workshop on allows it for everyone", function(new)
    local w = std(new); w.cmd(0, "?workshop on")
    local g1 = w.spawn(1, 1, WS); local g2 = w.spawn(2, 1, { madeBy = "Someone" }); w.tick(5)
    A(w.exists(g1) and w.exists(g2), "still blocked")
    A((w.env.g_savedata.warns[ALICE] or 0) == 0, "warned while allowed")
end)
T("workshop", "?workshop off bans it again", function(new)
    local w = std(new); w.cmd(0, "?workshop on"); w.cmd(0, "?workshop off"); local g = w.spawn(1, 1, WS); w.tick(5)
    A(not w.exists(g), "still allowed")
end)
T("workshop", "exception for one player only", function(new)
    local w = std(new); w.cmd(0, "?workshop Alice on")
    local g1 = w.spawn(1, 1, WS); local g2 = w.spawn(2, 1, WS); w.tick(5)
    A(w.exists(g1) and not w.exists(g2), "exception wrong: alice " .. tostring(w.exists(g1)) .. " bob " .. tostring(w.exists(g2)))
end)
T("workshop", "?workshop <player> toggles", function(new)
    local w = std(new); w.cmd(0, "?workshop Alice"); w.cmd(0, "?workshop Alice"); local g = w.spawn(1, 1, WS); w.tick(5)
    A(not w.exists(g), "toggle twice should end off")
end)
T("workshop", "exception by steam id for an offline player", function(new)
    local w = std(new); w.cmd(0, "?workshop 76561190000000088 on"); w.join(8, "76561190000000088", "Gus", false)
    w.tick(3); w.cmd(8, "?noworkshop"); local g = w.spawn(8, 1, WS); w.tick(5)
    A(w.exists(g), "offline exception ignored")
end)
T("workshop", "setting and exceptions survive a restart", function(new)
    local w = std(new); w.cmd(0, "?workshop Alice on"); w.cmd(0, "?workshop on"); w.tick(3)
    local w2 = new({ savedata = w.env.g_savedata }); w2.join(2, BOB, "Bob", false); w2.join(0, OWNER, "Owner", true); w2.tick(5)
    w2.cmd(0, "?workshop"); A(has(w2.output(0), "allowed for everyone") and has(w2.output(0), ALICE), w2.output(0))
end)
T("workshop", "players can't use ?workshop", function(new)
    local w = std(new); w.cmd(1, "?workshop on"); local g = w.spawn(2, 1, WS); w.tick(5); A(not w.exists(g), "player enabled workshop")
end)
T("workshop", "status, bad args and unknown player don't break anything", function(new)
    local w = std(new); w.cmd(0, "?workshop"); A(has(w.output(0), "off for everyone"), w.output(0))
    w.cmd(0, "?workshop Zed on"); A(has(w.output(0), "can't find anyone"), w.output(0))
    w.cmd(0, "?workshop Alice maybe"); A(has(w.output(0), "Usage"), w.output(0))
    w.cmd(0, "?workshop 1e999"); A(has(w.output(0), "can't find anyone"), w.output(0))
end)
T("workshop", "panel and rules follow the setting", function(new)
    local w = std(new); w.cmd(0, "?workshop Alice on"); w.tick(40)
    A(has(w.popups["1:9001"].text, "Workshop allowed") and has(w.popups["2:9001"].text, "No workshop"), "panel text wrong")
    w.cmd(0, "?workshop on"); w.cmd(1, "?rules"); A(has(w.output(1), "allowed right now"), w.output(1))
end)
T("moderation", "own workshop upload is allowed", function(new)
    local w = std(new); local g = w.spawn(1, 1, { authors = { { steam_id = tonumber(ALICE) } } }); w.tick(5)
    A(w.exists(g), "own upload removed")
end)
T("moderation", "made-by tag of someone else", function(new)
    local w = std(new); local g = w.spawn(1, 1, { madeBy = "Bob" }); w.tick(5)
    A(not w.exists(g), "made-by not caught")
end)
T("moderation", "made-by tag of yourself", function(new)
    local w = std(new); local g = w.spawn(1, 1, { madeBy = "Alice" }); w.tick(5)
    A(w.exists(g), "own made-by tag removed")
end)
for _, peer in ipairs({ 1, 2 }) do
    T("moderation", "freeze holds position, unfreeze releases (peer " .. peer .. ")", function(new)
        local w = std(new); w.setPos(peer, 100, 0, 100); w.cmd(0, "?freeze " .. w.players[peer].name)
        w.setPos(peer, 900, 0, 900); w.tick(5)
        A(w.pos(peer) == 100, "not held")
        w.cmd(0, "?unfreeze " .. w.players[peer].name); w.setPos(peer, 900, 0, 900); w.tick(5)
        A(w.pos(peer) == 900, "still frozen")
    end)
end
T("moderation", "hold releases when the holder leaves", function(new)
    local w = std(new); w.cmd(0, "?hold Alice"); w.tick(5); w.leave(0); w.setPos(1, 777, 0, 0); w.tick(10)
    A(w.pos(1) == 777, "still held by a player who left")
end)

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 5. TELEPORT
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
for _, a in ipairs({ "0", "1", "2", "8", "15", "16", "17", "-1", "abc", "1.5", "1e999", "" }) do
    T("teleport", "?tp " .. a, function(new)
        local w = std(new)
        w.cmd(4, "?tp " .. a); w.tick(30)
        local n = tonumber(a)
        local valid = n and n >= 1 and n <= 16 and n == math.floor(n)
        local x = w.pos(4)
        if valid then A(x == sim.ZONES[n][1], "not teleported: x=" .. tostring(x)) else A(x == 40, "teleported on bad input") end
    end)
end
T("teleport", "?tp seats you in your own vehicle parked there", function(new)
    local w = std(new); w.setPos(1, sim.zonePos(3)); w.spawn(1, 1); w.tick(10); w.setPos(1, 0, 0, 0)
    w.cmd(1, "?tp 3"); w.tick(30)
    A(w.char(1).seatName ~= nil, "not seated on arrival")
end)
for _, c in ipairs({ "?tpp Alice", "?bring Alice", "?tpp Zed", "?bring Zed", "?tpp al", "?bring 1" }) do
    T("teleport", c, function(new)
        local w = std(new); w.setPos(1, 4321, 0, 0); w.cmd(0, c); w.tick(30)
        if c == "?tpp Alice" then A(w.pos(0) == 4321, "tpp failed") end
        if c == "?bring Alice" or c == "?bring 1" then A(w.pos(1) == 0, "bring failed") end
    end)
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 6. ANTILAG
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local function lagWorld(new)
    local w = std(new)
    local big = w.spawn(1, 1, { voxels = 15000 })
    local mid = w.spawn(2, 1, { voxels = 5000 })
    local small = w.spawn(0, 1, { voxels = 300 })
    w.tick(400)
    return w, big, mid, small
end
for _, tps in ipairs({ 58, 50, 45, 41, 39, 35, 30, 25, 20, 15, 12, 11, 9, 7, 5, 3 }) do
    T("antilag", "big creation causes " .. tps .. " TPS", function(new)
        local w, big, mid, small = lagWorld(new)
        w.frameFn = function() return w.exists(big) and 1000 / tps or 16 end
        w.tick(60 * 25)
        if tps >= 40 then
            A(w.exists(big) and w.exists(mid) and w.exists(small), "culled at healthy TPS")
        else
            A(not w.exists(big), "culprit not removed")
            A(w.exists(mid) and w.exists(small), "innocent creation removed")
        end
    end)
    T("antilag", "lag not from vehicles at " .. tps .. " TPS", function(new)
        local w, big, mid, small = lagWorld(new)
        w.frameMs = 1000 / tps
        w.tick(60 * 40)
        local removed = (w.exists(big) and 0 or 1) + (w.exists(mid) and 0 or 1) + (w.exists(small) and 0 or 1)
        local limit = tps >= 40 and 0 or (tps >= 10 and 1 or 2)
        A(removed <= limit, "kept culling: removed " .. removed .. " (max " .. limit .. ")")
    end)
end
for _, ms in ipairs({ 100, 250, 400, 800, 1500, 3000, 6000, 12000 }) do
    T("antilag", "single " .. ms .. " ms hitch", function(new)
        local w = lagWorld(new)
        local done = false
        w.frameFn = function() if not done then done = true; return ms end return 16 end
        w.tick(60 * 15)
        A(w.groupCount() == 3, "culled on a hitch")
    end)
end
T("antilag", "repeated hitches every 2s (autosave storm) cull nothing", function(new)
    local w = lagWorld(new)
    local n = 0
    w.frameFn = function() n = n + 1; return (n % 120 == 0) and 1500 or 16 end
    w.tick(60 * 30)
    A(w.groupCount() == 3, "culled on hitches")
end)
T("antilag", "non-simulating giant is never blamed", function(new)
    local w = std(new)
    local giant = w.spawn(1, 1, { voxels = 15000, sim = false })
    local culprit = w.spawn(2, 1, { voxels = 2000 })
    w.tick(400)
    w.frameFn = function() return w.exists(culprit) and 40 or 16 end
    w.tick(60 * 20)
    A(w.exists(giant) and not w.exists(culprit), "wrong creation blamed")
end)
for _, base in ipairs({ 35, 30, 25, 20 }) do
    T("antilag", "known background lag at " .. base .. " TPS, then a new culprit makes it worse", function(new)
        local w, big, mid, small = lagWorld(new)
        w.frameMs = 1000 / base
        w.tick(60 * 30)
        local survivors = {}
        for _, g in ipairs({ big, mid, small }) do if w.exists(g) then survivors[#survivors + 1] = g end end
        local culprit = w.spawn(2, 1, { voxels = 14000 })
        w.tick(400)
        w.frameFn = function() return w.exists(culprit) and 1000 / (base * 0.5) or 1000 / base end
        w.tick(60 * 60)
        A(not w.exists(culprit), "new culprit on top of known lag was not removed")
        for _, g in ipairs(survivors) do A(w.exists(g), "innocent creation " .. g .. " removed") end
    end)
    T("antilag", "known lag at " .. base .. " TPS clears, later real lag is handled again", function(new)
        local w, big, mid = lagWorld(new)
        w.frameMs = 1000 / base
        w.tick(60 * 30)
        w.frameMs = 16
        w.tick(60 * 5)
        local culprit = w.spawn(2, 1, { voxels = 14000 })
        w.tick(400)
        w.frameFn = function() return w.exists(culprit) and 1000 / base or 16 end
        w.tick(60 * 90)
        A(not w.exists(culprit), "lag after recovery was ignored")
    end)
end
T("antilag", "antilag disabled culls nothing", function(new)
    local w = lagWorld(new); w.cmd(0, "?antilag"); w.frameMs = 100; w.tick(60 * 20)
    A(w.groupCount() == 3, "culled while disabled")
end)
T("antilag", "?antilag trigger removes the heaviest", function(new)
    local w, big, mid = lagWorld(new); w.cmd(0, "?antilag trigger"); w.tick(60 * 4)
    A(not w.exists(big) and w.exists(mid), "wrong target")
end)
for stall = 0, 6000, 250 do
    T("antilag/spawn", "spawn freezes the server " .. stall .. " ms", function(new)
        local w = std(new); local g = w.spawn(1, 1, { stallMs = stall }); w.tick(5)
        if stall > 2600 then A(not w.exists(g), "freeze not caught")
        elseif stall <= 2500 then A(w.exists(g), "removed without a real freeze") end
    end)
end
for ticks = 0, 600, 50 do
    T("antilag/spawn", "streams in over " .. ticks .. " healthy ticks", function(new)
        local w = std(new); local g = w.spawn(1, 4, { streamTicks = math.floor(ticks / 4) }); w.tick(5)
        A(w.exists(g), "removed a slow but harmless load")
    end)
end
for bodies = 1, 30 do
    T("antilag/spawn", bodies .. " bodies", function(new)
        local w = std(new); local g = w.spawn(1, bodies, { voxels = 10 }); w.tick(5)
        A(w.exists(g) == (bodies <= 25), "subbody limit wrong")
    end)
end
for _, vox in ipairs({ 1000, 50000, 99999, 100001, 150000 }) do
    T("antilag/spawn", vox .. " blocks", function(new)
        local w = std(new); w.cmd(0, "?root maxlagcost 99999999"); local g = w.spawn(1, 1, { voxels = vox, mass = 1 }); w.tick(5)
        A(w.exists(g) == (vox <= 100000), "block limit wrong")
    end)
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 7. CHAT / PROFANITY
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local SL = { "nigger", "nigga", "faggot", "fag", "retard", "chink", "spic", "kike" }
local LEETMAP = { o = "0", i = "1", e = "3", a = "4", s = "5", t = "7" }
for _, s in ipairs(SL) do
    local leet = s:gsub(".", function(c) return LEETMAP[c] or c end)
    local spaced = s:gsub(".", "%0 "):gsub(" $", "")
    for _, form in ipairs({ s, s:upper(), leet, "you " .. s .. " lol", spaced, s .. "!!!", "@" .. s }) do
        T("chat/profanity", "bans for \"" .. form .. "\"", function(new)
            local w = std(new); w.chat(2, form); w.tick(3)
            A(w.env.g_savedata.bans[BOB] == true and w.players[2] == nil, "not banned")
        end)
    end
end
for _, msg in ipairs({ "hello", "class", "skill", "Ninja", "Scunthorpe", "spice", "retarded", "niger river", "figs",
    "fagus tree", "spicy", "kikes?", "assist", "therapist", "chinks in armour", "?help", "", "   ", "1337 h4x",
    "a b c d", "f a", "n i", "glass of water", "shitake", "big gay al", "lol", "GG", "o7", "k", "spick and span" }) do
    T("chat/profanity", "doesn't ban for \"" .. msg .. "\"", function(new)
        local w = std(new); w.chat(2, msg); w.tick(3)
        A(not w.env.g_savedata.bans[BOB], "false positive")
    end)
end
T("chat", "a command reply is one announce", function(new)
    local w = std(new); local a = w.stats.announce; w.cmd(1, "?balance"); A(w.stats.announce - a == 1, "got " .. (w.stats.announce - a))
end)
for burst = 1, 10 do
    T("chat", burst .. " chat lines in one tick cost one redraw", function(new)
        local w = std(new); w.tick(20)
        local a = w.stats.announce
        for i = 1, burst do w.chat(1, "line " .. i) end
        w.tick(1)
        A(w.stats.announce - a <= 130, "got " .. (w.stats.announce - a))
    end)
end
T("chat", "rank tags in the chat log", function(new)
    local w = std(new); w.tick(20); w.chat(0, "hi"); w.tick(12)
    local found = false
    for i = #w.announces, 1, -1 do if has(tostring(w.announces[i].name), "[Owner] Owner") then found = true break end end
    A(found, "owner tag missing")
end)

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 8. COMMAND PARSING: suggestions, chains, help
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local NB = { a = "s", b = "v", c = "x", d = "s", e = "w", f = "d", g = "f", h = "g", i = "u", j = "h", k = "j", l = "k",
    m = "n", n = "m", o = "i", p = "o", q = "w", r = "e", s = "a", t = "r", u = "y", v = "c", w = "q", x = "z", y = "t", z = "x" }
for _, c in ipairs(cmdNames) do
    if #c >= 5 then
        local mid = math.floor(#c / 2) + 1
        local typos = {
            swap = c:sub(1, mid - 1) .. c:sub(mid + 1, mid + 1) .. c:sub(mid, mid) .. c:sub(mid + 2),
            neighbour = c:sub(1, mid - 1) .. (NB[c:sub(mid, mid)] or "x") .. c:sub(mid + 1),
            drop = c:sub(1, -2),
        }
        for _, kind in ipairs({ "swap", "neighbour", "drop" }) do
            local typo = typos[kind]
            if typo ~= c and not TIER[typo] then
                T("parsing/suggest", kind .. " " .. typo .. " -> " .. c, function(new)
                    local w = std(new); w.cmd(0, typo)
                    local out = w.output(0)
                    A(has(out, "did you mean " .. c .. "?"), out)
                end)
            end
        end
    end
end
T("parsing/suggest", "a guest is never shown an admin command", function(new)
    local w = std(new); w.cmd(4, "?nukee"); A(not has(w.output(4), "mean ?nuke"), w.output(4))
end)
for n = 1, 8 do
    T("parsing/chain", n .. " chained ?balance", function(new)
        local w = std(new)
        local parts = {}
        for i = 1, n do parts[i] = "?balance" end
        w.cmd(1, table.concat(parts, " && "))
        local _, count = w.output(1):gsub("You have %$", "")
        A(count == (n <= 6 and n or 0), "ran " .. count)
    end)
end
for _, line in ipairs({ "?c && ?tp 3", "c&&tp3", "?tp3", "?balance && ?zzz", "?announce a && b", "?r1&&?f1", "&&", "?balance &&",
    " && ?balance", "?root dump && ?balance", "?msg Bob a && b" }) do
    T("parsing/chain", line, function(new)
        local w = std(new); w.spawn(1, 1); w.tick(5); w.cmd(0, line); w.cmd(1, line); w.tick(30)
    end)
end
T("parsing/chain", "unknown part runs nothing", function(new)
    local w = std(new); w.spawn(1, 1); w.tick(5); w.cmd(1, "?c && ?zzz"); A(w.groupCount(1) == 1, "?c ran")
end)
for _, c in ipairs(cmdNames) do
    T("parsing/help", "?help " .. c .. " and ?man " .. c, function(new)
        local w = std(new); w.cmd(0, "?help " .. c); A(has(w.output(0), "Usage"), w.output(0))
        w.cmd(0, "?man " .. c:sub(2)); A(has(w.output(0), "DESCRIPTION"), w.output(0))
    end)
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 9. DEATH / REVIVE
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local DEATHS = {
    { "?die", function(w) w.cmd(1, "?die") end, true },
    { "?kill by owner", function(w) w.cmd(0, "?kill Alice") end, true },
    { "?root kill", function(w) w.cmd(0, "?root kill 1") end, true },
    { "accidental", function(w) local o = w.char(1); o.dead = true; w.call("onPlayerDie", tonumber(ALICE), "Alice", 1, false, true) end, false },
    { "incapacitated", function(w) local o = w.char(1); o.incapacitated = true end, false },
}
for _, d in ipairs(DEATHS) do
    for _, pvp in ipairs({ false, true }) do
        for _, after in ipairs({ "wait", "respawn", "heal", "reload" }) do
            T("death", d[1] .. ", pvp " .. tostring(pvp) .. ", then " .. after, function(new)
                local w = std(new)
                if pvp then w.cmd(1, "?pvp") end
                w.tick(5)
                local char = w.players[1].char
                d[2](w)
                w.tick(300)
                local o = w.objects[char]
                local down = o.dead or o.incapacitated
                -- Down-but-alive (incapacitated) is picked straight back up with PvP off; a full death
                -- (?die, a fall, drowning) is left alone so the player can respawn normally.
                local stays = pvp or d[3] or d[1] == "accidental"
                if stays then A(down, "death was undone") else A(not down, "incapacitated player not revived") end
                A(w.stats.deliberateUndone == 0, "deliberate death undone")
                A(w.stats.deadTouched == 0, "the script touched a dead body (fights the respawn screen)")
                if after == "respawn" then
                    w.respawn(1); w.tick(120); A(not w.char(1).dead, "new character dead")
                elseif after == "heal" then
                    w.cmd(1, "?heal"); w.tick(5)
                    if pvp then A(w.char(1).dead or w.char(1).incapacitated, "?heal revived a dead PvP player")
                    else A(not w.char(1).dead, "?heal failed") end
                    if not pvp then
                        w.char(1).incapacitated = true; w.tick(10)
                        A(not w.char(1).incapacitated, "auto-revive didn't resume after ?heal")
                    end
                elseif after == "reload" then
                    w.call("onCreate", false); w.tick(300)
                    if stays then A(w.char(1).dead or w.char(1).incapacitated, "reload revived a dead player") end
                else
                    w.tick(600)
                end
                A(w.stats.deadTouched == 0, "the script touched a dead body later")
                A(w.stats.deliberateUndone == 0, "deliberate death undone later")
            end)
        end
    end
end

T("death", "pvp off: incapacitated is picked up within a few frames", function(new)
    local w = std(new); w.tick(5)
    w.char(1).incapacitated = true; w.tick(7)
    A(not w.char(1).incapacitated and w.char(1).hp == 100, "not revived within 7 ticks")
end)
T("death", "pvp off: a fully dead player is never pulled out of the respawn screen", function(new)
    local w = std(new); w.tick(5)
    local o = w.char(1); o.dead, o.hp = true, 0
    w.call("onPlayerDie", tonumber(ALICE), "Alice", 1, false, true)
    w.tick(1200)
    A(o.dead and w.stats.deadTouched == 0 and w.stats.revives == 0, "dead body revived/touched")
    w.respawn(1); w.tick(60); A(not w.char(1).dead and w.char(1).hp == 100, "respawn broken")
end)
T("death", "pvp off: a lethal spot stops reviving after 3 tries, then resumes later", function(new)
    local w = std(new); w.tick(5)
    for _ = 1, 6 do w.char(1).incapacitated = true; w.tick(10) end
    A(w.char(1).incapacitated and w.stats.revives == 3, "revived " .. w.stats.revives .. " times in a lethal spot")
    A(has(table.concat((function() local t = {} for _, a in ipairs(w.announces) do t[#t + 1] = tostring(a.msg) end return t end)(), "\n"), "keep going down"),
        "no heads-up given")
    w.clock = w.clock + 16000; w.tick(10)
    A(not w.char(1).incapacitated, "never resumed after the window")
end)
T("death", "pvp off: repeated falls on different characters each get revived", function(new)
    local w = std(new); w.tick(5)
    for _ = 1, 3 do w.char(1).incapacitated = true; w.tick(10) end
    w.respawn(1); w.tick(5)
    w.char(1).incapacitated = true; w.tick(10)
    A(not w.char(1).incapacitated, "new character not revived")
end)
T("death", "pvp off: ?die goes down on the very next tick and stays down", function(new)
    local w = std(new); w.tick(5)
    w.cmd(1, "?die"); w.tick(1)
    A(w.char(1).dead, "?die not instant")
    w.tick(900); A(w.char(1).dead and w.stats.deadTouched == 0, "?die undone")
end)

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 10. RELAY (httpReply)
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- A PolarManager poll reply carrying `lines` (records like "t=warn&steam_id=..").
local function reply(lines) return "v=1\n" .. table.concat(lines, "\n") .. "\n" end
-- Whether the newest poll carried a record containing `needle`.
local function sent(w, needle)
    local recs = w.lastPoll()
    for _, r in ipairs(recs or {}) do if has(r, needle) then return true end end
    return false
end
local function pollTick(w) w.tick(130) end
local COMBAT = {
    { "pvp on, unhurt: ?heal works", false, 0, "?heal", true },
    { "pvp on, hurt 5s ago: ?heal locked", true, 5, "?heal", false },
    { "pvp on, hurt 31s ago: ?heal works", true, 31, "?heal", true },
    { "pvp on, hurt 5s ago: ?pvp off locked", true, 5, "?pvp", false },
    { "pvp on, hurt 31s ago: ?pvp off works", true, 31, "?pvp", true },
    { "pvp on, hurt this instant: ?heal locked", true, 0, "?heal", false },
    { "pvp on, hurt this instant: ?pvp off locked", true, 0, "?pvp", false },
}
for _, c in ipairs(COMBAT) do
    T("commands/combat", c[1], function(new)
        local w = std(new)
        w.cmd(1, "?pvp"); w.tick(40)
        if c[2] then w.char(1).hp = 40; if c[3] > 0 then w.tick(31); w.clock = w.clock + (c[3] - 0.5) * 1000 end end
        w.cmd(1, c[4])
        local out = w.output(1)
        local locked = has(out, "opens up again") or has(out, "turn PvP off again")
        A(locked ~= c[5], (c[5] and "wrongly locked: " or "not locked: ") .. out)
    end)
end
for _, c in ipairs({ "?r", "?vtp", "?pvp" }) do
    for _, case in ipairs({ { "pvp on, vehicle hit", true, 10, 0, true }, { "pvp on, vehicle hit 31s ago", true, 10, 31, false },
        { "pvp off, vehicle hit", false, 10, 0, false }, { "pvp on, repair (negative damage)", true, -10, 0, false } }) do
        T("commands/combat", c .. ": " .. case[1], function(new)
            local w = std(new)
            if case[2] then w.cmd(1, "?pvp") end
            local g = w.spawn(1, 1); w.tick(40)
            w.damage(g, case[3])
            if case[4] > 0 then w.clock = w.clock + case[4] * 1000; w.tick(1) end
            w.cmd(1, c)
            local out = w.output(1)
            local locked = has(out, "opens up again") or has(out, "turn PvP off again")
            A(locked == case[5], (case[5] and "not locked: " or "wrongly locked: ") .. out)
        end)
    end
end
for _, c in ipairs({ "?tp 3", "?goto" }) do
    T("commands/combat", c .. " locked right after being hurt with pvp on", function(new)
        local w = std(new); w.spawn(1, 1); w.cmd(1, "?pvp"); w.tick(40); w.char(1).hp = 30
        local x = w.pos(1); w.cmd(1, c); w.tick(120)
        A(has(w.output(1), "opens up again") and w.pos(1) == x, "escaped: " .. w.output(1))
    end)
    T("commands/frozen", c .. " while frozen says so and doesn't move", function(new)
        local w = std(new); w.spawn(1, 1); w.tick(10); w.cmd(0, "?freeze Alice"); w.cmd(1, c)
        A(has(w.output(1), "frozen"), w.output(1))
    end)
end
T("commands/?vtp", "multiple creations are listed in order", function(new)
    local w = std(new); for _ = 1, 5 do w.spawn(1, 1) end; w.tick(5); w.cmd(1, "?vtp")
    A(has(w.output(1), "Yours: 1, 2, 3, 4, 5"), w.output(1))
end)
T("commands/combat", "dead pvp player can't ?heal back to life", function(new)
    local w = std(new); w.cmd(1, "?pvp"); w.tick(40)
    w.char(1).dead = true; w.call("onPlayerDie", tonumber(ALICE), "Alice", 1, false, true)
    w.cmd(1, "?heal"); w.tick(5); A(w.char(1).dead, "revived by ?heal mid-fight")
    w.cmd(1, "?pvp"); w.tick(60); A(w.char(1).dead, "escaped death by turning pvp off")
end)
T("commands/combat", "turning pvp ON is never locked", function(new)
    local w = std(new); w.char(1).hp = 10; w.cmd(1, "?pvp"); A(w.env.g_savedata.pvp[ALICE] == true, "not turned on")
end)
T("commands/auth", "a warned player stays on ?auth after reconnecting", function(new)
    local w = std(new); w.cmd(0, "?warn Alice x"); w.tick(5)
    w.leave(1); w.join(1, ALICE, "Alice", false); w.tick(3)
    w.cmd(1, "?noworkshop"); A(not w.players[1].auth, "?noworkshop bypassed the warning")
    w.cmd(1, "?auth"); A(w.players[1].auth, "?auth refused")
end)
T("commands/auth", "an offline Discord warn also moves them to ?auth", function(new)
    local w = std(new, { http = true }); w.leave(1); pollTick(w)
    w.http(reply({ "t=warn&steam_id=" .. ALICE .. "&reason=x&by=m&case=1" })); w.tick(3)
    w.join(1, ALICE, "Alice", false); w.tick(3)
    w.cmd(1, "?noworkshop"); A(not w.players[1].auth, "?noworkshop bypassed the offline warning")
end)
T("commands/admins", "?admins lists owner and admins, not players", function(new)
    local w = std(new); w.cmd(2, "?admins"); local out = w.output(2)
    A(has(out, "Owner [OWNER]") and has(out, "Carl [ADMIN]") and not has(out, "Alice"), out)
end)
for _, c in ipairs({ "?help", "?h", "?man", "?ui", "?rules", "?noworkshop", "?auth", "?die", "?heal", "?admins" }) do
    for _, arg in ipairs({ "", " x", " ?root", " 1e999", " ?help ?help ?help" }) do
        T("commands/basic", c .. arg, function(new)
            local w = std(new); w.cmd(4, c .. arg); w.cmd(1, c .. arg); w.tick(30)
        end)
    end
end

local RELAY = {
    { "verified list auths a guest", "/verified", "v=1\n76561190000000004\n", function(w) return w.players[4].auth end },
    { "admins list grants admin", "/admins", "v=1\n" .. ALICE .. "\n", function(w) return w.players[1].admin end },
    { "ban kicks and blocks rejoin", nil, reply({ "t=ban&steam_id=" .. BOB .. "&reason=x&by=Mod&case=3" }),
        function(w) w.tick(2); w.join(9, BOB, "Bob", false); w.tick(3); return w.players[9] == nil and w.env.g_savedata.bans[BOB] end },
    { "ban for someone offline", nil, reply({ "t=ban&steam_id=76561190000000055&reason=x&by=mod" }),
        function(w) w.join(9, "76561190000000055", "Y", false); w.tick(3); return w.players[9] == nil end },
    { "warn", nil, reply({ "t=warn&steam_id=" .. BOB .. "&reason=spam&by=mod&case=4" }),
        function(w) return w.env.g_savedata.warns[BOB] == 1 end },
    { "kick", nil, reply({ "t=kick&steam_id=" .. BOB .. "&reason=x&by=mod&case=5" }),
        function(w) w.tick(2); return w.players[2] == nil end },
    { "Discord chat is shown", nil, reply({ "t=chat&origin=discord&name=Bob%20D&text=hi%20all" }),
        function(w) for _, a in ipairs(w.announces) do if a.name == "[Discord] Bob D" and a.msg == "hi all" then return true end end end },
    { "Minecraft chat is shown", nil, reply({ "t=chat&origin=minecraft&name=Steve&text=hey" }),
        function(w) for _, a in ipairs(w.announces) do if a.name == "[Minecraft] Steve" then return true end end end },
    { "link code is shown to its player only", nil,
        reply({ "t=link_code&ref=m1&steam_id=" .. ALICE .. "&code=012345&expires=300" }),
        function(w) for _, a in ipairs(w.announces) do if a.peer == 1 and has(a.msg, "/link code:012345") then return true end end end },
    { "link result verifies", nil, reply({ "t=link_result&ok=1&steam_id=76561190000000004" }),
        function(w) return w.players[4].auth end },
    { "booster rank", nil, reply({ "t=ranks&steam_id=" .. ALICE .. "&ranks=admin,Booster" }),
        function(w) w.cmd(1, "?balance"); return true end },
    { "error and moderation_result are only logged", nil,
        reply({ "t=error&code=forbidden&message=no", "t=moderation_result&ref=sw1-0&ok=1&case=7" }), function() return true end },
    { "unknown and malformed records are ignored", nil,
        reply({ "t=teleport&steam_id=" .. ALICE, "t=ban&steam_id=123", "garbage", "t=ban" }),
        function(w) return w.players[1] ~= nil end },
}
for _, r in ipairs(RELAY) do
    T("relay", r[1], function(new)
        local w = std(new, { http = true }); w.spawn(1, 1); pollTick(w)
        A(w.http(r[3], r[2]), "no request to answer")
        w.tick(3)
        A(r[4](w), "effect missing")
    end)
end
T("relay", "events go up in one poll: join, chat, status", function(new)
    local w = std(new, { http = true }); w.chat(1, "hello & bye"); pollTick(w)
    A(sent(w, "t=join&steam_id=" .. ALICE .. "&name=Alice"), "join missing")
    A(sent(w, "t=chat&steam_id=" .. ALICE .. "&name=Alice&text=hello%20%26%20bye"), "chat missing")
    local status = false
    for _ = 1, 20 do
        w.http(reply({})); pollTick(w)
        status = status or sent(w, "t=status&players=5")
    end
    A(status, "status heartbeat missing")
end)
T("relay", "game events: death, respawn, command word only", function(new)
    local w = std(new, { http = true }); w.char(1).dead = true
    w.call("onPlayerDie", tonumber(ALICE), "Alice", 1, false, true)
    w.call("onPlayerRespawn", 1)
    w.tick(70) -- past the command rate cap
    w.call("onCustomCommand", "?auth hunter2", 1, false, true, "?auth", "hunter2")
    pollTick(w)
    A(sent(w, "t=game_event&kind=death&text=died&steam_id=" .. ALICE .. "&name=Alice"), "death missing")
    A(sent(w, "t=game_event&kind=respawn&text=respawned&steam_id=" .. ALICE .. "&name=Alice"), "respawn missing")
    A(sent(w, "kind=command&text=%3Fauth&") and not sent(w, "hunter2"), "command must carry the word only")
end)
T("relay", "the link is off without HTTP_ENABLED and token", function(new)
    local w = std(new); w.chat(1, "hello"); w.tick(4000)
    A(w.stats.httpGet == 0, "sent " .. w.stats.httpGet .. " request(s)")
    w.cmd(1, "?link"); A(has(w.output(1), "isn't set up"), w.output(1))
end)
T("relay", "a failed poll sends the same events again", function(new)
    local w = std(new, { http = true }); w.chat(1, "keep me"); pollTick(w)
    A(sent(w, "keep%20me"), "not sent")
    w.http(""); pollTick(w)
    A(sent(w, "keep%20me"), "not sent again after a failure")
    w.http(reply({})); pollTick(w)
    A(not sent(w, "keep%20me"), "sent twice after success")
end)
T("relay", "a poll without a reply times out and is sent again", function(new)
    local w = std(new, { http = true }); w.chat(1, "slow"); pollTick(w)
    w.clock = w.clock + 20000; pollTick(w)
    local n = 0
    for _, path in ipairs(w.httpRequests) do if has(path, "slow") then n = n + 1 end end
    A(n == 2, "sent " .. n .. " time(s)")
end)
T("relay", "a batch PolarManager refused is dropped, not looped", function(new)
    local w = std(new, { http = true }); w.chat(1, "bad"); pollTick(w)
    w.http("malformed request: unknown key `x`\n"); pollTick(w)
    A(not sent(w, "bad"), "refused batch was sent again")
end)
T("relay", "a failed list request keeps the old list", function(new)
    local w = std(new, { http = true }); w.tick(2)
    w.http("v=1\n" .. ALICE .. "\n", "/admins"); w.tick(2)
    A(w.players[1].admin, "admin list not applied")
    w.tick(3700)
    for _, bad in ipairs({ "", "Connection closed unexpectedly", "v=1\nnot-a-steam-id\n" }) do
        A(w.http(bad, "/admins"), "no admins request"); w.tick(2)
        A(w.players[1].admin, "admin lost on reply " .. bad)
        w.tick(3700)
    end
    -- An empty list is a list: Alice is no admin when she comes back.
    A(w.http("v=1\n", "/admins"), "no admins request"); w.tick(2)
    w.leave(1); w.join(1, ALICE, "Alice", false); w.tick(2)
    A(not w.players[1].admin, "an empty list must clear it")
end)
T("relay", "Discord moderation is not reported back", function(new)
    local w = std(new, { http = true }); pollTick(w)
    w.http(reply({ "t=warn&steam_id=" .. BOB .. "&reason=spam&by=mod&case=4" })); pollTick(w)
    A(not sent(w, "t=warn"), "warn echoed to PolarManager")
end)
T("relay", "in-game ?warn, ?ban and ?unban are reported", function(new)
    local w = std(new, { http = true })
    w.cmd(0, "?warn Bob griefing"); w.cmd(0, "?ban 76561190000000066 cheats"); w.cmd(0, "?unban 76561190000000066")
    pollTick(w)
    A(sent(w, "t=warn&steam_id=" .. BOB .. "&reason=griefing&by=Owner"), "warn")
    A(sent(w, "t=ban&steam_id=76561190000000066&reason=cheats&by=Owner"), "ban")
    A(sent(w, "t=unban&steam_id=76561190000000066"), "unban")
end)
T("relay", "tempban blocks rejoin until it runs out", function(new)
    local w = std(new, { http = true }); pollTick(w)
    w.http(reply({ "t=tempban&steam_id=" .. BOB .. "&reason=x&by=m&case=2&duration=60" })); w.tick(3)
    A(w.players[2] == nil, "not kicked")
    w.join(9, BOB, "Bob", false); w.tick(2); A(w.players[9] == nil, "rejoined during the tempban")
    w.clock = w.clock + 61000
    w.join(9, BOB, "Bob", false); w.tick(2); A(w.players[9] ~= nil, "still banned after it ran out")
end)
T("relay", "unban lifts bans and tempbans", function(new)
    local w = std(new, { http = true }); pollTick(w)
    w.http(reply({ "t=ban&steam_id=76561190000000055&reason=x&by=m", "t=unban&steam_id=76561190000000055&reason=y&by=m" }))
    w.tick(2); w.join(9, "76561190000000055", "Y", false); w.tick(2)
    A(w.players[9] ~= nil, "still banned")
end)
T("relay", "a muted player's chat stays here", function(new)
    local w = std(new, { http = true }); pollTick(w)
    w.http(reply({ "t=mute&steam_id=" .. ALICE .. "&reason=spam&by=m&case=9&duration=60" })); w.tick(2)
    w.chat(1, "muted words"); pollTick(w); A(not sent(w, "muted%20words"), "muted chat relayed")
    w.http(reply({ "t=unmute&steam_id=" .. ALICE .. "&reason=ok&by=m" })); w.tick(2)
    w.chat(1, "free words"); pollTick(w); A(sent(w, "free%20words"), "chat still muted")
end)
T("relay", "?link and ?unlink", function(new)
    local w = std(new, { http = true })
    w.cmd(1, "?link"); A(has(w.output(1), "link code"), w.output(1))
    pollTick(w); A(sent(w, "t=link&steam_id=" .. ALICE .. "&name=Alice"), "link request missing")
    w.http(reply({})); w.cmd(1, "?unlink"); pollTick(w)
    A(sent(w, "t=unlink&steam_id=" .. ALICE), "unlink missing")
end)
T("relay", "console commands answer with console_output", function(new)
    local w = std(new, { http = true }); pollTick(w)
    w.http(reply({ "t=console&ref=m42&command=players", "t=console&ref=m43&command=say%20hi" })); pollTick(w)
    A(sent(w, "t=console_output&ref=m42&output=5%20player"), "players output missing")
    A(sent(w, "t=console_output&ref=m43&output=said%3A%20hi"), "say output missing")
end)
T("relay", "save asked by a server stop is answered", function(new)
    local w = std(new, { http = true, save = true }); pollTick(w)
    w.http(reply({ "t=save&ref=m7" })); w.tick(2)
    A(w.stats.saves == 1, "not saved")
    A(sent(w, "t=saved&ref=m7&ok=1"), "no answer")
end)
T("relay", "save without server.save answers ok=0", function(new)
    local w = std(new, { http = true }); pollTick(w)
    w.http(reply({ "t=save&ref=m8" })); w.tick(2)
    A(sent(w, "t=saved&ref=m8&ok=0"), "no answer")
end)
T("relay", "odd names and control characters never make an invalid record", function(new)
    local w = std(new, { http = true })
    w.join(7, "76561190000000007", "", false); w.chat(7, "a\1b\nc"); pollTick(w)
    A(sent(w, "t=join&steam_id=76561190000000007&name=%3F"), "empty name not replaced")
    A(sent(w, "text=a%20b%20c"), "control characters kept")
end)
for n = 1, 9 do
    T("relay", n .. " Discord warn(s) for a player who is offline", function(new)
        local w = std(new, { http = true })
        for i = 1, n do
            pollTick(w)
            w.http(reply({ "t=warn&steam_id=76561190000000077&reason=spam&by=mod&case=" .. (100 + i) })); w.tick(2)
        end
        local gs = w.env.g_savedata
        A((gs.warns["76561190000000077"] or 0) == n % 3, "warns " .. tostring(gs.warns["76561190000000077"]))
        A((gs.kicks["76561190000000077"] or 0) == math.floor(n / 3), "kicks " .. tostring(gs.kicks["76561190000000077"]))
        w.join(8, "76561190000000077", "Gone", false); w.tick(3)
        A((w.players[8] == nil) == (n >= 9), "ban on rejoin wrong for " .. n .. " warns")
    end)
end
T("relay", "a reply to an unknown request or the wrong port is ignored", function(new)
    local w = std(new, { http = true })
    w.call("httpReply", 8080, "/somewhere", reply({ "t=ban&steam_id=" .. ALICE }))
    w.call("httpReply", 1234, "/stormworks/v1/poll", reply({ "t=ban&steam_id=" .. ALICE }))
    w.tick(2); A(w.players[1] ~= nil, "applied")
end)

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 11. SESSION / MARKERS / NUKES / UI
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
T("session", "non-admin slots cap at 19, admins still get in", function(new)
    local w = new()
    for i = 1, 25 do w.join(i, "765611900000001" .. string.format("%02d", i), "P" .. i, false); w.tick(1) end
    w.tick(3)
    local n = 0
    for peer in pairs(w.players) do if peer ~= 100 then n = n + 1 end end
    A(n == 19, "connected " .. n)
    w.join(50, OWNER, "Owner", true); w.tick(3); A(w.players[50] ~= nil, "owner kicked")
end)
T("session", "dedicated host peer gets no record, wallet, relay sync or slot", function(new)
    local w = new()
    w.tick(60)
    A(w.env.g_savedata.wallet["0"] == nil and w.env.g_savedata.playtime["0"] == nil, "host got a wallet/playtime")
    for i = 1, 19 do w.join(i, "765611900000002" .. string.format("%02d", i), "Q" .. i, false); w.tick(1) end
    w.tick(3)
    A(w.players[19] ~= nil, "host took a non-admin slot")
end)
T("session", "playtime follows wall time, not ticks", function(new)
    local w = std(new)
    local before = w.env.g_savedata.playtime[ALICE]
    w.frameMs = 1000 / 30
    w.tick(30 * 60)
    local played = w.env.g_savedata.playtime[ALICE] - before
    A(math.abs(played - 60) < 2, "60 s of play at 30 TPS counted as " .. played .. " s")
end)
local OLD_SAVE = { playtime = { [ALICE] = 120 }, wallet = { [ALICE] = 777 }, pvp = { [ALICE] = true },
    warns = {}, kicks = {}, markerIds = {}, groups = {} }
T("session", "loading an older save that lacks the new keys", function(new)
    local w = new({ savedata = OLD_SAVE })
    w.join(1, ALICE, "Alice", false); w.join(0, OWNER, "Owner", true); w.tick(5)
    w.cmd(1, "?noworkshop"); w.cmd(1, "?as"); w.cmd(1, "?balance"); w.cmd(0, "?setlimit 3"); w.cmd(0, "?warn Alice x")
    w.cmd(0, "?ban 76561190000000066 x"); w.tick(60)
    A(w.wallet(ALICE) == 777, "saved wallet lost: " .. tostring(w.wallet(ALICE)))
end)
T("session", "bans, limits, revoked and antisteal survive a server restart", function(new)
    local w = std(new); w.cmd(0, "?ban Bob x"); w.cmd(0, "?setlimit 4"); w.cmd(0, "?setlimit Alice 7")
    w.cmd(1, "?as"); w.cmd(0, "?warn Alice x"); w.tick(5)
    local saved = w.env.g_savedata
    local w2 = new({ savedata = saved })
    w2.join(1, ALICE, "Alice", false); w2.join(2, BOB, "Bob", false); w2.join(0, OWNER, "Owner", true); w2.tick(5)
    A(w2.players[2] == nil, "ban lost across restart")
    w2.cmd(1, "?noworkshop"); A(not w2.players[1].auth, "revoked lost across restart")
    w2.cmd(1, "?auth")
    for _ = 1, 9 do w2.spawn(1, 1); w2.tick(2) end
    w2.tick(60)
    A(w2.groupCount(1) == 7, "per-player limit lost: owns " .. w2.groupCount(1))
end)
T("session", "?antilag off and threshold survive a restart", function(new)
    local w = std(new); w.cmd(0, "?antilag 25"); w.cmd(0, "?antilag"); w.tick(5)
    local w2 = new({ savedata = w.env.g_savedata }); w2.join(0, OWNER, "Owner", true); w2.tick(5)
    w2.cmd(0, "?perf"); local out = w2.output(0)
    A(has(out, "threshold 25"), "threshold lost: " .. out)
    w2.cmd(0, "?antilag"); A(has(w2.output(0), "Antilag is now on"), "toggle state lost: " .. w2.output(0))
end)
T("session", "leaving despawns your vehicles and body", function(new)
    local w = std(new); w.spawn(1, 2); w.tick(5); local c = w.players[1].char
    w.leave(1); w.tick(60)
    A(w.groupCount(1) == 0 and w.objects[c] == nil, "leftovers")
end)
T("session", "reload keeps live creations tracked", function(new)
    local w = std(new); local g = w.spawn(1, 2); w.tick(10)
    w.call("onCreate", false); w.tick(10)
    w.cmd(1, "?c " .. g); A(not w.exists(g), "lost track after reload")
end)
T("session", "world create forgets old groups", function(new)
    local w = std(new); w.spawn(1, 1); w.call("onCreate", true); w.tick(10)
end)
T("session", "rejoin keeps balance", function(new)
    local w = std(new); w.cmd(1, "?pay Bob 100"); w.leave(1); w.join(1, ALICE, "Alice", false); w.tick(3)
    A(w.wallet(ALICE) == 400, "balance lost")
end)
T("session", "returning player is welcomed back", function(new)
    local w = std(new); w.leave(2); local a = #w.announces; w.join(2, BOB, "Bob", false)
    local ok = false
    for i = a + 1, #w.announces do if has(tostring(w.announces[i].msg), "Welcome back") then ok = true end end
    A(ok, "no welcome back")
end)
T("session", "?hide makes both markers private", function(new)
    local w = std(new); local g = w.spawn(1, 1); w.tick(40); w.cmd(1, "?hide"); w.tick(40)
    A(w.mapObjects[20001] and w.mapObjects[20001].target == 1, "player marker not private")
    A(w.mapObjects[30000 + g] and w.mapObjects[30000 + g].target == 1, "group marker not private")
    w.cmd(1, "?hide"); w.tick(40)
    A(w.mapObjects[20001].target == -1, "not visible again")
end)
T("session", "markers are removed when the creation goes", function(new)
    local w = std(new); local g = w.spawn(1, 1); w.tick(40); w.cmd(1, "?c"); w.tick(5)
    A(w.mapObjects[30000 + g] == nil, "stale marker")
end)
for _, c in ipairs({ { "?nuke", 1 }, { "?hypernuke", 125 }, { "?meganuke", 729 } }) do
    for _, tgt in ipairs({ "p 1", "v 1", "p 99", "v 99", "x 1", "" }) do
        T("nukes", c[1] .. " " .. tgt, function(new)
            local w = std(new); w.spawn(1, 1); w.tick(5)
            w.cmd(0, c[1] .. " " .. tgt); w.tick(60)
            local valid = tgt == "p 1" or tgt == "v 1"
            A(w.stats.explosions == (valid and c[2] or 0), "explosions " .. w.stats.explosions)
        end)
    end
    T("nukes", c[1] .. " without the DLC", function(new)
        local w = std(new, { noDlc = true }); w.cmd(0, c[1] .. " p 1"); w.tick(60); A(w.stats.explosions == 0, "exploded")
    end)
end
for _, tps in ipairs({ 60, 30, 15, 5 }) do
    T("nukes", "meganuke at " .. tps .. " TPS paces itself and finishes", function(new)
        local w = std(new); w.cmd(0, "?root forcetps " .. tps); w.tick(70)
        w.cmd(0, "?meganuke p 1"); local first = w.stats.explosions; w.tick(1)
        local perTick = w.stats.explosions - first
        A(perTick <= math.max(1, math.floor(15 * math.min(1, tps / 60))), "fired " .. perTick .. " in one tick at " .. tps .. " TPS")
        w.tick(800); A(w.stats.explosions == 729, "only " .. w.stats.explosions .. " of 729 fired")
    end)
end
T("nukes", "lag caused by a nuke never culls anyone's creation", function(new)
    local w = std(new); w.spawn(1, 1, { voxels = 15000 }); w.spawn(2, 1, { voxels = 5000 }); w.tick(400)
    w.cmd(0, "?meganuke p 4")
    w.frameFn = function() return w.stats.explosions < 729 and 120 or 16 end
    w.tick(900)
    A(w.stats.explosions == 729, "nuke didn't finish")
    A(w.groupCount() == 2, "culled during a nuke: " .. w.groupCount() .. " left")
end)
for _, tgt in ipairs({ "p Owner", "v 1" }) do
    T("nukes", "an admin can't nuke the owner (" .. tgt .. ")", function(new)
        local w = std(new); w.spawn(0, 1); w.tick(5); w.cmd(3, "?nuke " .. tgt); w.tick(30)
        A(w.stats.explosions == 0, "nuked the owner")
    end)
end
T("dbg", "an owner without the game's admin flag still gets ?dbg output", function(new)
    local w = std(new); w.players[0].admin = false; w.tick(40)
    w.cmd(0, "?dbg 3"); local a = #w.announces; w.cmd(1, "?balance")
    local got = false
    for i = a + 1, #w.announces do if w.announces[i].peer == 0 and tostring(w.announces[i].name):find("DBG", 1, true) then got = true end end
    A(got, "no debug output")
end)
T("nukes", "meganuke is rate limited", function(new)
    local w = std(new); w.cmd(0, "?meganuke p 1"); w.tick(1); A(w.stats.explosions <= 15, "burst " .. w.stats.explosions)
end)
T("ui", "?ui toggles the stats panel", function(new)
    local w = std(new); w.tick(40); A(w.popups["1:9001"] and w.popups["1:9001"].show, "panel off by default")
    w.cmd(1, "?ui"); w.tick(40); A(not w.popups["1:9001"].show, "panel didn't hide")
end)
T("ui", "auth gate shows for guests only", function(new)
    local w = std(new); w.tick(40)
    A(w.popups["4:9003"] and w.popups["4:9003"].show, "guest has no gate")
    A(not (w.popups["1:9003"] and w.popups["1:9003"].show), "authed player sees gate")
end)

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 12. ROOT
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local ROOT = { "tphere 1", "goto 1", "kill 1", "heal 1", "god 1", "sethp 1 50", "forceauth 4 1", "forceadmin 1 1",
    "forcerevoked 1 1", "setpvp 1 1", "sethidden 1 1", "setdbg 1 3", "setbalance 1 900", "addbalance 1 -50",
    "dumpplayer 1", "vtphere 1", "vteleport 1 0 50 0", "vdespawn 1", "vinv 1 1", "settank 1 fuel 50 1", "vcost 1 5",
    "vblock 1 1", "chown 1 2", "chmod 1 1 1", "forcecull 1", "dumpgroup 1", "forcetps 30", "forcetps off",
    "antinormaltps 30", "maxlagcost 50000", "maxspawntime 4", "anticrittps 8", "anticritsustain 3", "resetantilag",
    "uimove main 0 0", "uishow 1 9999 0 0 hi there", "uihide 1 9999", "uidump", "cfgset CARGO_PAYOUT_CAP 900",
    "cfgget CARGO_PAYOUT_CAP", "explode 0 0 0 1", "clean", "setlimit 3", "announce hello world", "reseed", "dump",
    "help", "help forcetps", "addadmin " .. BOB, "removeadmin " .. BOB, "tp 3", "balance", "c" }
for _, r in ipairs(ROOT) do
    T("root", "?root " .. r, function(new)
        local w = std(new); w.spawn(1, 1); w.tick(5); w.cmd(0, "?root " .. r); w.tick(120)
    end)
    T("root", "?root " .. r .. " by a non-owner does nothing", function(new)
        local w = std(new); w.spawn(1, 1); w.tick(5); local b = w.wallet(ALICE)
        w.cmd(3, "?root " .. r); w.tick(30)
        A(w.exists(1), "admin used root"); A(w.wallet(ALICE) == b, "admin changed money via root")
    end)
end
for _, r in ipairs({ "forcetps abc", "setlimit x", "forcecull y", "vblock nan", "addbalance 1 z", "vteleport 1 a b c",
    "explode 1 2", "uimove main x y", "cfgset LAG_MAX_COST abc", "cfgset NOPE 1", "cfgset OWNERS 1",
    "cfgset ANTILAG_ENABLED maybe", "sethp 1 1e999", "chown 99 1", "dumpgroup 99", "zzz" }) do
    T("root", "rejects ?root " .. r, function(new)
        local w = std(new); w.spawn(1, 1); w.cmd(0, "?root " .. r); w.tick(120)
        w.cmd(1, "?balance"); A(has(w.output(1), "You have $"), "script broken afterwards")
    end)
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- 13. EVERYTHING TOGETHER: seeded chaos runs with invariants
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local CHAOS = { "?c", "?c all", "?r", "?f", "?vtp", "?goto", "?as", "?pvp", "?hide", "?ui", "?die", "?heal", "?tp %n",
    "?tool %n", "?tool pistol", "?balance", "?pay %p %a", "?requestpay %p %a", "?accept", "?decline", "?cargo", "?deliver",
    "?help", "?man pay", "?admins", "?rules", "?c && ?tp %n && ?r", "?kill %p", "?warn %p spam", "?freeze %p",
    "?hold %p", "?unfreeze %p", "?bring %p", "?tpp %p", "?setlimit %p %n", "?setlimit %n", "?nuke p %n", "?dbg %n",
    "?perf", "?antilag trigger", "?antilag %a", "?flares", "?msg %p hi", "?root dump", "?root forcetps %a",
    "?root forcetps off", "?revoke %p", "?auth", "?noworkshop", "?despawn %p", "?ban %p", "?unban %s", "?zzz",
    "?root kill %n", "?root setbalance %n %a", "?root cfgset LAG_MAX_COST %a", "?root resetantilag" }
local NAMES = { "Owner", "Alice", "Bob", "Carl", "Dave", "al", "zz", "0", "1", "2", "3", "99" }
local AMTS = { "1", "50", "500", "-5", "abc", "1e999", "0", "30", "5" }
local IDS = { [0] = OWNER, [1] = ALICE, [2] = BOB, [3] = CARL, [4] = "76561190000000004" }
local PN = { [0] = "Owner", [1] = "Alice", [2] = "Bob", [3] = "Carl", [4] = "Dave" }
for seed = 1, 120 do
    T("chaos", "seed " .. seed, function(new)
        local w = std(new)
        local rng = seed * 7919
        local function rnd(n) rng = (rng * 1103515245 + 12345) % 2147483648; return rng % n + 1 end
        local maxAnn = 0
        for step = 1, 1200 do
            local peer = rnd(5) - 1
            local r = rnd(1000)
            if not w.players[peer] then
                if r < 300 then w.join(peer, IDS[peer], PN[peer], peer == 0 or peer == 3); w.cmd(peer, "?noworkshop") end
            elseif r <= 120 then
                local c = CHAOS[rnd(#CHAOS)]
                c = c:gsub("%%p", function() return NAMES[rnd(#NAMES)] end):gsub("%%n", function() return tostring(rnd(16)) end)
                    :gsub("%%a", function() return AMTS[rnd(#AMTS)] end):gsub("%%s", function() return IDS[rnd(5) - 1] end)
                w.cmd(peer, c)
            elseif r <= 150 then
                w.spawn(peer, rnd(4), { voxels = rnd(12000), sim = rnd(5) > 1, stallMs = rnd(10) == 1 and rnd(4000) or nil })
            elseif r <= 170 then
                w.chat(peer, "msg " .. step)
            elseif r <= 180 then
                local o = w.char(peer)
                if o then o.dead = true; w.call("onPlayerDie", tonumber(IDS[peer]), PN[peer], peer, false, true) end
            elseif r <= 195 then
                local o = w.char(peer); if o and o.dead then w.respawn(peer) end
            elseif r <= 200 and peer ~= 0 then
                w.leave(peer)
            elseif r <= 202 then
                local gids = {}
                for gid in pairs(w.groups) do gids[#gids + 1] = gid end
                table.sort(gids)
                if #gids > 0 then w.server.despawnVehicleGroup(gids[rnd(#gids)], true) end
            elseif r <= 203 then
                w.http(reply({ "t=warn&steam_id=" .. IDS[rnd(5) - 1] .. "&reason=x&by=d" }))
                w.http("v=1\n" .. IDS[rnd(5) - 1] .. "\n", "/verified")
            elseif r == 204 then
                w.call("onCreate", false)
            end
            if step % 400 < 60 then w.frameMs = ({ 16, 33, 60, 120 })[rnd(4)] else w.frameMs = 16 end
            if rnd(300) == 1 then w.clock = w.clock + rnd(3000) end
            local a = w.stats.announce
            w.tick(1)
            maxAnn = math.max(maxAnn, w.stats.announce - a)
        end
        if w.players[0] then w.cmd(0, "?root forcetps off") end
        w.frameMs = 16; w.tick(300)
        for sid, bal in pairs(w.env.g_savedata.wallet) do
            A(type(bal) == "number" and bal == bal and bal ~= math.huge and bal ~= -math.huge, "bad wallet " .. sid .. "=" .. tostring(bal))
        end
        A(w.stats.deliberateUndone == 0, "a ?die/?kill was undone")
        A(maxAnn <= 140, "a single tick sent " .. maxAnn .. " announces")
        for peer = 1, 2 do
            if w.players[peer] and w.players[peer].auth then
                w.cmd(peer, "?balance")
                A(has(w.output(peer), "You have $"), "peer " .. peer .. " got no reply")
                w.cmd(peer, "?c all"); w.tick(2)
                A(w.groupCount(peer) == 0, "peer " .. peer .. " has " .. w.groupCount(peer) .. " creations ?c all can't reach")
            end
        end
    end)
end

print(string.format("\n%-22s %6s %6s", "component", "pass", "fail"))
for _, c in ipairs(order) do print(string.format("%-22s %6d %6d", c, byComp[c].pass, byComp[c].fail)) end
print(string.format("%-22s %6d %6d", "TOTAL", results - #failures, #failures))
for i = 1, math.min(#failures, 40) do print("\nFAIL " .. failures[i]) end
if #failures > 40 then print("\n... and " .. (#failures - 40) .. " more") end
os.exit(#failures == 0 and 0 or 1)
