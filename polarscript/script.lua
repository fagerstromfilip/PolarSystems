--[[
██████╗  ██████╗ ██╗      █████╗ ██████╗ ███████╗ ██████╗██████╗ ██╗██████╗ ████████╗
██╔══██╗██╔═══██╗██║     ██╔══██╗██╔══██╗██╔════╝██╔════╝██╔══██╗██║██╔══██╗╚══██╔══╝
██████╔╝██║   ██║██║     ███████║██████╔╝███████╗██║     ██████╔╝██║██████╔╝   ██║
██╔═══╝ ██║   ██║██║     ██╔══██║██╔══██╗╚════██║██║     ██╔══██╗██║██╔═══╝    ██║
██║     ╚██████╔╝███████╗██║  ██║██║  ██║███████║╚██████╗██║  ██║██║██║        ██║
╚═╝      ╚═════╝ ╚══════╝╚═╝  ╚═╝╚═╝  ╚═╝╚══════╝ ╚═════╝╚═╝  ╚═╝╚═╝╚═╝        ╚═╝
--]]


--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- CONFIG
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local CONFIG                = {
    SERVER_NAME                    = "(server name)",
    SCRIPT_NAME                    = "PolarScript",
    SCRIPT_VERSION                 = "0.9.0-beta.1",
    DEFAULT_VEHICLE_LIMIT          = 1,
    UI_REFRESH_TICKS               = 30,
    RECONCILE_INTERVAL_TICKS       = 18000,
    HEAL_CHECK_TICKS               = 6,
    TPS_WINDOW_TICKS               = 60,
    DESPAWN_VEHICLES_ON_LEAVE      = true,
    APPLY_PER_TICK                 = 4,
    FLIP_Y_OFFSET                  = 2.0,
    VTP_HEIGHT                     = 5.0,
    VTP_VERIFY_TOLERANCE           = 15.0,
    VTP_MOVED_MIN                  = 5.0,
    VTP_VERIFY_DELAY_MS            = 300,
    TP_VERIFY_DELAY_MS             = 100,
    GOTO_SEAT_DELAY_MS             = 1500,
    CHAR_DESPAWN_RETRY_MS          = 500,
    CHAR_DESPAWN_MAX_TRIES         = 5,
    MARKER_VERIFY_DELAY_MS         = 1000,
    -- Over-limit despawns wait this long instead of tearing the old group down inside the very
    -- frame the new one is spawning in. Instant despawn of a loaded, simulating group is one of the
    -- most expensive things an addon can ask the engine for, and stacking it on top of a fresh
    -- spawn's own load is what made every spawn-while-already-spawned stall.
    LIMIT_DESPAWN_DELAY_MS         = 250,
    -- Floor between two rebuilds of the same group marker. Without it every body of a multi-body
    -- creation rebuilds the one shared marker as it loads, all in the spawn frame.
    MARKER_RETRY_MS                = 250,
    CMD_SUGGEST_MIN_CORRECT        = 0.65,
    CMD_SUGGEST_PREFIX_WEIGHT      = 0.15,
    CMD_CHAIN_ENABLED              = true,
    CMD_CHAIN_SEPARATOR            = "&&",
    CMD_CHAIN_MAX                  = 6,
    CHAT_TAGS_ENABLED              = true,
    CHAT_BUFFER_SIZE               = 129,
    DEFAULT_UI_ON                  = true,
    DEFAULT_ANTISTEAL              = true,
    DEFAULT_PVP                    = false,

    ANTILAG_ENABLED                = true,
    SPAWN_POPUP                    = true,

    LAG_W_VOXELS                   = 1.0,
    LAG_W_MASS                     = 2.0,
    LAG_W_COMPONENTS               = 15.0,
    LAG_W_SUBBODY                  = 400.0,

    LAG_PLAYER_FACTOR              = 0.15,
    LAG_AGE_WEIGHT                 = 0.5,
    LAG_AGE_DECAY                  = 600,

    LAG_MAX_COST                   = 240000,

    MAX_SUBBODIES_PER_GROUP        = 25,
    MAX_BLOCKS_PER_GROUP           = 100000,
    -- How long a spawn may FREEZE the server while it loads, not how long it takes to load. The
    -- freeze is wall time minus the time the ticks that ran in between would normally take, so a
    -- creation that streams in over a few healthy seconds is fine, while one that stalls the server
    -- is caught however long the stall lasts.
    ANTILAG_MAX_SPAWN_TIME_SEC     = 2.5,

    ANTILAG_COUNTDOWN_SEC          = 3,

    -- Measured in game ticks, not wall time, so a spawn that froze the server can't age out of its
    -- own grace window during the very freeze it caused.
    LAG_SPAWN_GRACE_TICKS          = 300,

    ANTILAG_NORMAL_TPS             = 40,
    ANTILAG_CRITICAL_TPS           = 10,
    ANTILAG_CRITICAL_SUSTAIN_SEC   = 5,

    -- A single frame at least this long is a hitch (autosave, a join, a spawn), not sustained load.
    -- A window is only counted as lag when it is still slow with its longest frame taken out.
    ANTILAG_HITCH_FRAME_MS         = 250,
    -- Consecutive slow windows (about a second each) before the normal tier picks a group.
    ANTILAG_CONFIRM_WINDOWS        = 2,
    -- After a cull, fresh windows measured before judging whether it helped.
    ANTILAG_VERIFY_WINDOWS         = 2,
    -- A cull counts as having helped if TPS rose by at least this factor or became healthy.
    ANTILAG_IMPROVE_RATIO          = 1.15,
    -- Pause after a cull that did not help, doubled for every further one in a row (capped).
    ANTILAG_BACKOFF_SEC            = 60,
    ANTILAG_BACKOFF_MAX_SEC        = 600,
    -- If PolarScript's own callbacks use this share of wall time, the lag is the script, not vehicles.
    ANTILAG_SCRIPT_SHARE_MAX       = 0.5,
    -- Critical tier removes one group, then measures this many ticks before deciding on the next.
    ANTILAG_CRIT_STEP_TICKS        = 20,

    -- Minimum ticks between two full chat redraws, so a burst of chat costs one redraw.
    CHAT_REDRAW_MIN_TICKS          = 10,

    NUKE_MAGNITUDE                 = 10.0,
    GRID_SPACING                   = 12.0,
    HYPER_GRID                     = 5,
    MEGA_GRID                      = 9,
    NUKE_PER_TICK                  = 15,

    PROFANITY_BAN                  = true,
    MAX_LIMIT                      = 10,
    -- Off by default: Stormworks keeps spawned vehicles alive across a script reload on its own, and
    -- onVehicleLoad already re-links them into `groups` when that happens. Turning this on wipes every
    -- vehicle on EVERY onCreate, including plain ?reload_scripts, with no way for the addon to tell that
    -- case apart from a real restart. Use the ?root cleanvehicles command for a deliberate one-off wipe.
    CLEAN_VEHICLES_ON_LOAD         = false,

    INIT_GAME_SETTINGS             = {
        clear_fow             = true,
        map_show_players      = false,
        map_show_vehicles     = false,
        unlock_all_islands    = true,
        unlock_all_components = true,
        despawn_on_leave      = true,
        infinite_ammo         = true,
    },

    AUTO_DESPAWN_DROPPED_EQUIPMENT = true,
    DESPAWN_NPCS_ON_LOAD           = true,

    MAX_NON_ADMIN                  = 19,

    WARNS_BEFORE_KICK              = 3,
    KICKS_BEFORE_BAN               = 3,

    -- PolarManager link (kt/polarmanager/README.md, "Stormworks HTTP shim"). With
    -- HTTP_ENABLED the script polls PolarManager on 127.0.0.1:HTTP_PORT every HTTP_POLL_SEC:
    -- chat, joins/leaves, moderation and ?link go up, chat and moderation from Discord and
    -- Minecraft come back. HTTP_TOKEN is this server's PolarManager token. It is copied in
    -- on the server (docs/games.md) and never committed; empty = the link stays off.
    HTTP_ENABLED                   = false,
    HTTP_PORT                      = 8080,
    HTTP_TOKEN                     = "",
    HTTP_POLL_SEC                  = 2,
    -- Verified (linked to Discord) and admin lists are fetched this often.
    HTTP_LISTS_SEC                 = 60,
    -- Player count heartbeat for PolarBot's /server status.
    HTTP_STATUS_SEC                = 30,
    -- A request without a reply after this long is given up (its events are sent again).
    HTTP_TIMEOUT_SEC               = 15,
    HTTP_QUEUE_MAX                 = 200,
    -- At most this many events per poll (PolarManager's limit is 32) and this long a path.
    HTTP_MAX_RECORDS               = 32,
    HTTP_MAX_PATH                  = 4000,
    HTTP_MAX_MSG_LEN               = 200,
    -- Players whose Discord ranks include this one count as boosters ([Booster] tag).
    HTTP_BOOSTER_RANK              = "booster",

    OWNERS                         = { ["76561198305443102"] = true },
    ADMINS                         = {},
    MODERATORS                     = {},

    TELEPORT_ARID_DLC              = true,

    HOLD_RADIUS                    = 3.0,
    HOLD_HEIGHT                    = 1.0,
    FREEZE_UPDATE_TICKS            = 3,

    ECONOMY_ENABLED                = true,
    ECONOMY_STARTING_BALANCE       = 500,
    PAYREQUEST_TTL_SEC             = 300,
    -- With PvP on, ?heal and turning PvP off are refused for this long after taking damage, and
    -- while dead: otherwise both are an instant escape from any fight you're losing.
    PVP_COMBAT_LOCK_SEC            = 30,

    -- Pay is almost all distance: measured on the live map, the old flat $50 base made a 170 m hop
    -- pay $51 every 60 s (the best money in the game), while the $600 cap flattened every Arctic
    -- run. At ~60 km/h this works out to roughly $900 an hour whatever the route, more for faster craft.
    CARGO_PAYOUT_BASE              = 20,
    CARGO_PAYOUT_PER_KM            = 15,
    CARGO_PAYOUT_CAP               = 2500,
    -- Destinations closer than this are never picked (on this map that rules out the next-door
    -- pairs like North Harbour Terminal -> Dock, 0.17 km apart).
    CARGO_MIN_DISTANCE_KM          = 2,
    CARGO_PICKUP_RADIUS            = 40.0,
    CARGO_DELIVERY_RADIUS          = 40.0,
    CARGO_COOLDOWN_SEC             = 60,
    -- How often active jobs are checked for delivery (and for teleporting), in ticks.
    CARGO_CHECK_TICKS              = 60,
    -- Faster than anything a player can build flies (m/s); a container covering more ground than
    -- this between two checks was teleported.
    CARGO_MAX_SPEED                = 400,
    -- Containers one player can have out on a job at once (all going to the same place).
    CARGO_MAX_PER_PLAYER           = 5,
    -- Containers on the map at once, server-wide.
    CARGO_MAX_ACTIVE               = 30,

    TP_SEAT_RADIUS                 = 40.0,

    TOOL_PRICE_OUTFIT              = 150,
    TOOL_PRICE_WEAPON              = 100,
    TOOL_PRICE_ITEM                = 40,
    -- Ammo used to cost the same as the gun it goes in.
    TOOL_PRICE_AMMO                = 25,
}

local SLURS                 = {
    ["nigger"] = true,
    ["nigga"]  = true,
    ["faggot"] = true,
    ["fag"]    = true,
    ["retard"] = true,
    ["chink"]  = true,
    ["spic"]   = true,
    ["kike"]   = true,
}

local NOTIFY                = {
    GREEN  = 4,
    YELLOW = 2,
    ORANGE = 1,
    RED    = 3,
}

local MADE_BY_EXCEPTIONS    = {
    ["TAJIN"] = true,
}

local TELEPORT_NAMES_DLC    = {
    "Multiplayer Hangar", "Multiplayer Dock", "Creative Island", "O'Neill", "Harrison",
    "North Harbour Terminal", "North Harbour Dock", "Arctic Hangar", "Arctic Dock",
    "Uran Wind", "Clarke Hangar", "30 Dollar Train Yard", "FJ Warner Dock",
    "Etrain Terminal", "FJ Warner Hangar", "Endair",
}
local TELEPORT_NAMES        = {
    "Multiplayer Hangar", "Multiplayer Dock", "Creative Island", "O'Neill", "Harrison",
    "North Harbour Terminal", "North Harbour Dock", "Arctic Hangar", "Arctic Dock",
}

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- UI IDs / positions
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- One table rather than fifteen locals: the main chunk sits at Lua's 200-local cap.
local UI                    = {
    MAIN = 9001, CENTER = 9003, COUNTDOWN = 9005, ANTILAG_NORMAL = 9006, ANTILAG_CRITICAL = 9007,
    X_MAIN = -0.91, Y_MAIN = 0.63,
    X_CENTER = 0.0, Y_CENTER = 0.0,
    X_COUNTDOWN = 0.0, Y_COUNTDOWN = 0.15,
}
UI.X_ANTILAG_NORMAL         = UI.X_MAIN
UI.Y_ANTILAG_NORMAL         = UI.Y_MAIN - 0.60
UI.X_ANTILAG_CRITICAL       = UI.X_MAIN
UI.Y_ANTILAG_CRITICAL       = UI.Y_MAIN - 0.50

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- STATE (in-memory)
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local players               = {}
local steamToPeer           = {}
local groups                = {}
local vehicleToGroup        = {}
local vehicleCost           = {}
local vehicleVoxels         = {}
local pendingApply          = {}
local popupCache            = {}
local frozen                = {}
local nukeQueue             = {}
local blockedGroups         = {}
local looseEquipment        = {}
local pendingDestroy        = {}
local pendingVtpVerify      = {}
local pendingTpVerify       = {}
local pendingCharDespawn    = {}
local pendingLimit          = {}
-- Per-vehicle analyzeVehicle() results measured during the spawn preflight, handed to
-- onVehicleLoad so the same vehicle isn't put through getVehicleComponents twice per spawn.
local spawnAnalysis         = {}

-- What antilag actually measures, as opposed to what it guesses from a vehicle's size. Kept in one
-- table: the main chunk is close to Lua's 200-local cap.
local LAG                   = {
    lastTickMs      = 0,   -- wall time of the previous onTick, for per-frame timing
    windowMaxFrame  = 0,   -- longest single frame in the current TPS window
    windowScriptMs  = 0,   -- time spent inside PolarScript's own callbacks this window
    scriptShare     = 0,   -- last window: share of wall time used by PolarScript itself
    lastWindowHitch = false, -- last window was slow only because of one long frame
    slowWindows     = 0,   -- consecutive windows that were slow without being a hitch
    windowSeq       = 0,   -- increments once per finished TPS window
    verify          = nil, -- { tpsBefore, afterSeq, group_id } while judging the last cull
    backoffUntilMs  = 0,   -- normal tier paused until then after culls that didn't help
    ineffective     = 0,   -- culls in a row that didn't improve TPS
    critQueue       = nil, -- critical tier: worst-first list of groups still allowed to go
    critStepMs      = 0,
    critStepTick    = 0,
    chatRedraw      = false, -- a player's chat line arrived, the buffer needs a full reprint
    chatRedrawTick  = -1000,
}

local HTTP                  = {
    -- Event records ("t=chat&steam_id=...") waiting for the next poll.
    queue = {},
    -- The poll waiting for its reply: { path, records, sentMs }.
    inflight = nil,
    -- List request path -> "verified" | "admins", and when each list was last asked for.
    lists = {},
    listsSent = {},
    pollTimer = 0,
    listsTimer = 0,
    statusTimer = 0,
    dropped = 0,
    failures = 0,
    -- steam_id -> end of a tempban / mute in server.getTimeMillisec() (mute 0 = until lifted).
    -- Session only: PolarManager sends the sanctions in force again when a player joins.
    tempbans = {},
    mutes = {},
}

local verifiedSet           = {}
local adminSet              = {}
local bannedSet
local boosterSet            = {}
chatMessages                = {}
local teleportCache         = nil
local cargoZoneCache        = nil

local globalLimit           = CONFIG.DEFAULT_VEHICLE_LIMIT
local lastPlayerCount       = 0

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- COUNTERS / TIMERS
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local TIMER                 = {
    tickCount = 0,
    uiTimer = 0,
    healTimer = 0,
    cargoTimer = 0,
    tpsTimer = 0,
    freezeTimer = 0,
    dbgHeartbeatTimer = 0,
    reconcileTimer = 0,
    tpsLastMs = 0,
    tpsNow = 60,
    tpsAvg = 60,
    startMs = 0,
    antilagNormalTps = nil,
    criticalWasHealthy = true,
    criticalSinceMs = 0,
    antilagNormalUiShown = false,
    antilagCriticalUiShown = false,
}

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- PERSISTENT STATE
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- Verified in the game binary: the engine runs script.lua first and only then loads the saved
-- g_savedata (saves/<save>/script_data/) over the top, before onCreate. So anything set up here at
-- load time is thrown away on an existing world, and keys added by a newer script version are simply
-- missing from an older save. initSavedata() is therefore run again at the very start of onCreate;
-- without that, the first join after an update indexed a nil table and stopped the addon, and the
-- saved banlist and vehicle limit were ignored.
local function initSavedata()
    g_savedata                  = type(g_savedata) == "table" and g_savedata or {}
    for _, key in ipairs({ "playtime", "pvp", "antisteal", "warns", "kicks", "wallet", "markerIds",
        -- steam_id -> true once warned or revoked; ?noworkshop stays closed to them for good
        "revoked",
        -- group_id -> owner_steam only; everything else about a group is re-derived from the engine
        "groups",
        -- the one banlist, steam_id -> true, enforced by kick at join so ?unban fully reverses it
        "bans",
        -- ?setlimit per-player values
        "limits",
        -- ?workshop per-player exceptions, steam_id -> true
        "workshopAllowed",
        -- active cargo jobs, steam_id -> job (container vehicle id, destination, pay)
        "cargo" }) do
        if type(g_savedata[key]) ~= "table" then g_savedata[key] = {} end
    end
    bannedSet = g_savedata.bans
    globalLimit = tonumber(g_savedata.globalLimit) or CONFIG.DEFAULT_VEHICLE_LIMIT
    -- ?antilag on/off and threshold, kept across reloads like the vehicle limit.
    if type(g_savedata.antilagEnabled) == "boolean" then CONFIG.ANTILAG_ENABLED = g_savedata.antilagEnabled end
    TIMER.antilagNormalTps = tonumber(g_savedata.antilagNormalTps)
end
initSavedata()

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- UTILITIES
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

-- Appends one line to the rolling chat log, dropping the oldest once it is full. A target
-- of nil means everyone sees it, otherwise only that peer does.
function logChat(name, msg, target)
    chatMessages[#chatMessages + 1] = { name = name, msg = msg, target = target }
    while #chatMessages > CONFIG.CHAT_BUFFER_SIZE do
        table.remove(chatMessages, 1)
    end
end

-- Announces to everyone and records it, so the line survives the next chat redraw. Sent once,
-- straight away: only a player's own chat line leaves an untagged engine copy behind that needs
-- the whole buffer reprinted over it. Script output used to trigger that full reprint too, which
-- turned every single "say" into CHAT_BUFFER_SIZE announces to every player.
function broadcast(name, msg)
    if CONFIG.CHAT_TAGS_ENABLED then logChat(name, msg, nil) end
    server.announce(name, msg, -1)
end

-- Announces to one player (or everyone for -1/nil) and records it, so command output isn't
-- scrolled away by the next redraw.
function announceTo(name, msg, peer_id)
    if peer_id == -1 then peer_id = nil end
    if CONFIG.CHAT_TAGS_ENABLED then logChat(name, msg, peer_id) end
    server.announce(name, msg, peer_id or -1)
end

-- Reprints the whole buffer, pushing the engine's own untagged copy of the newest
-- message up out of the visible chat window so only the tagged version is on screen.
-- Targeted lines replay only to their owner, so each player sees a coherent window.
-- Only ever run for a player's chat line, and at most once per CHAT_REDRAW_MIN_TICKS.
function printChatMessages()
    for i = 1, #chatMessages do
        local e = chatMessages[i]
        server.announce(e.name, e.msg, e.target or -1)
    end
end

local function say(peer_id, msg)
    announceTo("[" .. CONFIG.SERVER_NAME .. "]", msg, peer_id)
end

local function notify(peer_id, title, msg, kind)
    server.notify(peer_id, title, msg, NOTIFY[kind] or NOTIFY.YELLOW)
end

-- Broadcasts a colored toast to every currently connected player, and records a flattened copy
-- in the chat buffer so the event has a trace once the toast itself has faded.
local function broadcastNotify(title, msg, kind)
    for peer_id in pairs(players) do
        notify(peer_id, title, msg, kind)
    end
    broadcast("[" .. title .. "]", (msg:gsub("\n", " | ")))
end

local queueHttpEvent

-- Sends a leveled debug message to admins whose debug level meets the threshold.
local function dbgLog(level, tag, msg)
    for peer_id, p in pairs(players) do
        if canAdmin(p) and (p.dbgLevel or 0) >= level then
            announceTo("[DBG" .. level .. "/" .. tag .. "]", msg, peer_id)
        end
    end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- CRASH FIREWALL
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- Every engine-invoked callback (onTick, onCustomCommand, onPlayerJoin, ...) is a thin wrapper
-- around an _impl function, run through this.
--
-- Confirmed against the game binary: the addon sandbox's base library has no pcall (only ipairs,
-- next, pairs, tonumber, tostring, type), and when a callback errors the engine stops calling
-- onTick for the rest of the session and tells every player to ?reload_scripts. So the pcall
-- branch below never runs on the current game; it is kept only in case a future build adds pcall.
-- What actually keeps the script alive is that inputs are validated where they enter (commands,
-- root arguments, relay replies, cfgset) so nothing downstream can raise an error.
--
-- It also times every callback, which is how antilag tells "the server is slow because of
-- PolarScript" apart from "the server is slow because of vehicles".
local HAS_PCALL = type(pcall) == "function"
local crashCounts = {}

local callDepth = 0

local function protectedCall(name, fn, ...)
    -- Only the outermost call is timed: a command chain or ?root re-enters through here and would
    -- otherwise be counted twice.
    local outer = callDepth == 0
    local t0 = outer and server.getTimeMillisec() or 0
    callDepth = callDepth + 1
    local ok, err = true, nil
    if HAS_PCALL then
        ok, err = pcall(fn, ...)
    else
        fn(...)
        ok = nil
    end
    callDepth = callDepth - 1
    if outer then LAG.windowScriptMs = LAG.windowScriptMs + (server.getTimeMillisec() - t0) end
    if ok == false then
        crashCounts[name] = (crashCounts[name] or 0) + 1
        dbgLog(1, "CRASH", name .. " errored (#" .. crashCounts[name] .. " this session): " .. tostring(err))
        for peer_id, p in pairs(players) do
            if p.is_admin then
                notify(peer_id, "Script Error", name .. " failed and was contained: " .. tostring(err), "RED")
            end
        end
    end
    return ok
end

-- Calls a server.* API function only if it exists on this build, warning admins and returning false otherwise.
local function safeServer(fnName, ...)
    local fn = server[fnName]
    if type(fn) ~= "function" then
        dbgLog(1, "ERROR", "server." .. fnName .. " is unavailable in this build, skipped")
        for peer_id, p in pairs(players) do
            if p.is_admin then
                notify(peer_id, "Script Error",
                    "server." .. fnName .. " is unavailable, a feature relying on it was skipped.", "RED")
            end
        end
        return false
    end
    fn(...)
    return true
end

-- Like safeServer but also returns the wrapped call's result value(s).
local function safeServerQuery(fnName, ...)
    local fn = server[fnName]
    if type(fn) ~= "function" then
        dbgLog(1, "ERROR", "server." .. fnName .. " is unavailable in this build, skipped")
        return false
    end
    return true, fn(...)
end

local function onOff(v) return v and "on" or "off" end

local function fmtHMSShort(seconds)
    local s   = math.floor(seconds or 0)
    local h   = math.floor(s / 3600)
    local m   = math.floor((s % 3600) / 60)
    local sec = s % 60
    return h .. "h " .. m .. "m " .. sec .. "s"
end

local function fmtCost(c) return string.format("%.0f", c or 0) end

-- Returns math.huge instead of crashing on any missing/malformed input, so a "within range?"
-- check downstream just reads as "too far" rather than indexing nil.
local function dist3(a, b)
    if not a or not b or not a[1] or not a[2] or not a[3] or not b[1] or not b[2] or not b[3] then
        return math.huge
    end
    local dx, dy, dz = a[1] - b[1], a[2] - b[2], a[3] - b[3]
    return math.sqrt(dx * dx + dy * dy + dz * dz)
end

local function getP(peer_id) return players[peer_id] end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- WALLET
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local function fmtMoney(n) return string.format("%.0f", n or 0) end

-- Parses a money amount from chat: whole dollars only, and never inf/nan. tonumber("1e999") is
-- inf, which ?pay would otherwise happily add to a wallet and save for good.
local function parseAmount(raw)
    local n = tonumber(raw)
    if not n or n ~= n or n == math.huge or n == -math.huge then return nil end
    n = math.floor(n)
    if math.abs(n) > 1e12 then return nil end
    return n
end

-- Reads a player's wallet balance, initializing it to the configured starting amount on first access.
local function getBalance(steam_id)
    g_savedata.wallet = g_savedata.wallet or {}
    if g_savedata.wallet[steam_id] == nil then
        g_savedata.wallet[steam_id] = CONFIG.ECONOMY_STARTING_BALANCE
    end
    return g_savedata.wallet[steam_id]
end

local function hasBalance(steam_id, amount)
    return getBalance(steam_id) >= (amount or 0)
end

-- Sets a player's wallet balance, clamped to a minimum of zero.
local function setBalance(steam_id, amount)
    g_savedata.wallet = g_savedata.wallet or {}
    g_savedata.wallet[steam_id] = math.max(0, amount or 0)
    return g_savedata.wallet[steam_id]
end

local function addBalance(steam_id, amount)
    return setBalance(steam_id, getBalance(steam_id) + (amount or 0))
end

-- Subtracts from a player's balance only if they can afford it, returns false otherwise.
local function deductBalance(steam_id, amount)
    if not hasBalance(steam_id, amount) then return false end
    g_savedata.wallet[steam_id] = getBalance(steam_id) - amount
    return true
end

local function isModerator(p)
    return p ~= nil and CONFIG.MODERATORS[p.steam_id] == true
end

local function isOwner(p)
    return p ~= nil and CONFIG.OWNERS[p.steam_id] == true
end

-- True if this player may run admin-tier commands. Owners count even if the game's own
-- admin flag never took, and a root run bypasses the check entirely.
function canAdmin(p)
    return p ~= nil and (p.is_admin == true or p.rootBypass == true or isOwner(p))
end

-- True if this player may run moderator-tier commands.
function canModerate(p)
    return p ~= nil and (canAdmin(p) or isModerator(p))
end

-- Resolves a player's display rank by checking owner, admin, moderator, booster, then authed status in priority order.
local function rankOf(p)
    if not p then return "GUEST" end
    if CONFIG.OWNERS[p.steam_id] then return "OWNER" end
    if p.is_admin then return "ADMIN" end
    if isModerator(p) then return "MODERATOR" end
    if boosterSet[p.steam_id] then return "BOOSTER" end
    if p.authed then return "PLAYER" end
    return "GUEST"
end

-- Bracketed rank tag shown in front of a player's name in chat, same priority order as rankOf.
local function chatRankTag(p)
    if not p then return "[Player]" end
    if CONFIG.OWNERS[p.steam_id] then return "[Owner]" end
    if p.is_admin then return "[Admin]" end
    if isModerator(p) then return "[Mod]" end
    if boosterSet[p.steam_id] then return "[Booster]" end
    return "[Player]"
end

-- Grants admin/auth status to a peer based on the configured owner/admin/verified sets and syncs it to the server.
-- True if this steam_id is an admin by any of the three sources PolarScript recognizes.
local function isAdminSteam(steam_id)
    return (adminSet[steam_id] or CONFIG.OWNERS[steam_id] or CONFIG.ADMINS[steam_id]) == true
end

local function applyAccess(peer_id)
    local p = players[peer_id]
    if not p then return end
    local isAdmin = isAdminSteam(p.steam_id)
    if isAdmin then
        if not p.is_admin then
            p.is_admin = true
            safeServer("addAdmin", peer_id)
        end
        if not p.authed then
            p.authed = true
            server.addAuth(peer_id)
        end
    elseif verifiedSet[p.steam_id] then
        if not p.authed then
            p.authed = true
            server.addAuth(peer_id)
        end
    end
end

local function applyAccessToAll()
    for peer_id in pairs(players) do applyAccess(peer_id) end
end

local function urlEncode(s)
    return (tostring(s):gsub("[^%w%-%._~]", function(c)
        return string.format("%%%02X", string.byte(c))
    end))
end

-- Decodes percent-escapes from a relay reply field back into plain text.
local function urlDecode(s)
    return (tostring(s):gsub("%%(%x%x)", function(hex)
        return string.char(tonumber(hex, 16))
    end))
end

-- A Steam64 id of an individual account; anything else would get a whole batch refused.
function HTTP.isSteam(s)
    return type(s) == "string" and s:match("^7656119%d%d%d%d%d%d%d%d%d%d$") ~= nil
end

-- Control characters out (newlines kept with keepLines), length capped: PolarManager refuses a
-- whole batch when one record is invalid, so nothing a player typed may make one invalid.
function HTTP.clean(s, max, keepLines)
    s = tostring(s or ""):gsub(keepLines and "[\0-\9\11-\31\127]" or "%c", " ")
    if #s > max then s = s:sub(1, max) end
    return s
end

-- A display name for PolarManager: one line, 1..64 characters.
function HTTP.name(s)
    local n = HTTP.clean(s, 64)
    if n == "" then n = "?" end
    return n
end

-- Queues one event for the next poll as a record "t=<kind>&key=value&...", values
-- percent-encoded (kt/polarmanager/README.md). The oldest is dropped when the queue is
-- full; an event naming an invalid steam_id is not queued at all.
function queueHttpEvent(kind, fields)
    if not CONFIG.HTTP_ENABLED or CONFIG.HTTP_TOKEN == "" then return end
    local parts = { "t=" .. kind }
    for i = 1, #fields, 2 do
        if fields[i] == "steam_id" and not HTTP.isSteam(fields[i + 1]) then return end
        parts[#parts + 1] = fields[i] .. "=" .. urlEncode(fields[i + 1])
    end
    if #HTTP.queue >= CONFIG.HTTP_QUEUE_MAX then
        table.remove(HTTP.queue, 1)
        HTTP.dropped = HTTP.dropped + 1
    end
    HTTP.queue[#HTTP.queue + 1] = table.concat(parts, "&")
end

-- Reports a moderation action taken on this server to PolarManager, which stores it once and
-- enforces it wherever the player is linked. kind: warn, kick, ban (with duration_sec: a
-- tempban), mute, unban, unmute.
function HTTP.moderation(kind, steam_id, reason, byName, duration_sec)
    local f = { "steam_id", steam_id, "reason", HTTP.clean(reason, 512), "by", HTTP.name(byName) }
    if duration_sec then
        f[#f + 1] = "duration"
        f[#f + 1] = math.floor(duration_sec)
    end
    queueHttpEvent(kind, f)
end

-- Reports something that happened in the game (death, command, vehicle, respawn, server_start) as
-- a game_event. Commands and vehicles are rate-capped; steam_id/name may be nil; text is capped at 256.
local EVENT_GAP_MS = { command = 1000, vehicle = 500 }
HTTP.lastEv = {}
function HTTP.event(kind, steam_id, name, text)
    local gap = EVENT_GAP_MS[kind]
    if gap then
        local now = server.getTimeMillisec()
        if HTTP.lastEv[kind] and now - HTTP.lastEv[kind] < gap then return end
        HTTP.lastEv[kind] = now
    end
    local f = { "kind", kind, "text", HTTP.clean(text or "", 256) }
    if steam_id then f[#f + 1] = "steam_id"; f[#f + 1] = tostring(steam_id) end
    if name then f[#f + 1] = "name"; f[#f + 1] = HTTP.name(name) end
    queueHttpEvent("game_event", f)
end

-- Looks up a group owner's current display name, or "offline" if they're not connected.
local function ownerName(g)
    local op = steamToPeer[g.owner_steam]
    return (op and players[op] and players[op].name) or "offline"
end

-- Everything after the first `skip` words of the raw chat line, spacing kept, capped in length. The
-- engine's arg1..arg3 stop at three words, but the whole line is always there in full_message, so a
-- ban reason or a private message no longer gets cut to two words.
local function restOfLine(full_message, skip, fallback)
    if type(full_message) ~= "string" then return fallback end
    local pos = 1
    for _ = 1, skip do
        local _, e = full_message:find("%S+", pos)
        if not e then return fallback end
        pos = e + 1
    end
    local rest = full_message:sub(pos):match("^%s*(.-)%s*$")
    if rest == "" then return fallback end
    return rest:sub(1, CONFIG.HTTP_MAX_MSG_LEN)
end

-- Resolves a command target: numeric peer_id, exact name match, then partial name match. A partial
-- match only counts when exactly one player matches: "?ban a" used to hit whichever player containing
-- an "a" pairs() happened to visit first.
local function resolveTarget(arg)
    if arg == nil then return nil end
    local asNum = tonumber(arg)
    if asNum and players[asNum] then return asNum end
    local needle = tostring(arg):lower()
    for peer_id, p in pairs(players) do
        if p.name and p.name:lower() == needle then return peer_id end
    end
    local found, count = nil, 0
    for peer_id, p in pairs(players) do
        if p.name and p.name:lower():find(needle, 1, true) then
            found, count = peer_id, count + 1
        end
    end
    if count == 1 then return found end
    return nil
end

-- Staff rank as a number, for "may this caller act on that player" checks.
local function staffLevel(p)
    if not p then return 0 end
    if CONFIG.OWNERS[p.steam_id] then return 3 end
    if p.is_admin or CONFIG.ADMINS[p.steam_id] or adminSet[p.steam_id] then return 2 end
    if CONFIG.MODERATORS[p.steam_id] then return 1 end
    return 0
end

-- A moderation action may only target someone of strictly lower staff rank. Without this a
-- moderator could ban, warn or kill an owner.
local function outranks(caller, target)
    if caller and caller.rootBypass then return true end
    return staffLevel(caller) > staffLevel(target)
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- PROFANITY
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

local LEET = { ["0"] = "o", ["1"] = "i", ["3"] = "e", ["4"] = "a", ["5"] = "s", ["7"] = "t", ["@"] = "a", ["$"] = "s" }

-- Lowercases a word, maps common leetspeak substitutions, and strips non-letters for slur matching.
local function normalizeWord(w)
    w = w:lower()
    w = w:gsub(".", function(ch) return LEET[ch] or ch end)
    w = w:gsub("[^a-z]", "")
    return w
end

-- Scans a message word-by-word (and short-word run concatenation) for normalized slur matches.
-- Each word is checked twice: leet-mapped ("n1gger"), and with every non-letter simply dropped,
-- because mapping alone turned a decorated word like "@word" into "aword" and let it through.
local function containsSlur(message)
    local run = ""
    for word in message:gmatch("%S+") do
        local nw = normalizeWord(word)
        if nw ~= "" and SLURS[nw] then return true end
        local letters = word:lower():gsub("[^a-z]", "")
        if letters ~= "" and SLURS[letters] then return true end

        if nw ~= "" and #nw <= 2 then
            run = run .. nw
            if SLURS[run] then return true end
        else
            run = ""
        end
    end
    return false
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- OWNERSHIP / GROUPS
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

local function countGroupsOwned(steam_id)
    local n = 0
    for _, g in pairs(groups) do
        if g.owner_steam == steam_id then n = n + 1 end
    end
    return n
end

-- Sorted, so every listing of someone's creations (UI panel, ?vtp/?goto hints) is stable rather
-- than in whatever order pairs() happens to produce.
local function groupsOwnedBy(steam_id)
    local list = {}
    for group_id, g in pairs(groups) do
        if g.owner_steam == steam_id then list[#list + 1] = group_id end
    end
    table.sort(list)
    return list
end

-- Finds the longest-standing group_id owned by a steam_id, or nil if they own none. Ties on
-- spawn_ms resolve to the lowest group_id so the pick is stable instead of pairs()-order.
local function oldestGroupOf(steam_id)
    local bestId, bestMs = nil, math.huge
    for group_id, g in pairs(groups) do
        local ms = g.spawn_ms or 0
        if g.owner_steam == steam_id and (ms < bestMs or (ms == bestMs and group_id < bestId)) then
            bestId, bestMs = group_id, ms
        end
    end
    return bestId
end

-- Fetches a vehicle group's tracking record, creating and initializing a fresh one if it doesn't exist yet.
local function getOrCreateGroup(group_id, steam_id)
    local g = groups[group_id]
    if not g then
        g = {
            owner_steam = steam_id,
            vehicles    = {},
            bodyCount   = 0,
            spawn_tick  = TIMER.tickCount,
            spawn_ms    = server.getTimeMillisec(),
            cost        = 0,
            voxels      = 0,
            freshSpawn  = false,
        }
        groups[group_id] = g
        g_savedata.groups[group_id] = { owner_steam = steam_id }
    end
    return g
end

local updateGroupMarker, removeGroupMarker, updatePlayerMarker, removePlayerMarker

-- Destroys a group's vehicles and clears all tracking state for it.
local function destroyGroup(group_id, silent)
    local g = groups[group_id]
    if not g then return false end
    server.despawnVehicleGroup(group_id, true)
    for vehicle_id in pairs(g.vehicles) do
        vehicleToGroup[vehicle_id] = nil
        vehicleCost[vehicle_id] = nil
        vehicleVoxels[vehicle_id] = nil
        pendingApply[vehicle_id] = nil
        spawnAnalysis[vehicle_id] = nil
    end
    groups[group_id] = nil
    g_savedata.groups[group_id] = nil
    removeGroupMarker(group_id)
    -- No server-wide toast: whoever asked for the removal gets a reply, and moderation and antilag
    -- announce their own removals. A toast to every player for every ?c and every logout was noise.
    return true
end

-- Drops a group from every tracking table without touching the (already-gone) vehicles themselves.
-- Used by the reconciliation sweep below, where server.getVehicleGroup already confirmed the group
-- doesn't exist anymore, so calling despawnVehicleGroup on it would just be a wasted no-op call.
local function untrackGroup(group_id)
    local g = groups[group_id]
    if not g then return end
    for vehicle_id in pairs(g.vehicles) do
        vehicleToGroup[vehicle_id] = nil
        vehicleCost[vehicle_id] = nil
        vehicleVoxels[vehicle_id] = nil
        pendingApply[vehicle_id] = nil
        spawnAnalysis[vehicle_id] = nil
    end
    groups[group_id] = nil
    g_savedata.groups[group_id] = nil
    blockedGroups[group_id] = nil
    removeGroupMarker(group_id)
end

-- Periodic self-heal: validates every tracked group still actually exists in the simulation via
-- server.getVehicleGroup, the same ground truth onCreate's reload rehydration trusts. Nothing in
-- normal operation should ever cause drift here (onVehicleDespawn already untracks on the way out),
-- but a missed or out-of-order engine callback over a long session would otherwise accumulate as a
-- permanent phantom group -- one that counts toward the owner's vehicle limit and antilag cost
-- forever despite not existing, with no in-game symptom pointing at why. This closes that off.
local function reconcileGroups()
    local checked, dropped = 0, 0
    for group_id in pairs(groups) do
        checked = checked + 1
        local vidsQueried, vids, vidsOk = safeServerQuery("getVehicleGroup", group_id)
        if vidsQueried and (not vidsOk or not vids or #vids == 0) then
            untrackGroup(group_id)
            dropped = dropped + 1
        end
    end
    if dropped > 0 then
        dbgLog(2, "RECONCILE", "dropped " .. dropped .. "/" .. checked ..
            " tracked group(s) no longer present in the simulation")
    end
end

-- Instantly destroys a group for a hard antilag violation and broadcasts why.
local function smiteHardLimit(group_id, reason)
    local g = groups[group_id]
    if not g then return end
    local nm = ownerName(g)
    blockedGroups[group_id] = true
    destroyGroup(group_id, true)
    broadcastNotify("Antilag", nm .. "'s vehicle was removed: " .. reason .. ".", "ORANGE")
    dbgLog(2, "ANTILAG", "instant smite: group " .. group_id .. " (" .. nm .. "), " .. reason)
end

local function destroyAllGroupsOf(steam_id)
    local ids = groupsOwnedBy(steam_id)
    for i = 1, #ids do destroyGroup(ids[i]) end
    return #ids
end

-- Records a pending countdown-delayed destroy for a group with the reasons to show owner and everyone else.
local function scheduleGroupDestroy(group_id, ownerPeer, ownerReason, publicReason, cancelIfHealthy)
    pendingDestroy[group_id] = {
        deadline_ms = server.getTimeMillisec() + CONFIG.ANTILAG_COUNTDOWN_SEC * 1000,
        ownerPeer = ownerPeer,
        ownerReason = ownerReason,
        publicReason = publicReason,
        cancelIfHealthy = cancelIfHealthy or false,
        tpsBefore = TIMER.tpsNow,
    }
    -- The owner hears it directly, with the reason, instead of only seeing the shared panel.
    if ownerPeer and players[ownerPeer] and cancelIfHealthy then
        notify(ownerPeer, "Antilag",
            "The server is struggling and your vehicle #" .. group_id .. " is the heaviest thing running. " ..
            "It'll be removed in " .. CONFIG.ANTILAG_COUNTDOWN_SEC .. "s unless things recover.", "ORANGE")
    end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- WARN / KICK / BAN
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- Issues a warning and escalates to kick then ban on repeat offenses. Works on a steam_id whether
-- or not that player is connected: a warning from Discord for someone who just logged off used to
-- be acknowledged to the relay and then silently dropped, so leaving the server dodged it. When
-- the player IS connected (target_peer), they're also de-authed and their vehicles despawned, and
-- the kick/ban is carried out; offline, the counts and the relay record are what carry it, and an
-- escalation to ban takes effect through the banlist the next time they try to join.
-- fromRelay: the warning came from PolarManager, which already has it (not reported back).
local function warnSteam(steam_id, name, target_peer, reason, byName, fromRelay)
    reason = (reason and reason ~= "") and reason or "No reason given"
    name = name or steam_id

    g_savedata.warns = g_savedata.warns or {}
    g_savedata.kicks = g_savedata.kicks or {}

    g_savedata.warns[steam_id] = (g_savedata.warns[steam_id] or 0) + 1
    local warnCount = g_savedata.warns[steam_id]
    local tp = target_peer and players[target_peer]

    local removed = destroyAllGroupsOf(steam_id)
    if tp then
        notify(target_peer, "Warned",
            "You've been warned: " .. reason ..
            "\nThat's " .. warnCount .. " of " .. CONFIG.WARNS_BEFORE_KICK .. ". Type ?auth to get building again.", "RED")
        tp.authed = false
        tp.revoked = true
        server.removeAuth(target_peer)
    end
    g_savedata.revoked[steam_id] = true
    broadcast("[MODERATION]", name .. " got a warning" .. (tp and "" or " while offline") .. " (" .. warnCount ..
        " of " .. CONFIG.WARNS_BEFORE_KICK .. "): " .. reason)
    dbgLog(2, "MODERATION", byName .. " warned " .. name .. " (" .. warnCount .. "/" ..
        CONFIG.WARNS_BEFORE_KICK .. ", removed " .. removed .. " vehicle group(s)): " .. reason)
    if not fromRelay then HTTP.moderation("warn", steam_id, reason, byName) end

    if warnCount >= CONFIG.WARNS_BEFORE_KICK then
        g_savedata.warns[steam_id] = 0
        g_savedata.kicks[steam_id] = (g_savedata.kicks[steam_id] or 0) + 1
        local kickCount = g_savedata.kicks[steam_id]

        if kickCount >= CONFIG.KICKS_BEFORE_BAN then
            broadcast("[MODERATION]", name .. " has been kicked " .. CONFIG.KICKS_BEFORE_BAN .. " times and is now banned.")
            dbgLog(2, "MODERATION", name .. " auto-banned (kick #" .. kickCount .. ")")
            if tp then safeServer("kickPlayer", target_peer) end
            bannedSet[steam_id] = true
            HTTP.moderation("ban", steam_id, "auto: " .. CONFIG.KICKS_BEFORE_BAN .. " kicks", byName)
        else
            broadcast("[MODERATION]",
                name .. " hit " .. CONFIG.WARNS_BEFORE_KICK .. " warnings and was kicked (kick " ..
                kickCount .. " of " .. CONFIG.KICKS_BEFORE_BAN .. " before a ban).")
            dbgLog(2, "MODERATION", name .. " auto-kicked (" .. kickCount .. "/" .. CONFIG.KICKS_BEFORE_BAN .. ")")
            if tp then safeServer("kickPlayer", target_peer) end
            HTTP.moderation("kick", steam_id, "auto: " .. CONFIG.WARNS_BEFORE_KICK .. " warnings", byName)
        end
    end
    return true
end

local function warnPlayer(target_peer, reason, byName)
    local tp = players[target_peer]
    if not tp then return false end
    return warnSteam(tp.steam_id, tp.name, target_peer, reason, byName)
end

-- Despawns a player's oldest groups until they're at or under their vehicle limit. Only ever
-- reached from the onTick drain below, never straight off a spawn callback.
local function applyLimit(steam_id)
    local peer_id = steamToPeer[steam_id]
    local p = peer_id and players[peer_id]
    local limit = (p and p.limit) or globalLimit
    while countGroupsOwned(steam_id) > limit do
        local oldestId, oldestTick = nil, math.huge
        for group_id, g in pairs(groups) do
            if g.owner_steam == steam_id and g.spawn_tick < oldestTick then
                oldestId, oldestTick = group_id, g.spawn_tick
            end
        end
        if not oldestId then break end
        dbgLog(2, "LIMIT", "group " .. oldestId .. " (steam " .. steam_id .. ") despawned, over limit " .. limit)
        destroyGroup(oldestId)
        if peer_id then say(peer_id, "You can have " .. limit .. " vehicle" .. (limit == 1 and "" or "s") .. " out at once, so your oldest one was put away.") end
    end
end

-- Queues the limit check instead of running it here. The one caller that matters is onGroupSpawn,
-- and doing the work there meant server.despawnVehicleGroup tearing down a fully loaded group in
-- the same frame the engine was already busy loading the replacement -- two of the heaviest things
-- the simulation does, back to back, which is exactly the stall you feel when you spawn something
-- while you already have something out. The short delay lets the new creation finish loading first;
-- the queue is keyed by owner so a burst of spawns still collapses into one sweep.
local function enforceLimit(steam_id)
    local due = server.getTimeMillisec() + CONFIG.LIMIT_DESPAWN_DELAY_MS
    local existing = pendingLimit[steam_id]
    -- Earliest deadline wins. Extending it on every spawn instead would let someone spawn just
    -- inside the window over and over and never be culled at all; keeping the first one means the
    -- limit is always enforced within one delay of the spawn that first broke it, and applyLimit
    -- despawns as many groups as it takes to catch up in that one sweep.
    if existing == nil or due < existing then pendingLimit[steam_id] = due end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- LAG COST
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

local function normalizeName(s)
    return (s or ""):upper():gsub("^%s+", ""):gsub("%s+$", "")
end

-- Computes a vehicle's lag-cost inputs (voxels, mass, component count) and extracts its "made by" tag if present.
local function analyzeVehicle(vehicle_id)
    local d, ok = server.getVehicleComponents(vehicle_id)
    if not ok or not d then return 0, 0, nil, 0 end
    local voxels = d.voxels or 0
    local mass = d.mass or 0

    local componentCount = 0
    local maker = nil
    if d.components then
        for _, category in pairs(d.components) do
            for _, comp in pairs(category) do
                componentCount = componentCount + 1
                if not maker and comp.name then
                    local m = comp.name:upper():match("MADE BY%s+([%w][%w%s]*)")
                    if m then maker = normalizeName(m) end
                end
            end
        end
    end
    if d.characters then
        for _ in pairs(d.characters) do componentCount = componentCount + 1 end
    end

    local cost = voxels * CONFIG.LAG_W_VOXELS + mass * CONFIG.LAG_W_MASS + componentCount * CONFIG.LAG_W_COMPONENTS
    return cost, voxels, maker, mass
end

local WORKSHOP_AUTHOR_EXCEPTIONS = { ["76561197978239304"] = true }

-- True if this vehicle carries real Workshop authorship metadata for someone other than
-- owner_steam. Unlike the "MADE BY" text-tag check, this cannot be bypassed by simply not
-- tagging a component, since it reads the actual Workshop item data rather than a convention.
-- data.authors can list more than one author (a merge, or Tajin's schematic tool adding itself
-- alongside the vehicle's real original author), so this only clears the vehicle once EVERY
-- listed author is accounted for as either the owner or an exception. One matching author used
-- to be enough to clear the whole vehicle, which meant a genuine third-party co-author riding
-- alongside an excepted one would have gone undetected.
local function isWorkshopCreation(vehicle_id, owner_steam)
    local queried, data, ok = safeServerQuery("getVehicleData", vehicle_id)
    if not queried or not ok or not data or not data.authors or #data.authors == 0 then
        return false
    end
    for _, author in ipairs(data.authors) do
        local sid = tostring(author.steam_id)
        if sid ~= owner_steam and not WORKSHOP_AUTHOR_EXCEPTIONS[sid] then
            return true
        end
    end
    return false
end

-- True when this player may spawn workshop vehicles (and other people's builds): either ?workshop on
-- for everyone, or a ?workshop <player> on exception for them.
local function workshopAllowed(steam_id)
    return g_savedata.workshopAll == true or g_savedata.workshopAllowed[tostring(steam_id)] == true
end

local function normalTpsThreshold()
    return TIMER.antilagNormalTps or CONFIG.ANTILAG_NORMAL_TPS
end

-- Scales a group's raw lag cost by subbody count, current player count, and a decaying age bonus.
local function effectiveCost(group_id)
    local g = groups[group_id]
    if not g then return 0 end
    local raw = (g.cost or 0) + (g.bodyCount or 0) * CONFIG.LAG_W_SUBBODY
    local age = TIMER.tickCount - (g.spawn_tick or TIMER.tickCount)
    local ageBonus = math.max(0, 1 - age / CONFIG.LAG_AGE_DECAY) * CONFIG.LAG_AGE_WEIGHT
    return raw * (1 + lastPlayerCount * CONFIG.LAG_PLAYER_FACTOR) * (1 + ageBonus)
end

-- Groups antilag may remove, heaviest first. Only groups with at least one body simulating count:
-- a creation outside every player's simulation range costs no physics, so removing it can't raise
-- TPS and would only delete someone's work for nothing. Fresh spawns (inside the grace window) are
-- left out unless includeFresh, since the spawn check already judges those by the stall they cause.
local function cullCandidates(includeFresh)
    local list = {}
    for group_id, g in pairs(groups) do
        local fresh = (TIMER.tickCount - (g.spawn_tick or 0)) < CONFIG.LAG_SPAWN_GRACE_TICKS
        if (g.cost or 0) > 0 and (includeFresh or not fresh) and not pendingDestroy[group_id] then
            local simulating = false
            for vid in pairs(g.vehicles) do
                local queried, sim, ok = safeServerQuery("getVehicleSimulating", vid)
                if not queried or (ok and sim) then
                    simulating = true
                    break
                end
            end
            if simulating then list[#list + 1] = { gid = group_id, ec = effectiveCost(group_id) } end
        end
    end
    table.sort(list, function(a, b) return a.ec > b.ec or (a.ec == b.ec and a.gid < b.gid) end)
    return list
end

-- Hard-limit gate run at group-spawn time, before any of the group's bodies have loaded or begun
-- simulating. server.getVehicleGroup reports the full body manifest immediately, so the subbody
-- check is always authoritative here. Voxel/cost data comes from getVehicleComponents, which may
-- not be populated this early; when it isn't, the totals read as zero and the check is simply
-- skipped, leaving the existing onVehicleLoad path to catch it as before. Returns true if the
-- group was smited, so the caller stops processing it.
local function preflightGroup(group_id, steam_id)
    if not CONFIG.ANTILAG_ENABLED then return false end

    local vidsQueried, vids, vidsOk = safeServerQuery("getVehicleGroup", group_id)
    if not vidsQueried or not vidsOk or not vids or #vids == 0 then return false end

    local bodies = #vids
    if bodies > CONFIG.MAX_SUBBODIES_PER_GROUP then
        getOrCreateGroup(group_id, steam_id)
        smiteHardLimit(group_id, bodies .. " physics bodies over the limit of " ..
            CONFIG.MAX_SUBBODIES_PER_GROUP)
        return true
    end

    local totalCost, totalVoxels = 0, 0
    for i = 1, bodies do
        local c, v, maker, mass = analyzeVehicle(vids[i])
        totalCost = totalCost + c
        totalVoxels = totalVoxels + v
        -- Kept for onVehicleLoad to consume instead of calling getVehicleComponents on the same
        -- body a second time. Only cached when the read actually returned geometry: a zero-voxel
        -- read means the manifest wasn't populated this early, which is the one case where the
        -- later call genuinely sees something this one couldn't.
        if v > 0 then spawnAnalysis[vids[i]] = { cost = c, voxels = v, maker = maker, mass = mass } end
    end
    if totalVoxels <= 0 then return false end

    if totalVoxels > CONFIG.MAX_BLOCKS_PER_GROUP then
        getOrCreateGroup(group_id, steam_id)
        smiteHardLimit(group_id, fmtCost(totalVoxels) .. " blocks over the limit of " ..
            CONFIG.MAX_BLOCKS_PER_GROUP)
        return true
    end

    local raw = totalCost + bodies * CONFIG.LAG_W_SUBBODY
    local projected = raw * (1 + lastPlayerCount * CONFIG.LAG_PLAYER_FACTOR) * (1 + CONFIG.LAG_AGE_WEIGHT)
    if projected > CONFIG.LAG_MAX_COST then
        getOrCreateGroup(group_id, steam_id)
        smiteHardLimit(group_id, "lag cost " .. fmtCost(projected) .. " over the limit of " ..
            CONFIG.LAG_MAX_COST)
        return true
    end

    return false
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- VEHICLE SETTINGS (antisteal / pvp / tooltip)
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

-- Applies the owner's antisteal/pvp preferences and a status tooltip to a spawned vehicle.
local function applyVehicleSettings(vehicle_id)
    local group_id = vehicleToGroup[vehicle_id]
    if not group_id then return end
    local g = groups[group_id]
    if not g then return end

    local peer_id = steamToPeer[g.owner_steam]
    local p = peer_id and players[peer_id]

    local antisteal = (p and p.antisteal)
    if antisteal == nil then antisteal = CONFIG.DEFAULT_ANTISTEAL end
    local pvp = (p and p.pvp)
    if pvp == nil then pvp = g_savedata.pvp[g.owner_steam] end
    if pvp == nil then pvp = CONFIG.DEFAULT_PVP end
    local nm = (p and p.name) or "offline"

    server.setVehicleEditable(vehicle_id, not antisteal)
    server.setVehicleInvulnerable(vehicle_id, not pvp)
    server.setVehicleTooltip(vehicle_id,
        "Owner: " .. nm ..
        "\nVehicle ID: " .. tostring(group_id) ..
        "\nLag cost: " .. fmtCost(effectiveCost(group_id)))
    dbgLog(5, "APPLY", "vehicle " .. vehicle_id .. ", antisteal=" .. tostring(antisteal) .. " pvp=" .. tostring(pvp))
end

local function queueApplyAllOf(steam_id)
    for _, g in pairs(groups) do
        if g.owner_steam == steam_id then
            for vehicle_id in pairs(g.vehicles) do pendingApply[vehicle_id] = true end
        end
    end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- MAP MARKERS (?hide) -- green for vehicle groups, orange for players
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- Grouped into one table rather than six separate locals: Lua caps a chunk at 200 locals and this
-- file sits close enough to that ceiling that plain constants aren't worth a slot each.
-- addMapObject(peer, ui_id, position_type, marker_type, x, z, parent_local_x, parent_local_z,
-- vehicle_id, object_id, label, radius, hover_label, r, g, b, a): the two numbers after the marker
-- type are world x/z, the next two an offset from the parent vehicle/object (verified in the binary).
local MAP = {
    POS_FIXED      = 0,
    POS_VEHICLE    = 1,
    POS_OBJECT     = 2,
    ICON_VEHICLE   = 12,
    ICON_PLAYER    = 1,
    ICON_DELIVERY  = 0,
    ICON_CARGO     = 2,
    ID_PLAYER_BASE = 20000,
    ID_GROUP_BASE  = 30000,
    -- far above any group id a long-running server will reach (ID_GROUP_BASE + group id)
    ID_CARGO_BASE  = 900000,
}

local function clearMapObject(id, alsoPeer)
    safeServer("removeMapObject", -1, id)
    if alsoPeer then safeServer("removeMapObject", alsoPeer, id) end
    -- cargo route lines share the id range with their markers (see CARGO.drawMarkers)
    if id >= MAP.ID_CARGO_BASE then
        safeServer("removeMapLine", -1, id)
        if alsoPeer then safeServer("removeMapLine", alsoPeer, id) end
    end
    g_savedata.markerIds = g_savedata.markerIds or {}
    g_savedata.markerIds[id] = nil
end

-- Places or refreshes a group's map marker on its first vehicle, targeted to the owner only if
-- they're hidden. A vehicle's position read in the same tick as its spawn/load callback is
-- frequently stale (the game hasn't committed its real transform yet), so a fresh placement isn't
-- trusted as final until CONFIG.MARKER_VERIFY_DELAY_MS has passed — until then the periodic onTick
-- sweep keeps re-querying and re-placing it instead of freezing on a bogus first read.
function updateGroupMarker(group_id)
    local g = groups[group_id]
    local id = MAP.ID_GROUP_BASE + group_id
    if not g then
        clearMapObject(id, nil)
        return
    end
    local ownerPeer = steamToPeer[g.owner_steam]
    local ownerP = ownerPeer and players[ownerPeer]
    local hidden = (ownerP and ownerP.hidden) or false
    local target = hidden and ownerPeer or -1

    local haveVid = g.mapVid and g.vehicles[g.mapVid]
    local firstVid = haveVid and g.mapVid or next(g.vehicles)
    if not firstVid or (hidden and not ownerPeer) then
        if g.mapVid then
            clearMapObject(id, nil)
            g.mapVid, g.mapTarget = nil, nil
        end
        return
    end

    if g.mapVid == firstVid and g.mapTarget == target and g.mapPosOk then return end

    local now = server.getTimeMillisec()
    -- Nothing about the marker changed, we're only here because the position hasn't been confirmed
    -- yet. That retry belongs to the periodic onTick sweep, not to every caller: a multi-body
    -- creation calls this once per body as it loads, and without the floor each of those bodies
    -- rebuilds the same single marker inside the spawn frame.
    if g.mapVid == firstVid and g.mapTarget == target and g.markerLastMs
        and now - g.markerLastMs < CONFIG.MARKER_RETRY_MS then
        return
    end
    if g.mapVid ~= firstVid or g.mapTarget ~= target then
        g.markerFirstMs = now
    end

    clearMapObject(id, ownerPeer)
    local nm = ownerName(g)
    local vpQueried, vm, vpOk = safeServerQuery("getVehiclePos", firstVid)
    local vx, vz = 0, 0
    if vpQueried and vpOk and vm then
        local _
        vx, _, vz = matrix.position(vm)
    end
    local settled = now - (g.markerFirstMs or now) >= CONFIG.MARKER_VERIFY_DELAY_MS
    g.mapPosOk = vpQueried and vpOk and vm ~= nil and settled
    safeServer("addMapObject", target, id, MAP.POS_VEHICLE, MAP.ICON_VEHICLE, vx, vz, 0, 0, firstVid, 0,
        nm .. " | Group " .. group_id, 0,
        "Owner: " .. nm .. "\nGroup ID: " .. group_id .. "\nVehicle: " .. firstVid, 0, 255, 0, 255)
    g_savedata.markerIds[id] = ownerPeer or false
    g.mapVid, g.mapTarget = firstVid, target
    g.markerLastMs = now
    dbgLog(5, "MARKER", "group " .. group_id .. " marker placed on vehicle " .. firstVid)
end

function removeGroupMarker(group_id)
    clearMapObject(MAP.ID_GROUP_BASE + group_id, nil)
end

-- Places or refreshes a player's map marker, skipping the update if nothing relevant changed.
function updatePlayerMarker(peer_id)
    local p = getP(peer_id)
    if not p then return end
    local id = MAP.ID_PLAYER_BASE + peer_id

    local charId, ok = server.getPlayerCharacterID(peer_id)
    if not ok or not charId then
        if p.mapCharId then
            clearMapObject(id, peer_id)
            p.mapCharId, p.mapHidden, p.mapRank = nil, nil, nil
        end
        return
    end

    local rank = rankOf(p)
    if p.mapCharId == charId and p.mapHidden == p.hidden and p.mapRank == rank then return end

    clearMapObject(id, peer_id)
    local target = p.hidden and peer_id or -1
    local label = p.name .. " [" .. rank .. "]"
    local ppm, ppOk = server.getPlayerPos(peer_id)
    local px, pz = 0, 0
    if ppOk and ppm then
        local _
        px, _, pz = matrix.position(ppm)
    end
    safeServer("addMapObject", target, id, MAP.POS_OBJECT, MAP.ICON_PLAYER, px, pz, 0, 0, 0, charId,
        label, 0, label .. " (peer " .. peer_id .. ")", 255, 140, 0, 255)
    g_savedata.markerIds[id] = peer_id
    p.mapCharId, p.mapHidden, p.mapRank = charId, p.hidden, rank
    dbgLog(5, "MARKER", peer_id .. " marker placed (" .. rank .. ")")
end

function removePlayerMarker(peer_id)
    clearMapObject(MAP.ID_PLAYER_BASE + peer_id, peer_id)
    local p = getP(peer_id)
    if p then p.mapCharId, p.mapHidden, p.mapRank = nil, nil, nil end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- EQUIPMENT (?tool)
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- Equipment tables grouped into one: the main chunk is at Lua's 200-local cap.
local EQUIP = {}
EQUIP.OUTFIT_IDS = {
    [1] = true,
    [2] = true,
    [3] = true,
    [4] = true,
    [5] = true,
    [29] = true,
    [74] = true,
    [75] = true,
    [76] = true,
    [77] = true,
    [78] = true,
    [79] = true,
    [80] = true,
    [149] = true,
}

EQUIP.WEAPON_IDS = {
    [13] = true,
    [14] = true,
    [31] = true,
    [32] = true,
    [33] = true,
    [34] = true,
    [35] = true,
    [36] = true,
    [37] = true,
    [38] = true,
    [39] = true,
    [40] = true,
    [41] = true,
}

-- "fire_extinguisher" -> "fire extinguisher", for messages.
local TOOL_LABELS = {
    diving = "diving suit", firefighter = "firefighter outfit", scuba = "scuba gear", arctic = "arctic suit",
    hazmat = "hazmat suit", bomb_disposal = "bomb disposal suit", firefighter_scba = "firefighter breathing gear",
    first_aid = "first aid kit", c4 = "C4", c4_detonator = "C4 detonator", smg = "SMG",
}
local function toolLabel(eqId)
    local raw = EQUIP.EQUIPMENT_NAMES[eqId] or "item"
    return TOOL_LABELS[raw] or (raw:gsub("_", " "))
end

local AMMO_IDS = { [14] = true, [34] = true, [36] = true, [38] = true, [40] = true }

local function toolPrice(eqId)
    if AMMO_IDS[eqId] then return CONFIG.TOOL_PRICE_AMMO end
    if EQUIP.OUTFIT_IDS[eqId] then return CONFIG.TOOL_PRICE_OUTFIT end
    if EQUIP.WEAPON_IDS[eqId] then return CONFIG.TOOL_PRICE_WEAPON end
    return CONFIG.TOOL_PRICE_ITEM
end
EQUIP.EQUIPMENT_NAMES   = {
    [1] = "diving",
    [2] = "firefighter",
    [3] = "scuba",
    [4] = "parachute",
    [5] = "arctic",
    [29] = "hazmat",
    [74] = "bomb_disposal",
    [75] = "chest_rig",
    [76] = "black_hawk_vest",
    [77] = "plate_vest",
    [78] = "armor_vest",
    [79] = "space_suit",
    [80] = "space_suit_exploration",
    [149] = "firefighter_scba",
    [6] = "binoculars",
    [7] = "cable",
    [8] = "compass",
    [9] = "defibrillator",
    [10] = "fire_extinguisher",
    [11] = "first_aid",
    [12] = "flare",
    [13] = "flaregun",
    [14] = "flaregun_ammo",
    [15] = "flashlight",
    [16] = "hose",
    [17] = "night_vision_binoculars",
    [18] = "oxygen_mask",
    [19] = "radio",
    [20] = "radio_signal_locator",
    [21] = "remote_control",
    [22] = "rope",
    [23] = "strobe_light",
    [24] = "strobe_light_infrared",
    [25] = "transponder",
    [26] = "underwater_welding_torch",
    [27] = "welding_torch",
    [28] = "coal_ore_ingot",
    [30] = "radiation_detector",
    [31] = "c4",
    [32] = "c4_detonator",
    [33] = "speargun",
    [34] = "speargun_ammo",
    [35] = "pistol",
    [36] = "pistol_ammo",
    [37] = "smg",
    [38] = "smg_ammo",
    [39] = "rifle",
    [40] = "rifle_ammo",
    [41] = "grenade",
    [72] = "glowstick",
    [73] = "dog_whistle",
    [81] = "fishing_rod",
}

-- Both the internal name ("first aid") and the name players see in ?tool ("first aid kit") work.
EQUIP.EQUIPMENT_BY_NAME = {}
for id, nm in pairs(EQUIP.EQUIPMENT_NAMES) do
    EQUIP.EQUIPMENT_BY_NAME[(nm:gsub("_", " "))] = id
    EQUIP.EQUIPMENT_BY_NAME[toolLabel(id):lower()] = id
end
EQUIP.EQUIPMENT_BY_NAME["coal"] = 28
EQUIP.EQUIPMENT_BY_NAME["ore"] = 28
EQUIP.EQUIPMENT_BY_NAME["ingot"] = 28

-- Sends the full equipment ID/name list to a player in chat, paginated to avoid oversized messages.
-- Built per call so the prices shown always match what ?tool will charge.
local function sendToolList(peer_id)
    local ids = {}
    for id in pairs(EQUIP.EQUIPMENT_NAMES) do ids[#ids + 1] = id end
    table.sort(ids)
    local lines = { "Type ?tool and a number or name, like ?tool 4 or ?tool first aid kit. Here's what's on offer:" }
    for _, id in ipairs(ids) do
        local price = CONFIG.ECONOMY_ENABLED and toolPrice(id) or 0
        lines[#lines + 1] = id .. "  " .. toolLabel(id) .. (price > 0 and ("  $" .. price) or "")
    end
    announceTo("[Tools]", table.concat(lines, "\n"), peer_id)
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- REPAIR / FLIP / VTP
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

-- Resets physics state on every vehicle in a group and flags them for a settings reapply.
local function repairGroup(group_id)
    local g = groups[group_id]
    if not g then return 0 end
    local n = 0
    for vehicle_id in pairs(g.vehicles) do
        server.resetVehicleState(vehicle_id)
        pendingApply[vehicle_id] = true
        n = n + 1
    end
    return n
end

-- Rights a group upright at a raised offset, preserving yaw. The flip is worked out once, on the
-- largest body, and the same rigid transform is applied to every body. Flipping each body about its
-- own origin (as before) tore multi-body creations apart: a sub-body on a hinge or pivot ended up
-- rotated in place instead of swinging round with the hull it is attached to.
local function flipGroup(group_id)
    local g = groups[group_id]
    if not g then return 0 end
    local anchor, anchorVox = nil, -1
    for vehicle_id in pairs(g.vehicles) do
        local vox = vehicleVoxels[vehicle_id] or 0
        if vox > anchorVox or (vox == anchorVox and vehicle_id < anchor) then
            anchor, anchorVox = vehicle_id, vox
        end
    end
    if not anchor then return 0 end
    local am, aok = server.getVehiclePos(anchor)
    if not aok or not am then return 0 end
    local x, y, z = matrix.position(am)
    local yaw = math.atan(am[9] or 0, am[11] or 1)
    local upright = matrix.multiply(matrix.translation(x, y + CONFIG.FLIP_Y_OFFSET, z), matrix.rotationY(yaw))
    local correction = matrix.multiply(upright, matrix.invert(am))
    local n = 0
    for vehicle_id in pairs(g.vehicles) do
        local m, ok = server.getVehiclePos(vehicle_id)
        if ok and m and safeServer("setVehiclePos", vehicle_id, matrix.multiply(correction, m)) then
            pendingApply[vehicle_id] = true
            n = n + 1
        end
    end
    return n
end

-- Moves a group to the player, verifying the read-back a few ticks later since
-- checking in the same tick as the move sees the stale pre-move position.
local function requestVtpTeleport(group_id, peer_id)
    local g = groups[group_id]
    if not g then
        say(peer_id, "That vehicle isn't around anymore.")
        return
    end
    local repVid = next(g.vehicles)
    if not repVid then
        say(peer_id, "There's nothing left of that vehicle to move.")
        return
    end
    local pm, ok = server.getPlayerPos(peer_id)
    if not ok or not pm then
        say(peer_id, "I can't find you right now, try again in a second.")
        return
    end
    local repM, repOk = server.getVehiclePos(repVid)
    if not repOk or not repM then
        say(peer_id, "I can't find your vehicle right now, try again in a second.")
        return
    end

    local px, py, pz = matrix.position(pm)
    local ty = py + CONFIG.VTP_HEIGHT
    local rx, ry, rz = matrix.position(repM)
    local dx, dy, dz = px - rx, ty - ry, pz - rz

    local moved = 0
    for vid in pairs(g.vehicles) do
        local vm, vok = server.getVehiclePos(vid)
        if vok and vm then
            local nm = {}
            for i = 1, 16 do nm[i] = vm[i] end
            nm[13], nm[14], nm[15] = vm[13] + dx, vm[14] + dy, vm[15] + dz
            if safeServer("setVehiclePos", vid, nm) then
                pendingApply[vid] = true
                moved = moved + 1
            end
        end
    end

    if moved == 0 then
        say(peer_id, "Something went wrong there, give it another try in a second.")
        dbgLog(1, "VTP", "group " .. group_id .. " teleport moved 0 bodies")
        return
    end

    pendingVtpVerify[group_id] = {
        peer_id = peer_id,
        target = { px, ty, pz },
        beforePos = { rx, ry, rz },
        repVid = repVid,
        verify_ms = server.getTimeMillisec() + CONFIG.VTP_VERIFY_DELAY_MS,
    }
    dbgLog(4, "VTP", "group " .. group_id .. " teleport issued for peer " .. peer_id .. " (" .. moved .. " bodies)")
end

-- Resolves a command argument to a list of the caller's owned group(s), or an error message if invalid/not owned.
local function resolveOwnedGroups(peer_id, arg)
    local p = getP(peer_id)
    if not p then return nil, "Player state missing." end
    if arg == nil then
        local list = groupsOwnedBy(p.steam_id)
        if #list == 0 then return nil, "You have no vehicles spawned." end
        return list
    end
    local group_id = tonumber(arg)
    if not group_id then return nil, "Invalid group ID: " .. tostring(arg) end
    local g = groups[group_id]
    if not g then return nil, "No such group: " .. group_id end
    if g.owner_steam ~= p.steam_id then return nil, "You don't own group " .. group_id .. "." end
    return { group_id }
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- HEAL / REVIVE MODULE
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

-- Keeps a PvP-off player from dying instead of trying to undo a death after the fact.
--
-- An incapacitated character (down, bleeding out, still in the world) is revived on the next sweep
-- (every HEAL_CHECK_TICKS, a few frames), and hp is kept topped up, so a PvP-off player rarely gets
-- that far. A character that is fully dead is never touched: by then the player is on the respawn
-- screen, and reviveCharacter/setCharacterData on that body every half second fought the respawn
-- screen, so any PvP-off death (fall, fire, drowning, ?die) left the player stuck in a loop until
-- they turned PvP on. Dead players now simply respawn the normal way.
--
-- A revive that keeps being needed means the spot itself is lethal (underwater, in a fire); after
-- REVIVE_MAX_IN_WINDOW revives inside REVIVE_WINDOW_MS the character is left to die and respawn
-- rather than being pulled back into the same death forever.
--
-- is_interactable is forced back to true on every revive: a non-interactable character "cannot be
-- moved", which is exactly a revived player who's alive but can't walk.
--
-- A death someone asked for (?die, ?kill, ?root kill) is left alone even while it's still only
-- incapacitated. The exemption is tied to that one character: it ends when the player respawns
-- (new character id), when the body is seen alive again after having been down (?heal), or if the
-- kill never lands within DELIBERATE_DEATH_MS.
local DELIBERATE_DEATH_MS = 5000
local REVIVE_WINDOW_MS, REVIVE_MAX_IN_WINDOW = 15000, 3

-- True while a PvP-on player is dead, incapacitated, or was hurt within PVP_COMBAT_LOCK_SEC. Reads HP
-- fresh, so a hit that landed since the last heal sweep counts too. With vehicles, damage to any of
-- their creations (onVehicleDamaged) counts as well. Returns the seconds left.
local function inCombat(peer_id, vehicles)
    local p = getP(peer_id)
    if not p or not p.pvp then return false end
    local nowMs = server.getTimeMillisec()
    if vehicles and p.lastVehicleHitMs then
        local vleft = CONFIG.PVP_COMBAT_LOCK_SEC - (nowMs - p.lastVehicleHitMs) / 1000
        if vleft > 0 then return true, math.ceil(vleft) end
    end
    local charId, ok = server.getPlayerCharacterID(peer_id)
    local data = ok and charId and server.getObjectData(charId)
    if data then
        if data.dead or data.incapacitated then return true, CONFIG.PVP_COMBAT_LOCK_SEC end
        if p.lastHpChar == charId and p.lastHp and (data.hp or 100) < p.lastHp then p.lastHurtMs = nowMs end
    end
    local left = CONFIG.PVP_COMBAT_LOCK_SEC - (nowMs - (p.lastHurtMs or -math.huge)) / 1000
    if left > 0 then return true, math.ceil(left) end
    return false
end

local function allowDeath(peer_id, charId)
    local p = getP(peer_id)
    if not p then return end
    p.deathChar, p.deathSeenDead, p.deathMs = charId, false, server.getTimeMillisec()
end

--
-- For PvP-on players the same sweep only watches HP, to know when they were last hurt (see inCombat).
local function reviveIfPvpOff(peer_id)
    local p = getP(peer_id)
    if not p then return end
    local charId, ok = server.getPlayerCharacterID(peer_id)
    if not ok or not charId then return end
    local data = server.getObjectData(charId)
    if not data then return end
    local down = data.dead or data.incapacitated
    if p.pvp then
        local hp = data.hp or 100
        if down or (p.lastHpChar == charId and p.lastHp and hp < p.lastHp) then
            p.lastHurtMs = server.getTimeMillisec()
        end
        p.lastHp, p.lastHpChar = hp, charId
        return
    end
    if p.deathChar then
        if p.deathChar ~= charId then
            p.deathChar = nil
        elseif down then
            p.deathSeenDead = true
            return
        elseif p.deathSeenDead or server.getTimeMillisec() - p.deathMs > DELIBERATE_DEATH_MS then
            p.deathChar = nil
        else
            return
        end
    end
    if data.dead then return end
    if data.incapacitated then
        local nowMs = server.getTimeMillisec()
        if p.reviveChar ~= charId or nowMs - (p.reviveWindowMs or 0) > REVIVE_WINDOW_MS then
            p.reviveChar, p.reviveWindowMs, p.reviveCount = charId, nowMs, 0
        end
        if p.reviveCount >= REVIVE_MAX_IN_WINDOW then return end
        p.reviveCount = p.reviveCount + 1
        server.reviveCharacter(charId)
        server.setCharacterData(charId, 100, true, false)
        dbgLog(5, "HEAL", p.name .. " revived and restored to interactable (PvP off)")
        if p.reviveCount == REVIVE_MAX_IN_WINDOW then
            say(peer_id, "You keep going down here, so I'll stop picking you back up for a moment. Get somewhere safe!")
        end
    elseif data.interactable == false then
        -- Alive but stuck non-interactable: that flag is the actual fault, so set it back rather
        -- than putting a living character through reviveCharacter every heal sweep.
        server.setCharacterData(charId, 100, true, false)
        dbgLog(5, "HEAL", p.name .. " restored to interactable (PvP off)")
    elseif data.hp and data.hp < 100 then
        server.setCharacterData(charId, 100, true, false)
        dbgLog(5, "HEAL", p.name .. " healed to full (PvP off)")
    end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- NUKE MODULE
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

local function queueBlast(x, y, z, mag)
    nukeQueue[#nukeQueue + 1] = { m = matrix.translation(x, y, z), mag = mag }
end

-- Queues an n x n x n cube of blasts centered on a point, spaced evenly on each axis.
local function queueGrid(cx, cy, cz, n, spacing, mag)
    local half = (n - 1) / 2
    for ix = -half, half do
        for iy = -half, half do
            for iz = -half, half do
                queueBlast(cx + ix * spacing, cy + iy * spacing, cz + iz * spacing, mag)
            end
        end
    end
end

-- Queues blasts for a nuke tier: a single blast, or a grid of blasts for the hyper/mega tiers.
local function queueNuke(tier, targetMatrix)
    local x, y, z = matrix.position(targetMatrix)
    local mag = CONFIG.NUKE_MAGNITUDE
    if tier == "nuke" then
        queueBlast(x, y, z, mag)
    elseif tier == "hypernuke" then
        queueGrid(x, y, z, CONFIG.HYPER_GRID, CONFIG.GRID_SPACING, mag)
    elseif tier == "meganuke" then
        queueGrid(x, y, z, CONFIG.MEGA_GRID, CONFIG.GRID_SPACING, mag)
    end
end

-- Resolves a nuke target ("p" = player, "v" = vehicle group) argument to a world matrix.
-- Also returns who it hits (the player, or the group's owner) for the rank check.
local function resolveNukeTarget(kind, idArg)
    kind = (kind or ""):lower()
    if kind == "p" then
        local peer = resolveTarget(idArg)
        if not peer then return nil, "No such player: " .. tostring(idArg) end
        local m, ok = server.getPlayerPos(peer)
        if not ok or not m then return nil, "Couldn't locate that player." end
        return m, nil, players[peer]
    elseif kind == "v" then
        local gid = tonumber(idArg)
        if not gid or not groups[gid] then return nil, "No such group: " .. tostring(idArg) end
        local firstVid = next(groups[gid].vehicles)
        if not firstVid then return nil, "Group " .. gid .. " has no vehicles." end
        local m, ok = server.getVehiclePos(firstVid)
        if not ok or not m then return nil, "Couldn't locate that vehicle." end
        local owner = groups[gid].owner_steam
        local ownerPeer = steamToPeer[owner]
        return m, nil, (ownerPeer and players[ownerPeer]) or { steam_id = owner }
    end
    return nil, "First argument must be 'v' (vehicle) or 'p' (player)."
end

-- Lazily caches teleport zone positions from the map on first call.
local function loadTeleports()
    if teleportCache then return end
    teleportCache = {}
    local zones = server.getZones("teleport")
    if not zones then return end
    for _, z in pairs(zones) do
        if z and z.transform and z.name then
            local x, y, zPos = matrix.position(z.transform)
            teleportCache[z.name] = { x, y, zPos }
        end
    end
end

-- Lazily caches cargo zone positions from the map on first call.
local function loadCargoZones()
    if cargoZoneCache then return end
    cargoZoneCache = {}
    local zones = server.getZones("cargo")
    if not zones then return end
    for _, z in pairs(zones) do
        if z and z.transform and z.name then
            local x, y, zPos = matrix.position(z.transform)
            cargoZoneCache[z.name] = { x, y, zPos }
        end
    end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- ECONOMY: CARGO
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

-- Finds the closest teleport zone to a position, within radius, from the DLC or base zone list.
local function findNearestZone(pos, radius)
    loadTeleports()
    local names = CONFIG.TELEPORT_ARID_DLC and TELEPORT_NAMES_DLC or TELEPORT_NAMES
    local bestId, bestDist = nil, math.huge
    for i = 1, #names do
        local z = teleportCache[tostring(i)]
        if z then
            local d = dist3(pos, z)
            if d < bestDist then bestId, bestDist = i, d end
        end
    end
    if bestId and bestDist <= radius then return bestId end
    return nil
end

-- Cargo is real ISO containers moved by whatever suits the job. Every named place on Sawyer and
-- Arid/Meier, plus the ?tp places, is a cargo place (tools/find_places.py works out, from the game's own
-- collision meshes, where each kind of cargo can be put down there):
--   base   containers on the place's platform (5 slots), carry them any way you like
--   truck  containers already locked onto SIBTaT trailers in a truck lane (doubles and triples come
--          pre-coupled as B-trains): back a SIBTaT tractor under the first one and drive
--   ship   containers locked onto a barge floating by the quay: tow it with a boat
--   plane  light air-freight containers (no ballast) on an airfield's platform, airfield to airfield
--   train  containers on coupled flatcars standing on the nearest straight piece of track
--   route  truck to a port or airfield, ship or plane to another island, truck to the end: the next
--          carrier (barge or trailers) is waiting when each leg arrives
-- A job is one destination (one per leg on a route) with up to CARGO_MAX_PER_PLAYER containers, each paid
-- on its own the moment it's inside the destination circle. Carriers go away with the job.
--
-- Jobs live in g_savedata.cargo keyed by steam id, so they survive a script reload. Map markers are
-- the owner's only: one riding on each container, the destination with its delivery circle, and the
-- route. A container that's teleported (onVehicleTeleport, or a jump no aircraft could make between
-- two checks) earns nothing.
local CARGO = {
    -- size -> pay multiplier, how often a random pick lands on it, the name players see, its half
    -- length in voxels, bays it takes on a barge (a bay = a 20 ft box), and the trailer chassis it rides
    -- on. All of them are built on the game's Container Preset: the floor is 5.5 voxels below the origin.
    TYPES = {
        -- the game's Container Preset is the standard box (2.75 x 2.75 x 7.25 m); extended is 1.5x as long,
        -- short 1.5x shorter, high cube an extended box 1.5x as tall
        short = { mult = 1.0, weight = 3, name = "short container", hz = 9, bays = 1, chassis = "std" },
        standard = { mult = 1.6, weight = 4, name = "standard container", hz = 14, bays = 1, chassis = "std" },
        extended = { mult = 2.2, weight = 2, name = "extended container", hz = 21, bays = 2, chassis = "ext" },
        hc = { mult = 2.5, weight = 1, name = "extended high cube", hz = 21, bays = 2, chassis = "ext" },
    },
    ORDER = { "short", "standard", "extended", "hc" },
    ALIASES = { short = "short",  small = "short", ["10"] = "short", standard = "standard",
        std = "standard", normal = "standard", ["20"] = "standard", extended = "extended", ext = "extended",
        long = "extended", ["40"] = "extended", hc = "hc", highcube = "hc", tall = "hc", ["40hc"] = "hc" },
    -- mode -> pay multiplier and the name players see
    MODES = {
        base  = { mult = 1.0, name = "cargo platform" },
        truck = { mult = 1.0, name = "truck (SIBTaT trailers)" },
        ship  = { mult = 1.15, name = "barge" },
        plane = { mult = 1.3, name = "air freight" },
        train = { mult = 0.9, name = "train" },
    },
    MODE_WORDS = { base = "base", platform = "base", truck = "truck", lorry = "truck", trailer = "truck",
        ship = "ship", boat = "ship", barge = "ship", plane = "plane", air = "plane", heli = "plane",
        train = "train", rail = "train" },
    COUNT_WORDS = { single = 1, double = 2, triple = 3 },
    ROUTE_WORDS = { route = true, intermodal = true, multi = true },
    ROUTE_BONUS = 1.3,
    -- Component ids the tools give everything, used if the tag lookup finds nothing.
    FALLBACK = {
        cargo = { short = { 46, 47 }, standard = { 48, 49 }, extended = { 50, 51 }, hc = { 52, 53 } },
        air = { short = { 81, 82 }, standard = { 83, 84 }, extended = { 85, 86 }, hc = { 87, 88 } },
    },
    -- A bogie hangs about 1.5 m under a flatcar's origin; spawned this far above the track node it
    -- settles onto the rails. (Not measurable without a player on the server; see tools/make_wagons.py.)
    TRAIN_LIFT = 1.73,
    -- How much of a slot counts as taken: half its length along the containers, half its width across.
    SLOT_HALF_L = 8.0,
    SLOT_HALF_W = 1.9,
    PICKUP_POINT_M = 150,
    PICKUP_SPOT_M = 60,
    -- CARGO_DATA:BEGIN (written by tools/write_cargo_data.py; don't edit by hand)
    -- place: name, region, island, x/y/z (world), air (airfield), tp (the ?tp zone it is, if any),
    -- pad = { yaw, y, {x, z} x5 }, lanes = { yaw, y, len_m, {x, z} x3 }, water = { yaw, len_m, x, z },
    -- rail = { x, y, z, heading, len_m }
    PLACES = {
        { name = "30 Dollar Train Yard", region = "arid", island = "arid", x = -5229, y = 19.12, z = -28074.4, air = false, tp = 12, pad = { yaw = 0, y = 19.12, { -5237, -28091.4 }, { -5233, -28091.4 }, { -5229, -28091.4 }, { -5225, -28091.4 }, { -5221, -28091.4 } }, lanes = { yaw = 2.36, y = 19.12, len = 48, { -5197.46, -28042.86 }, { -5201, -28046.4 }, { -5204.54, -28049.94 } }, rail = { x = -5195.89, y = 19.17, z = -28077.01, heading = -0.79, len = 142.6 } },
        { name = "Ace Master Separator", region = "arid", island = "arid", x = -7708, y = 19.05, z = -30217.7, air = false, pad = { yaw = 0.79, y = 17.05, { -7713.65, -30210.07 }, { -7710.82, -30212.9 }, { -7707.99, -30215.72 }, { -7705.16, -30218.55 }, { -7702.33, -30221.38 } }, lanes = { yaw = 2.36, y = 17.05, len = 48, { -7688.46, -30198.19 }, { -7691.99, -30201.72 }, { -7695.53, -30205.26 } }, rail = { x = -7500, y = 19.17, z = -30078.37, heading = -0.67, len = 41.1 } },
        { name = "Aljon Hospital", region = "arid", island = "arid", x = -7692.6, y = 17.66, z = -31101.7, air = false, pad = { yaw = 0, y = 16.68, { -7700.63, -31087.73 }, { -7696.63, -31087.73 }, { -7692.63, -31087.73 }, { -7688.63, -31087.73 }, { -7684.63, -31087.73 } }, lanes = { yaw = 1.57, y = 16.66, len = 48, { -7692.63, -31110.73 }, { -7692.63, -31115.73 }, { -7692.63, -31120.73 } } },
        { name = "Aluminium Quarry", region = "arid", island = "arid", x = -1275.9, y = 114.57, z = -30333.8, air = false, lanes = { yaw = 1.57, y = 114.42, len = 48, { -1259.93, -30320.83 }, { -1259.93, -30325.83 }, { -1259.93, -30330.83 } }, water = { yaw = 0.79, len = 20, x = -1209.93, z = -30511.83 } },
        { name = "Aluminium Quarry East", region = "arid", island = "arid", x = 563, y = 24.12, z = -29454, air = false, pad = { yaw = 0.79, y = 19.12, { 563.37, -29438.37 }, { 566.2, -29441.2 }, { 569.03, -29444.03 }, { 571.86, -29446.85 }, { 574.69, -29449.68 } }, lanes = { yaw = 2.36, y = 19.11, len = 48, { 590.57, -29428.49 }, { 587.03, -29432.03 }, { 583.5, -29435.56 } }, rail = { x = 500, y = 19.17, z = -29427, heading = 2.11, len = 79.6 } },
        { name = "Arid Ranch", region = "arid", island = "arid", x = -12626.8, y = 25.76, z = -28276.7, air = false, pad = { yaw = 0, y = 20.76, { -12634.81, -28276.71 }, { -12630.81, -28276.71 }, { -12626.81, -28276.71 }, { -12622.81, -28276.71 }, { -12618.81, -28276.71 } }, lanes = { yaw = 1.57, y = 20.76, len = 48, { -12626.81, -28249.71 }, { -12626.81, -28254.71 }, { -12626.81, -28259.71 } } },
        { name = "Brainz Train Yard", region = "arid", island = "arid", x = -12700.7, y = 31.62, z = -26108.7, air = false, pad = { yaw = 1.57, y = 29.62, { -12702.69, -26100.65 }, { -12702.69, -26104.65 }, { -12702.69, -26108.65 }, { -12702.69, -26112.65 }, { -12702.69, -26116.65 } }, lanes = { yaw = 0, y = 29.62, len = 48, { -12729.69, -26108.65 }, { -12724.69, -26108.65 }, { -12719.69, -26108.65 } }, rail = { x = -12693.59, y = 29.67, z = -26198.59, heading = -1.61, len = 155.3 } },
        { name = "Britzilla Uranium Shaft", region = "arid", island = "arid", x = -7161.1, y = 169.34, z = -35865.6, air = false, pad = { yaw = 0.79, y = 167.34, { -7162.79, -35859.95 }, { -7159.96, -35862.78 }, { -7157.13, -35865.61 }, { -7154.3, -35868.44 }, { -7151.47, -35871.26 } }, lanes = { yaw = 2.36, y = 167.27, len = 48, { -7141.59, -35844.07 }, { -7145.13, -35847.61 }, { -7148.67, -35851.14 } } },
        { name = "Chaykovsky Town", region = "arid", island = "arid", x = -15362.9, y = 55.15, z = -31000.7, air = false, pad = { yaw = 1.57, y = 53.14, { -15322.94, -30986.7 }, { -15322.94, -30990.7 }, { -15322.94, -30994.7 }, { -15322.94, -30998.7 }, { -15322.94, -31002.7 } }, lanes = { yaw = 1.57, y = 53.15, len = 48, { -15362.94, -30951.7 }, { -15362.94, -30956.7 }, { -15362.94, -30961.7 } } },
        { name = "Chickensaur Gas Station", region = "arid", island = "arid", x = -21174, y = 17.91, z = -31629.1, air = false, pad = { yaw = 0.79, y = 15.88, { -21167.65, -31615.41 }, { -21164.82, -31618.24 }, { -21161.99, -31621.06 }, { -21159.16, -31623.89 }, { -21156.33, -31626.72 } }, lanes = { yaw = 0.79, y = 15.86, len = 48, { -21173.53, -31589.53 }, { -21169.99, -31593.06 }, { -21166.46, -31596.6 } }, rail = { x = -21020.22, y = 29.8, z = -31716.99, heading = 0.45, len = 68.5 } },
        { name = "Chris Ranch", region = "arid", island = "arid", x = -13027.8, y = 39.87, z = -34800.5, air = false, pad = { yaw = 0.79, y = 37.69, { -13017.49, -34790.8 }, { -13014.66, -34793.63 }, { -13011.84, -34796.46 }, { -13009.01, -34799.28 }, { -13006.18, -34802.11 } }, lanes = { yaw = 0, y = 38.33, len = 48, { -13058.84, -34786.46 }, { -13053.84, -34786.46 }, { -13048.84, -34786.46 } } },
        { name = "Clarke Hangar", region = "arid", island = "arid", x = -4913, y = 19.11, z = -28870.5, air = true, tp = 11, pad = { yaw = 2.36, y = 19.11, { -4894.34, -28877.84 }, { -4897.17, -28880.67 }, { -4900, -28883.5 }, { -4902.83, -28886.33 }, { -4905.66, -28889.16 } }, lanes = { yaw = 2.36, y = 19.11, len = 48, { -4909.46, -28906.96 }, { -4913, -28910.5 }, { -4916.54, -28914.04 } } },
        { name = "Endair", region = "arid", island = "arid", x = -16948.8, y = 175.92, z = -35106.5, air = true, tp = 16, pad = { yaw = 0.79, y = 175.92, { -16967.46, -35113.84 }, { -16964.63, -35116.67 }, { -16961.8, -35119.5 }, { -16958.97, -35122.33 }, { -16956.14, -35125.16 } }, lanes = { yaw = 3.93, y = 175.92, len = 48, { -16983.26, -35110.04 }, { -16986.8, -35106.5 }, { -16990.34, -35102.96 } } },
        { name = "Enzo Village", region = "arid", island = "arid", x = -1102.3, y = 21.99, z = -28709.1, air = false, pad = { yaw = 0, y = 19.82, { -1110.26, -28707.1 }, { -1106.26, -28707.1 }, { -1102.26, -28707.1 }, { -1098.26, -28707.1 }, { -1094.26, -28707.1 } }, lanes = { yaw = 1.57, y = 19.62, len = 48, { -1102.26, -28680.1 }, { -1102.26, -28685.1 }, { -1102.26, -28690.1 } }, rail = { x = -1122.11, y = 19.17, z = -28652.05, heading = 1.59, len = 103.1 } },
        { name = "Etrain Terminal", region = "arid", island = "arid", x = 2273.2, y = 8.63, z = -26043.9, air = false, tp = 14, pad = { yaw = 1.57, y = 8.63, { 2251.2, -26039.9 }, { 2251.2, -26043.9 }, { 2251.2, -26047.9 }, { 2251.2, -26051.9 }, { 2251.2, -26055.9 } }, lanes = { yaw = 0, y = 8.63, len = 48, { 2224.2, -26043.9 }, { 2229.2, -26043.9 }, { 2234.2, -26043.9 } }, rail = { x = 2273.54, y = 8.68, z = -25922.49, heading = 2.88, len = 375.1 } },
        { name = "Expo Village", region = "arid", island = "arid", x = -11842.9, y = 30.45, z = -26900.4, air = false, pad = { yaw = 1.57, y = 28.55, { -11852.95, -26892.42 }, { -11852.95, -26896.42 }, { -11852.95, -26900.42 }, { -11852.95, -26904.42 }, { -11852.95, -26908.42 } }, lanes = { yaw = 0.79, y = 28.96, len = 48, { -11888.48, -26886.89 }, { -11884.95, -26890.42 }, { -11881.41, -26893.96 } }, rail = { x = -11831.53, y = 29.67, z = -26935.06, heading = -1.58, len = 123.9 } },
        { name = "FJ Warner Dock", region = "arid", island = "arid", x = 1815.4, y = 8.63, z = -25893.7, air = false, tp = 13, pad = { yaw = 1.31, y = 8.63, { 1818.33, -25903.97 }, { 1819.36, -25907.84 }, { 1820.4, -25911.7 }, { 1821.44, -25915.56 }, { 1822.47, -25919.43 } }, lanes = { yaw = 3.14, y = 8.63, len = 48, { 1834.4, -25951.7 }, { 1829.4, -25951.7 }, { 1824.4, -25951.7 } }, rail = { x = 2054.56, y = 8.68, z = -26069.05, heading = -0.26, len = 291.1 } },
        { name = "FJ Warner Docks", region = "arid", island = "arid", x = 1897.7, y = 8.63, z = -26301.5, air = false, pad = { yaw = 0, y = 8.63, { 1889.66, -26301.49 }, { 1893.66, -26301.49 }, { 1897.66, -26301.49 }, { 1901.66, -26301.49 }, { 1905.66, -26301.49 } }, lanes = { yaw = 1.57, y = 8.63, len = 48, { 1897.66, -26274.49 }, { 1897.66, -26279.49 }, { 1897.66, -26284.49 } }, rail = { x = 2060.97, y = 8.68, z = -26261.28, heading = -0.26, len = 478.9 } },
        { name = "FJ Warner Docks East", region = "arid", island = "arid", x = 1905.1, y = 5, z = -25763.7, air = false, pad = { yaw = 1.57, y = 8.63, { 1911.07, -25759.71 }, { 1911.07, -25763.71 }, { 1911.07, -25767.71 }, { 1911.07, -25771.71 }, { 1911.07, -25775.71 } }, lanes = { yaw = 1.05, y = 8.63, len = 48, { 1928.57, -25783.38 }, { 1931.07, -25787.71 }, { 1933.57, -25792.04 } }, rail = { x = 1988.62, y = 8.68, z = -25784.97, heading = 2.88, len = 248.1 } },
        { name = "FJ Warner Hangar", region = "arid", island = "arid", x = 1767, y = 8.63, z = -26418.7, air = true, tp = 15, pad = { yaw = 1.57, y = 8.63, { 1787, -26404.7 }, { 1787, -26408.7 }, { 1787, -26412.7 }, { 1787, -26416.7 }, { 1787, -26420.7 } }, lanes = { yaw = 1.57, y = 8.63, len = 48, { 1797, -26389.7 }, { 1797, -26394.7 }, { 1797, -26399.7 } } },
        { name = "FJW Freight Terminal", region = "arid", island = "arid", x = 2111.1, y = 13.63, z = -26100.1, air = false, pad = { yaw = 0, y = 8.63, { 2103.07, -26100.14 }, { 2107.07, -26100.14 }, { 2111.07, -26100.14 }, { 2115.07, -26100.14 }, { 2119.07, -26100.14 } }, lanes = { yaw = 1.57, y = 8.63, len = 48, { 2111.07, -26117.14 }, { 2111.07, -26122.14 }, { 2111.07, -26127.14 } }, rail = { x = 2062.19, y = 8.68, z = -26112.45, heading = -0.05, len = 51.7 } },
        { name = "Gravedigger Parking Lot", region = "arid", island = "arid", x = -16076.3, y = 113.32, z = -30368, air = false, pad = { yaw = 0, y = 111.34, { -16084.28, -30368.03 }, { -16080.28, -30368.03 }, { -16076.28, -30368.03 }, { -16072.28, -30368.03 }, { -16068.28, -30368.03 } }, lanes = { yaw = 1.57, y = 111.34, len = 48, { -16076.28, -30341.03 }, { -16076.28, -30346.03 }, { -16076.28, -30351.03 } } },
        { name = "Hyanen Garage", region = "arid", island = "arid", x = -11735, y = 32.94, z = -29735, air = false, pad = { yaw = 2.36, y = 30.79, { -11725.32, -29735.33 }, { -11728.14, -29738.15 }, { -11730.97, -29740.98 }, { -11733.8, -29743.81 }, { -11736.63, -29746.64 } }, lanes = { yaw = 2.36, y = 30.83, len = 48, { -11745.44, -29753.45 }, { -11748.97, -29756.98 }, { -11752.51, -29760.52 } } },
        { name = "JSI Dock Parking Lot", region = "arid", island = "arid", x = 148.5, y = 10.91, z = -36682.9, air = false, pad = { yaw = 2.36, y = 5.91, { 162.2, -36685.23 }, { 159.38, -36688.06 }, { 156.55, -36690.89 }, { 153.72, -36693.72 }, { 150.89, -36696.55 } }, lanes = { yaw = 0, y = 5.91, len = 48, { 179.55, -36686.89 }, { 184.55, -36686.89 }, { 189.55, -36686.89 } }, water = { yaw = 1.57, len = 56, x = 110.55, z = -36690.89 } },
        { name = "JSI Freight Terminal", region = "arid", island = "arid", x = 353.7, y = 10.91, z = -36750.7, air = false, pad = { yaw = 1.57, y = 5.91, { 341.65, -36738.67 }, { 341.65, -36742.67 }, { 341.65, -36746.67 }, { 341.65, -36750.67 }, { 341.65, -36754.67 } }, lanes = { yaw = 1.57, y = 5.91, len = 48, { 339.65, -36717.67 }, { 339.65, -36722.67 }, { 339.65, -36727.67 } }, water = { yaw = 1.57, len = 56, x = 331.65, z = -36778.67 } },
        { name = "Kahrstrom Gas Station", region = "arid", island = "arid", x = -12741.8, y = 51.92, z = -34022, air = false, pad = { yaw = 0, y = 50.04, { -12741.82, -34033.99 }, { -12737.82, -34033.99 }, { -12733.82, -34033.99 }, { -12729.82, -34033.99 }, { -12725.82, -34033.99 } }, lanes = { yaw = 5.5, y = 50.03, len = 48, { -12727.36, -34007.53 }, { -12723.82, -34003.99 }, { -12720.29, -34000.45 } }, rail = { x = -12692.51, y = 49.81, z = -34023.09, heading = -2.52, len = 131.9 } },
        { name = "Karn Industries", region = "arid", island = "arid", x = -14346.1, y = 31, z = -34319.4, air = false, pad = { yaw = 2.36, y = 29.57, { -14342.48, -34311.69 }, { -14345.31, -34314.52 }, { -14348.14, -34317.35 }, { -14350.97, -34320.18 }, { -14353.8, -34323.01 } }, lanes = { yaw = 0.79, y = 29.56, len = 48, { -14365.68, -34297.82 }, { -14362.14, -34301.35 }, { -14358.6, -34304.89 } }, rail = { x = -14399.45, y = 29.6, z = -34360.34, heading = -0.82, len = 136.9 } },
        { name = "Kobold Iron Quarry", region = "arid", island = "arid", x = -8302.6, y = 143.31, z = -26231.6, air = false, pad = { yaw = 0.79, y = 138.9, { -8290.27, -26191.93 }, { -8287.44, -26194.76 }, { -8284.61, -26197.58 }, { -8281.78, -26200.41 }, { -8278.95, -26203.24 } }, lanes = { yaw = 1.57, y = 138.42, len = 48, { -8302.61, -26220.58 }, { -8302.61, -26225.58 }, { -8302.61, -26230.58 } } },
        { name = "Lex Truck Stop", region = "arid", island = "arid", x = -12385.1, y = 31.19, z = -29730.7, air = false, pad = { yaw = 0, y = 29.14, { -12383.06, -29758.65 }, { -12379.06, -29758.65 }, { -12375.06, -29758.65 }, { -12371.06, -29758.65 }, { -12367.06, -29758.65 } }, lanes = { yaw = 1.05, y = 28.51, len = 48, { -12387.56, -29726.32 }, { -12385.06, -29730.65 }, { -12382.56, -29734.98 } }, rail = { x = -12177.8, y = 47.97, z = -29688.42, heading = -3.07, len = 84.2 } },
        { name = "Lyam's Garage", region = "arid", island = "arid", x = -6368.7, y = 17.5, z = -32869.7, air = false, pad = { yaw = 0, y = 15.51, { -6376.7, -32877.74 }, { -6372.7, -32877.74 }, { -6368.7, -32877.74 }, { -6364.7, -32877.74 }, { -6360.7, -32877.74 } }, lanes = { yaw = 1.57, y = 15.49, len = 48, { -6368.7, -32842.74 }, { -6368.7, -32847.74 }, { -6368.7, -32852.74 } } },
        { name = "Mallamar Facility", region = "arid", island = "arid", x = -9328.1, y = 30.07, z = -35136.3, air = false, pad = { yaw = 0.79, y = 30.07, { -9339.77, -35140.64 }, { -9336.94, -35143.46 }, { -9334.11, -35146.29 }, { -9331.28, -35149.12 }, { -9328.46, -35151.95 } }, lanes = { yaw = 4.71, y = 30.07, len = 48, { -9372.11, -35165.29 }, { -9372.11, -35160.29 }, { -9372.11, -35155.29 } }, rail = { x = -9322.75, y = 30.13, z = -35177.93, heading = -1.52, len = 121.5 } },
        { name = "Noah Village", region = "arid", island = "arid", x = -18757.1, y = 107.37, z = -36291.1, air = false, pad = { yaw = 0, y = 105.43, { -18765.15, -36291.09 }, { -18761.15, -36291.09 }, { -18757.15, -36291.09 }, { -18753.15, -36291.09 }, { -18749.15, -36291.09 } }, lanes = { yaw = 1.57, y = 105.36, len = 48, { -18765.15, -36264.09 }, { -18765.15, -36269.09 }, { -18765.15, -36274.09 } } },
        { name = "Personaggio Farm", region = "arid", island = "arid", x = -7071.8, y = 18.49, z = -30913.7, air = false, pad = { yaw = 2.36, y = 16.49, { -7060.17, -30908.05 }, { -7062.99, -30910.88 }, { -7065.82, -30913.7 }, { -7068.65, -30916.53 }, { -7071.48, -30919.36 } }, lanes = { yaw = 0, y = 16.47, len = 48, { -7100.82, -30913.7 }, { -7095.82, -30913.7 }, { -7090.82, -30913.7 } }, rail = { x = -6929.3, y = 19.17, z = -30858.77, heading = -0.42, len = 131.7 } },
        { name = "Qwop Village", region = "arid", island = "arid", x = -19830.2, y = 17.83, z = -27710.3, air = false, pad = { yaw = 2.36, y = 15.81, { -19828.52, -27696.66 }, { -19831.35, -27699.49 }, { -19834.18, -27702.32 }, { -19837, -27705.15 }, { -19839.83, -27707.97 } }, lanes = { yaw = 0, y = 15.91, len = 48, { -19807.18, -27706.32 }, { -19802.18, -27706.32 }, { -19797.18, -27706.32 } } },
        { name = "Raptor Lighthouse", region = "arid", island = "arid", x = -20521.5, y = 68.92, z = -25537.2, air = false, pad = { yaw = 0.79, y = 68.92, { -20527.19, -25531.52 }, { -20524.37, -25534.35 }, { -20521.54, -25537.18 }, { -20518.71, -25540.01 }, { -20515.88, -25542.84 } }, lanes = { yaw = 0.79, y = 68.96, len = 48, { -20507.07, -25549.64 }, { -20503.54, -25553.18 }, { -20500, -25556.72 } }, water = { yaw = 1.31, len = 56, x = -20481.54, z = -25411.18 } },
        { name = "Scxeech Trading Yard", region = "arid", island = "arid", x = -11411.2, y = 31.92, z = -34194.8, air = false, pad = { yaw = 2.62, y = 29.92, { -11404.26, -34190.79 }, { -11407.72, -34192.79 }, { -11411.19, -34194.79 }, { -11414.65, -34196.79 }, { -11418.11, -34198.79 } }, lanes = { yaw = 0, y = 29.9, len = 48, { -11390.19, -34224.79 }, { -11385.19, -34224.79 }, { -11380.19, -34224.79 } }, rail = { x = -11461.76, y = 29.97, z = -34216.34, heading = 2.59, len = 138.1 } },
        { name = "St. Alexander Hospital", region = "arid", island = "arid", x = -19952.1, y = 12.39, z = -26644, air = false, pad = { yaw = 1.57, y = 10.9, { -19968.07, -26636.02 }, { -19968.07, -26640.02 }, { -19968.07, -26644.02 }, { -19968.07, -26648.02 }, { -19968.07, -26652.02 } }, lanes = { yaw = 0, y = 10.84, len = 48, { -19943.07, -26634.02 }, { -19938.07, -26634.02 }, { -19933.07, -26634.02 } }, rail = { x = -19863.27, y = 29.8, z = -26901.56, heading = 1.12, len = 100.1 } },
        { name = "Uran Freight Terminal", region = "arid", island = "arid", x = -16359.8, y = 13.37, z = -25320.1, air = false, pad = { yaw = 0, y = 8.37, { -16367.84, -25320.08 }, { -16363.84, -25320.08 }, { -16359.84, -25320.08 }, { -16355.84, -25320.08 }, { -16351.84, -25320.08 } }, lanes = { yaw = 1.57, y = 8.37, len = 48, { -16359.84, -25337.08 }, { -16359.84, -25342.08 }, { -16359.84, -25347.08 } } },
        { name = "Uran Wind", region = "arid", island = "arid", x = -15802.1, y = 8.37, z = -25250.7, air = false, tp = 10, pad = { yaw = 0, y = 8.37, { -15810.1, -25267.7 }, { -15806.1, -25267.7 }, { -15802.1, -25267.7 }, { -15798.1, -25267.7 }, { -15794.1, -25267.7 } }, lanes = { yaw = 0.79, y = 8.37, len = 48, { -15805.64, -25285.16 }, { -15802.1, -25288.7 }, { -15798.56, -25292.24 } }, water = { yaw = 1.57, len = 56, x = -15802.1, z = -25214.7 } },
        { name = "Uran Wind Power Plant", region = "arid", island = "arid", x = -16121.2, y = 8.37, z = -25279.8, air = false, pad = { yaw = 0, y = 8.37, { -16129.23, -25279.84 }, { -16125.23, -25279.84 }, { -16121.23, -25279.84 }, { -16117.23, -25279.84 }, { -16113.23, -25279.84 } }, lanes = { yaw = 1.57, y = 8.37, len = 48, { -16117.23, -25296.84 }, { -16117.23, -25301.84 }, { -16117.23, -25306.84 } }, water = { yaw = 1.57, len = 56, x = -16121.23, z = -25221.84 } },
        { name = "Zizo's Garage", region = "arid", island = "arid", x = 2719.4, y = 21.75, z = -29773.1, air = false, pad = { yaw = 0.79, y = 19.75, { 2713.76, -29767.42 }, { 2716.59, -29770.25 }, { 2719.42, -29773.08 }, { 2722.25, -29775.91 }, { 2725.08, -29778.74 } }, lanes = { yaw = 2.36, y = 19.75, len = 48, { 2738.96, -29755.55 }, { 2735.42, -29759.08 }, { 2731.89, -29762.62 } }, rail = { x = 2767.87, y = 20.98, z = -29541.64, heading = 1.81, len = 137.7 } },
        { name = "Arctic Dock", region = "other", island = "arctic_island_playerbase", x = -30782.1, y = 6.85, z = 91260.2, air = false, tp = 9, pad = { yaw = 0.79, y = 6.85, { -30799.76, 91253.86 }, { -30796.93, 91251.03 }, { -30794.1, 91248.2 }, { -30791.27, 91245.37 }, { -30788.44, 91242.54 } }, lanes = { yaw = 5.5, y = 6.85, len = 48, { -30807.64, 91240.66 }, { -30804.1, 91244.2 }, { -30800.56, 91247.74 } } },
        { name = "Arctic Hangar", region = "other", island = "arctic_island_playerbase", x = -31136, y = 23.34, z = 91260, air = true, tp = 8, pad = { yaw = 2.36, y = 23.34, { -31107.34, 91217.66 }, { -31110.17, 91214.83 }, { -31113, 91212 }, { -31115.83, 91209.17 }, { -31118.66, 91206.34 } }, lanes = { yaw = 0.79, y = 23.34, len = 48, { -31187.54, 91307.54 }, { -31184, 91304 }, { -31180.46, 91300.46 } } },
        { name = "Creative Island", region = "other", island = "island_15", x = 15797.8, y = 4.66, z = -34024.6, air = false, tp = 3, pad = { yaw = 0, y = 4.66, { 15789.8, -34007.6 }, { 15793.8, -34007.6 }, { 15797.8, -34007.6 }, { 15801.8, -34007.6 }, { 15805.8, -34007.6 } }, lanes = { yaw = 1.57, y = 4.66, len = 48, { 15797.8, -33997.6 }, { 15797.8, -34002.6 }, { 15797.8, -34007.6 } }, water = { yaw = 0, len = 56, x = 15775.8, z = -34066.6 } },
        { name = "Multiplayer Dock", region = "other", island = "island_43_multiplayer_base", x = 12388, y = 7.35, z = -2151.9, air = false, tp = 2, pad = { yaw = 0, y = 7.35, { 12361, -2151.9 }, { 12365, -2151.9 }, { 12369, -2151.9 }, { 12373, -2151.9 }, { 12377, -2151.9 } }, lanes = { yaw = 4.71, y = 7.35, len = 48, { 12342, -2156.9 }, { 12342, -2151.9 }, { 12342, -2146.9 } } },
        { name = "Multiplayer Hangar", region = "other", island = "island_43_multiplayer_base", x = 11895.2, y = 13.86, z = -1891.8, air = true, tp = 1, pad = { yaw = 2.36, y = 13.86, { 11932.86, -1918.14 }, { 11930.03, -1920.97 }, { 11927.2, -1923.8 }, { 11924.37, -1926.63 }, { 11921.54, -1929.46 } }, lanes = { yaw = 2.36, y = 13.86, len = 48, { 11846.74, -1942.26 }, { 11843.2, -1945.8 }, { 11839.66, -1949.34 } } },
        { name = "Dean Hall Coal Quarry", region = "sawyer", island = "sawyer", x = -914.3, y = 35.97, z = -6100.1, air = true, pad = { yaw = 0, y = 30.97, { -922.33, -6100.08 }, { -918.33, -6100.08 }, { -914.33, -6100.08 }, { -910.33, -6100.08 }, { -906.33, -6100.08 } }, lanes = { yaw = 1.57, y = 30.97, len = 48, { -914.33, -6073.08 }, { -914.33, -6078.08 }, { -914.33, -6083.08 } } },
        { name = "Fishing Village", region = "sawyer", island = "sawyer", x = 7043.4, y = 6.55, z = -9713.5, air = true, pad = { yaw = 0.79, y = 6.53, { 7033.79, -9713.85 }, { 7036.62, -9716.67 }, { 7039.44, -9719.5 }, { 7042.27, -9722.33 }, { 7045.1, -9725.16 } }, lanes = { yaw = 0.79, y = 6.45, len = 48, { 7023.91, -9693.97 }, { 7027.44, -9697.5 }, { 7030.98, -9701.04 } } },
        { name = "Frantic Lighthouse", region = "sawyer", island = "sawyer", x = 6185.5, y = 33.91, z = -12101.6, air = false, pad = { yaw = 0, y = 32.44, { 6167.46, -12083.56 }, { 6171.46, -12083.56 }, { 6175.46, -12083.56 }, { 6179.46, -12083.56 }, { 6183.46, -12083.56 } }, lanes = { yaw = 1.57, y = 32.44, len = 24, { 6203.46, -12076.56 }, { 6203.46, -12081.56 }, { 6203.46, -12086.56 } }, water = { yaw = 1.05, len = 44, x = 6217.46, z = -12179.56 } },
        { name = "Greene Farm", region = "sawyer", island = "sawyer", x = 1879.3, y = 12.49, z = -4753.9, air = false, pad = { yaw = 0, y = 7.47, { 1871.27, -4743.92 }, { 1875.27, -4743.92 }, { 1879.27, -4743.92 }, { 1883.27, -4743.92 }, { 1887.27, -4743.92 } }, lanes = { yaw = 0, y = 7.48, len = 48, { 1850.27, -4753.92 }, { 1855.27, -4753.92 }, { 1860.27, -4753.92 } } },
        { name = "Harrison", region = "sawyer", island = "sawyer", x = -5915.6, y = 12.48, z = -6106, air = true, tp = 5, pad = { yaw = 0.79, y = 12.48, { -5934.26, -6114.34 }, { -5931.43, -6117.17 }, { -5928.6, -6120 }, { -5925.77, -6122.83 }, { -5922.94, -6125.66 } }, lanes = { yaw = 2.36, y = 12.48, len = 48, { -5942.06, -6130.46 }, { -5945.6, -6134 }, { -5949.14, -6137.54 } } },
        { name = "Harrison Forestry", region = "sawyer", island = "sawyer", x = -5767.4, y = 12.17, z = -7221.2, air = false, pad = { yaw = 0.79, y = 4.22, { -5821.06, -7307.58 }, { -5818.23, -7310.41 }, { -5815.4, -7313.24 }, { -5812.57, -7316.07 }, { -5809.74, -7318.9 } }, lanes = { yaw = 2.36, y = 4.91, len = 48, { -5827.86, -7227.7 }, { -5831.4, -7231.24 }, { -5834.93, -7234.77 } }, water = { yaw = 1.57, len = 56, x = -5657.4, z = -7405.24 } },
        { name = "Holt Town", region = "sawyer", island = "sawyer", x = -7.4, y = 10.38, z = -4793, air = true, pad = { yaw = 0.79, y = 8.61, { -3.08, -4787.33 }, { -0.25, -4790.15 }, { 2.57, -4792.98 }, { 5.4, -4795.81 }, { 8.23, -4798.64 } }, lanes = { yaw = 0, y = 8.59, len = 48, { -38.43, -4792.98 }, { -33.43, -4792.98 }, { -28.43, -4792.98 } }, water = { yaw = 1.83, len = 56, x = 20.57, z = -4920.98 }, rail = { x = 245.2, y = 6.95, z = -4790.05, heading = 2.05, len = 132.7 } },
        { name = "North Harbour Dock", region = "sawyer", island = "sawyer", x = 1293.8, y = 3.63, z = -3594.4, air = true, tp = 7, pad = { yaw = 0, y = 3.63, { 1285.8, -3611.4 }, { 1289.8, -3611.4 }, { 1293.8, -3611.4 }, { 1297.8, -3611.4 }, { 1301.8, -3611.4 } }, lanes = { yaw = 3.14, y = 3.63, len = 48, { 1322.8, -3616.4 }, { 1317.8, -3616.4 }, { 1312.8, -3616.4 } }, water = { yaw = 1.57, len = 56, x = 1293.8, z = -3572.4 }, rail = { x = 1399.31, y = 7.01, z = -3752.2, heading = -1.55, len = 97.9 } },
        { name = "North Harbour Terminal", region = "sawyer", island = "sawyer", x = 1320.6, y = 6.93, z = -3765.5, air = true, tp = 6, pad = { yaw = 1.57, y = 6.98, { 1337.6, -3757.5 }, { 1337.6, -3761.5 }, { 1337.6, -3765.5 }, { 1337.6, -3769.5 }, { 1337.6, -3773.5 } }, lanes = { yaw = 1.57, y = 6.79, len = 48, { 1320.6, -3790.5 }, { 1320.6, -3795.5 }, { 1320.6, -3800.5 } }, water = { yaw = 1.57, len = 56, x = 1326.6, z = -3573.5 }, rail = { x = 1279.91, y = 7.01, z = -3769.15, heading = 1.59, len = 147.6 } },
        { name = "O'Neill", region = "sawyer", island = "sawyer", x = 4112.9, y = 8.67, z = -5921.6, air = true, tp = 4, pad = { yaw = 2.36, y = 8.67, { 4131.56, -5929.94 }, { 4128.73, -5932.77 }, { 4125.9, -5935.6 }, { 4123.07, -5938.43 }, { 4120.24, -5941.26 } }, lanes = { yaw = 2.36, y = 8.67, len = 48, { 4116.44, -5956.06 }, { 4112.9, -5959.6 }, { 4109.36, -5963.14 } }, rail = { x = 4231.77, y = 7.1, z = -5819.64, heading = -0.83, len = 134.8 } },
        { name = "Olsen Bay Parking Lot", region = "sawyer", island = "sawyer", x = -5648.1, y = 10.68, z = -3358.5, air = true, pad = { yaw = 0, y = 5.68, { -5656.05, -3358.48 }, { -5652.05, -3358.48 }, { -5648.05, -3358.48 }, { -5644.05, -3358.48 }, { -5640.05, -3358.48 } }, lanes = { yaw = 1.57, y = 5.74, len = 48, { -5648.05, -3331.48 }, { -5648.05, -3336.48 }, { -5648.05, -3341.48 } }, water = { yaw = 1.57, len = 20, x = -5576.05, z = -3500.48 } },
        { name = "Olsen Logging Camp", region = "sawyer", island = "sawyer", x = -6002.9, y = 9.35, z = -3307.6, air = false, pad = { yaw = 0, y = 4.35, { -6010.88, -3307.6 }, { -6006.88, -3307.6 }, { -6002.88, -3307.6 }, { -5998.88, -3307.6 }, { -5994.88, -3307.6 } }, lanes = { yaw = 1.57, y = 4.36, len = 48, { -6002.88, -3280.6 }, { -6002.88, -3285.6 }, { -6002.88, -3290.6 } } },
        { name = "Olsen Village Dock", region = "sawyer", island = "sawyer", x = -5568.6, y = 5, z = -3489.1, air = true, pad = { yaw = 1.57, y = 5.35, { -5608.55, -3455.09 }, { -5608.55, -3459.09 }, { -5608.55, -3463.09 }, { -5608.55, -3467.09 }, { -5608.55, -3471.09 } }, lanes = { yaw = 2.36, y = 5.64, len = 48, { -5631.02, -3479.55 }, { -5634.55, -3483.09 }, { -5638.09, -3486.62 } }, water = { yaw = 1.57, len = 20, x = -5568.55, z = -3501.09 } },
        { name = "Packard Sawmill", region = "sawyer", island = "sawyer", x = -2584.3, y = 11.39, z = -9516.4, air = false, pad = { yaw = 1.57, y = 6.39, { -2564.31, -9508.36 }, { -2564.31, -9512.36 }, { -2564.31, -9516.36 }, { -2564.31, -9520.36 }, { -2564.31, -9524.36 } }, lanes = { yaw = 0, y = 6.39, len = 48, { -2607.31, -9516.36 }, { -2602.31, -9516.36 }, { -2597.31, -9516.36 } }, water = { yaw = 1.57, len = 20, x = -2488.31, z = -9594.36 }, rail = { x = -2763.33, y = 10.3, z = -9415.28, heading = -2.62, len = 49.8 } },
        { name = "Sawyer North Lighthouse", region = "sawyer", island = "sawyer", x = -3048.7, y = 17.79, z = -2924.1, air = false, water = { yaw = 2.88, len = 20, x = -3080.66, z = -2962.07 } },
        { name = "Sawyer South Freight Terminal", region = "sawyer", island = "sawyer", x = 7250.1, y = 10, z = -10404.4, air = false, pad = { yaw = 0, y = 6.64, { 7242.05, -10404.44 }, { 7246.05, -10404.44 }, { 7250.05, -10404.44 }, { 7254.05, -10404.44 }, { 7258.05, -10404.44 } }, lanes = { yaw = 1.57, y = 6.64, len = 48, { 7228.05, -10369.44 }, { 7228.05, -10374.44 }, { 7228.05, -10379.44 } } },
        { name = "Sawyer South Parking Lot", region = "sawyer", island = "sawyer", x = 6833.1, y = 18.13, z = -9296.9, air = false, pad = { yaw = 0, y = 13.13, { 6825.06, -9296.86 }, { 6829.06, -9296.86 }, { 6833.06, -9296.86 }, { 6837.06, -9296.86 }, { 6841.06, -9296.86 } }, lanes = { yaw = 1.57, y = 13.13, len = 48, { 6833.06, -9269.86 }, { 6833.06, -9274.86 }, { 6833.06, -9279.86 } }, rail = { x = 6922.13, y = 13.18, z = -9294.27, heading = 0.46, len = 58.9 } },
        { name = "Sawyer South Village", region = "sawyer", island = "sawyer", x = 6868.4, y = 9.93, z = -9820.1, air = true, pad = { yaw = 0, y = 8.1, { 6860.37, -9820.14 }, { 6864.37, -9820.14 }, { 6868.37, -9820.14 }, { 6872.37, -9820.14 }, { 6876.37, -9820.14 } }, lanes = { yaw = 1.57, y = 8.65, len = 48, { 6874.37, -9793.14 }, { 6874.37, -9798.14 }, { 6874.37, -9803.14 } } },
        { name = "Sawyer Wind Farm", region = "sawyer", island = "sawyer", x = 2609.7, y = 22.73, z = -7976, air = false, pad = { yaw = 1.57, y = 21.26, { 2625.65, -7970.04 }, { 2625.65, -7974.04 }, { 2625.65, -7978.04 }, { 2625.65, -7982.04 }, { 2625.65, -7986.04 } }, lanes = { yaw = 0, y = 20.03, len = 48, { 2510.65, -7942.04 }, { 2515.65, -7942.04 }, { 2520.65, -7942.04 } } },
    },
    -- trailer chains: key = chassis classes front to back; per trailer the kingpin z, the z of
    -- its front twist locks (= the front of the container it carries) and how many voxels higher it is
    -- saved (it settles onto the fifth wheel in front); rear = the last deck end
    TRAILERS = {
        ["ext"] = { id = 61, rear = -38, { kingpin = 0, front = 5, lift = 0 } },
        ["ext-ext"] = { id = 65, rear = -87, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -49, front = -44, lift = 1 } },
        ["ext-ext-ext"] = { id = 73, rear = -136, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -49, front = -44, lift = 1 }, { kingpin = -98, front = -93, lift = 2 } },
        ["ext-ext-std"] = { id = 72, rear = -122, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -49, front = -44, lift = 1 }, { kingpin = -98, front = -93, lift = 2 } },
        ["ext-std"] = { id = 64, rear = -73, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -49, front = -44, lift = 1 } },
        ["ext-std-ext"] = { id = 71, rear = -122, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -49, front = -44, lift = 1 }, { kingpin = -84, front = -79, lift = 2 } },
        ["ext-std-std"] = { id = 70, rear = -108, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -49, front = -44, lift = 1 }, { kingpin = -84, front = -79, lift = 2 } },
        ["std"] = { id = 60, rear = -24, { kingpin = 0, front = 5, lift = 0 } },
        ["std-ext"] = { id = 63, rear = -73, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -35, front = -30, lift = 1 } },
        ["std-ext-ext"] = { id = 69, rear = -122, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -35, front = -30, lift = 1 }, { kingpin = -84, front = -79, lift = 2 } },
        ["std-ext-std"] = { id = 68, rear = -108, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -35, front = -30, lift = 1 }, { kingpin = -84, front = -79, lift = 2 } },
        ["std-std"] = { id = 62, rear = -59, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -35, front = -30, lift = 1 } },
        ["std-std-ext"] = { id = 67, rear = -108, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -35, front = -30, lift = 1 }, { kingpin = -70, front = -65, lift = 2 } },
        ["std-std-std"] = { id = 66, rear = -94, { kingpin = 0, front = 5, lift = 0 }, { kingpin = -35, front = -30, lift = 1 }, { kingpin = -70, front = -65, lift = 2 } },
    },
    -- barges by bays: bay k's front edge is at bow - k * bay; the hull runs from front to rear
    BARGES = {
        [1] = { id = 74, bow = 6, bay = 30, front = 9, rear = -28 },
        [2] = { id = 75, bow = 6, bay = 30, front = 9, rear = -58 },
        [4] = { id = 76, bow = 6, bay = 30, front = 9, rear = -118 },
        [6] = { id = 77, bow = 6, bay = 30, front = 9, rear = -178 },
    },
    -- flatcar trains by number of cars: car k's origin is k * pitch behind the first, its front bay at front
    WAGONS = {
        [1] = { id = 78, pitch = 67, front = 29, half = 31 },
        [2] = { id = 79, pitch = 67, front = 29, half = 31 },
        [3] = { id = 80, pitch = 67, front = 29, half = 31 },
    },
    -- CARGO_DATA:END
    ids = nil,      -- resolved component ids (see CARGO.resolve)
    byVid = {},     -- container vehicle id -> owner steam id
    -- Per player: ids base .. base+4 ride on the containers, base+5 is the destination, base+6 the route.
    ID_BASE = MAP.ID_CARGO_BASE,
    IDS_PER_PEER = 8,
}

-- Finds every cargo component in this addon by its tag, so the editor renumbering them can't break
-- spawning. Indexes are 0-based and bounds-checked by the engine.
function CARGO.resolve()
    if CARGO.ids then return CARGO.ids end
    local ids = { cargo = {}, air = {}, trailer = {}, barge = {}, wagon = {} }
    local aq, addonIndex, aok = safeServerQuery("getAddonIndex")
    if aq and aok and addonIndex and server.getAddonData and server.getLocationData and
        server.getLocationComponentData then
        local addon = server.getAddonData(addonIndex)
        for li = 0, ((addon and addon.location_count) or 0) - 1 do
            local loc, lok = server.getLocationData(addonIndex, li)
            if lok and loc then
                for ci = 0, (loc.component_count or 0) - 1 do
                    local c, cok = server.getLocationComponentData(addonIndex, li, ci)
                    local tags = cok and c and c.id and tostring(c.tags_full or "") or ""
                    local kind, key = tags:match("polar_(%a+)=([%w%-]+)")
                    if kind == "cargo" or kind == "air" then
                        if CARGO.TYPES[key] then
                            ids[kind][key] = ids[kind][key] or {}
                            ids[kind][key][#ids[kind][key] + 1] = c.id
                        end
                    elseif kind == "trailer" then
                        ids.trailer[key] = c.id
                    elseif (kind == "barge" or kind == "wagon") and tonumber(key) then
                        ids[kind][tonumber(key)] = c.id
                    end
                end
            end
        end
    end
    for kind, list in pairs(CARGO.FALLBACK) do
        for size, l in pairs(list) do
            if not ids[kind][size] then ids[kind][size] = l end
        end
    end
    for key, t in pairs(CARGO.TRAILERS) do ids.trailer[key] = ids.trailer[key] or t.id end
    for n, b in pairs(CARGO.BARGES) do ids.barge[n] = ids.barge[n] or b.id end
    for n, w in pairs(CARGO.WAGONS) do ids.wagon[n] = ids.wagon[n] or w.id end
    CARGO.ids = ids
    return ids
end

function CARGO.randomSize()
    local total = 0
    for _, size in ipairs(CARGO.ORDER) do total = total + CARGO.TYPES[size].weight end
    local r = math.random() * total
    for _, size in ipairs(CARGO.ORDER) do
        r = r - CARGO.TYPES[size].weight
        if r <= 0 then return size end
    end
    return CARGO.ORDER[1]
end

-- How many containers a job has out (up to CARGO_MAX_PER_PLAYER).
function CARGO.count(job)
    local n = 0
    for _ in pairs(job.containers) do n = n + 1 end
    return n
end

-- ── geometry ──────────────────────────────────────────────────────────────────────────

-- A transform at (x, y, z) facing yaw: its local +z points along (sin yaw, cos yaw). Built by hand
-- rather than with matrix.rotationY so it doesn't depend on that function's sign convention: the
-- columns are the local x, y, z axes in world space, then the position.
function CARGO.frame(x, y, z, yaw)
    local c, s = math.cos(yaw), math.sin(yaw)
    return { c, 0, -s, 0, 0, 1, 0, 0, s, 0, c, 0, x, y, z, 1 }
end

-- A point given in a frame's local voxels (0.25 m), in world metres.
function CARGO.local2world(x, y, z, yaw, lx, ly, lz)
    local c, s = math.cos(yaw), math.sin(yaw)
    return x + (lx * c + lz * s) * 0.25, y + ly * 0.25, z + (-lx * s + lz * c) * 0.25
end

-- Does any of the sample points of rectangle a (centre, corners, edge midpoints) fall inside rectangle b?
-- Rectangles are { x, z, yaw, halfL, halfW } (halfL along the yaw, in metres).
function CARGO.rectHits(a, b)
    local ca, sa = math.cos(a.yaw), math.sin(a.yaw)
    local cb, sb = math.cos(b.yaw), math.sin(b.yaw)
    for _, u in ipairs({ -1, -0.5, 0, 0.5, 1 }) do
        for _, v in ipairs({ -1, 0, 1 }) do
            local px = a.x + u * a.halfL * sa + v * a.halfW * ca
            local pz = a.z + u * a.halfL * ca - v * a.halfW * sa
            local dx, dz = px - b.x, pz - b.z
            if math.abs(dx * sb + dz * cb) <= b.halfL and math.abs(dx * cb - dz * sb) <= b.halfW then return true end
        end
    end
    return false
end

-- Nothing spawns into anything: is the footprint (centre cx, cz, long axis yaw, halfL / halfW in metres)
-- clear of every part of every player creation (each body, with room to spare), every cargo container,
-- the whole length of every trailer set / barge / train we've put out, and everyone on foot?
-- Returns true, or false and what's in the way.
function CARGO.areaFree(cx, cz, yaw, halfL, halfW)
    local area = { x = cx, z = cz, yaw = yaw, halfL = halfL, halfW = halfW }
    local cy, sy = math.cos(yaw), math.sin(yaw)
    local function inside(x, z, margin)
        local dx, dz = x - cx, z - cz
        return math.abs(dx * sy + dz * cy) <= halfL + margin and math.abs(dx * cy - dz * sy) <= halfW + margin
    end
    local function vehicleIn(vid, margin)
        local q, m, ok = safeServerQuery("getVehiclePos", vid)
        if not (q and ok and m) then return false end
        local x, _, z = matrix.position(m)
        return inside(x, z, margin)
    end
    -- containers: their real footprint (length by size, along their own heading)
    for vid, steam_id in pairs(CARGO.byVid) do
        local q, m, ok = safeServerQuery("getVehiclePos", vid)
        if q and ok and m then
            local job = g_savedata.cargo[steam_id]
            local c = job and job.containers[vid]
            local x, _, z = matrix.position(m)
            local box = { x = x, z = z, yaw = math.atan(m[9] or 0, m[11] or 1),
                halfL = (c and CARGO.TYPES[c.size] and CARGO.TYPES[c.size].hz or 29) * 0.25 + 0.2, halfW = 1.6 }
            if CARGO.rectHits(box, area) or CARGO.rectHits(area, box) then return false, "a container" end
        end
    end
    for _, job in pairs(g_savedata.cargo) do
        for _, c in ipairs(job.carriers or {}) do
            if c.fp then
                if CARGO.rectHits(c.fp, area) or CARGO.rectHits(area, c.fp) then return false, "a " .. (c.kind or "carrier") end
            elseif vehicleIn(c.vid, 12) then
                return false, "a " .. (c.kind or "carrier")
            end
        end
    end
    for _, g in pairs(groups) do
        for vid in pairs(g.vehicles) do
            if vehicleIn(vid, 3) then return false, "a vehicle" end
        end
    end
    for peer in pairs(players) do
        local m, ok = server.getPlayerPos(peer)
        if ok and m then
            local x, _, z = matrix.position(m)
            if inside(x, z, 1) then return false, "someone on foot" end
        end
    end
    return true
end

-- ── places ────────────────────────────────────────────────────────────────────────────
-- Place tables: pad = { yaw, y, {x, z} x5 } (pad[1..5] are the slots: positional entries start at 1
-- whatever named fields are next to them), lanes = { yaw, y, len, {x, z} x3 }, water = { yaw, len, x, z },
-- rail = { x, y, z, heading, len }.

-- Every point of a place a container counts as "there" at: its centre and each of its spots.
function CARGO.spots(p)
    local s = { { p.x, p.z } }
    if p.pad then s[#s + 1] = p.pad[3] end
    if p.lanes then s[#s + 1] = p.lanes[2] end
    if p.water then s[#s + 1] = { p.water.x, p.water.z } end
    if p.rail then
        s[#s + 1] = { p.rail.x + math.sin(p.rail.heading) * p.rail.len / 2, p.rail.z + math.cos(p.rail.heading) * p.rail.len / 2 }
    end
    return s
end

-- The cargo place a player at (x, z) is at: within PICKUP_POINT_M of its centre or PICKUP_SPOT_M of
-- any of its pad / lanes / water / rail spots. Returns its index or nil.
function CARGO.placeAt(x, z)
    local best, bestD
    for i, p in ipairs(CARGO.PLACES) do
        local d = (p.x - x) ^ 2 + (p.z - z) ^ 2
        local near = d <= CARGO.PICKUP_POINT_M ^ 2
        for _, s in ipairs(CARGO.spots(p)) do
            if (s[1] - x) ^ 2 + (s[2] - z) ^ 2 <= CARGO.PICKUP_SPOT_M ^ 2 then near = true end
        end
        if near and (not bestD or d < bestD) then best, bestD = i, d end
    end
    return best
end

-- Where the destination circle goes for a mode: the spot that kind of carrier arrives at.
function CARGO.anchor(p, mode)
    if mode == "ship" and p.water then return p.water.x, p.water.z end
    if mode == "train" and p.rail then
        return p.rail.x + math.sin(p.rail.heading) * p.rail.len / 2, p.rail.z + math.cos(p.rail.heading) * p.rail.len / 2
    end
    if mode == "truck" and p.lanes then return p.lanes[2][1], p.lanes[2][2] end
    if p.pad then return p.pad[3][1], p.pad[3][2] end
    return p.x, p.z
end

-- Can this place send this mode?
function CARGO.serves(p, mode)
    if mode == "base" then return p.pad ~= nil end
    if mode == "plane" then return p.air and p.pad ~= nil end
    if mode == "truck" then return p.lanes ~= nil end
    if mode == "ship" then return p.water ~= nil end
    if mode == "train" then return p.rail ~= nil end
    return false
end

function CARGO.km(a, b)
    return math.sqrt((a.x - b.x) ^ 2 + (a.z - b.z) ^ 2) / 1000
end

-- A random destination for a mode from an origin, or nil. Truck and train stay on the same island;
-- a truck can deliver anywhere it can drive to, the others need the same kind of spot at the far end.
function CARGO.pickDest(origin, mode, minKm, otherIsland)
    local cands = {}
    for i, p in ipairs(CARGO.PLACES) do
        local ok = p ~= origin and CARGO.km(origin, p) >= (minKm or CONFIG.CARGO_MIN_DISTANCE_KM)
        if ok and (mode == "truck" or mode == "train") and p.island ~= origin.island then ok = false end
        if ok and otherIsland and p.island == origin.island then ok = false end
        if ok and mode == "truck" then ok = p.pad ~= nil or p.lanes ~= nil end
        if ok and mode ~= "truck" then ok = CARGO.serves(p, mode) end
        if ok then cands[#cands + 1] = i end
    end
    if #cands == 0 then return nil end
    return cands[math.random(1, #cands)]
end

-- ── what to spawn ─────────────────────────────────────────────────────────────────────

-- Works out where everything for a new set goes: the carrier (if the mode has one) and each container.
-- Returns { carrier = { comp, m, kind } or nil, containers = { { size, comp, m } ... } } or nil, reason.
-- With no sizes it plans just the carrier (an empty barge or trailers for the next leg of a route).
function CARGO.plan(mode, place, sizes, air)
    local ids = CARGO.resolve()
    local kind = air and "air" or "cargo"
    local function box(size)
        local l = ids[kind][size]
        return l[math.random(1, #l)]
    end
    local out = { containers = {} }
    if mode == "base" or mode == "plane" then
        local pad = place.pad
        local free, blocker = {}, nil
        for k = 1, #pad do
            local s = pad[k]
            local ok, what = CARGO.areaFree(s[1], s[2], pad.yaw, CARGO.SLOT_HALF_L, CARGO.SLOT_HALF_W)
            if ok then free[#free + 1] = s else blocker = blocker or what end
        end
        if #free < #sizes then
            return nil, "Not enough room on the cargo platform here: " .. (blocker or "something") ..
                " is in the way. Clear it, or try another place."
        end
        for i, size in ipairs(sizes) do
            out.containers[i] = { size = size, comp = box(size),
                m = CARGO.frame(free[i][1], pad.y + 1.375 + 0.25, free[i][2], pad.yaw) }   -- one block above the ground
        end
        return out
    end
    if mode == "truck" then
        local lanes = place.lanes
        local key = {}
        for i, size in ipairs(sizes) do key[i] = CARGO.TYPES[size].chassis end
        if #key == 0 then key[1] = "ext" end                  -- empty trailers for a route: one extended
        key = table.concat(key, "-")
        local chain = CARGO.TRAILERS[key]
        if not chain then return nil, "There's no trailer set for that mix." end
        local lengthM = (5 - chain.rear) * 0.25
        if lengthM > lanes.len then
            return nil, "That's " .. math.ceil(lengthM) .. " m of trailers and the truck lanes here are " .. lanes.len ..
                " m long. Try fewer or shorter containers."
        end
        local yaw, dx, dz = lanes.yaw, math.sin(lanes.yaw), math.cos(lanes.yaw)
        local lane, blocker
        for k = 1, #lanes do
            local s = lanes[k]
            local ok, what = CARGO.areaFree(s[1], s[2], yaw, lanes.len / 2, 2.4)
            if ok then lane = s break end
            blocker = blocker or what
        end
        if not lane then
            return nil, "All the truck lanes here are blocked (" .. (blocker or "something") .. " in the way). Clear one or try another place."
        end
        -- the set's front (kingpin + 1.25 m of deck) at the lane's front end, which faces open ground
        local ox, oz = lane[1] + dx * (lanes.len / 2 - 1.5), lane[2] + dz * (lanes.len / 2 - 1.5)
        local oy = lanes.y + 1.875 + 0.1                       -- standing on its landing legs (bottom 7.5 voxels down)
        out.carrier = { comp = CARGO.resolve().trailer[key], m = CARGO.frame(ox, oy, oz, yaw), kind = "trailers",
            fp = { x = ox - dx * (lengthM / 2 - 1.25), z = oz - dz * (lengthM / 2 - 1.25), yaw = yaw,
                halfL = lengthM / 2, halfW = 1.6 } }
        for i, size in ipairs(sizes) do
            local cz = chain[i].front - CARGO.TYPES[size].hz
            -- spawns resting on the deck (raised one block over the kingpin), its corner connectors 2 voxels
            -- above the twist locks: connectors mate 2 apart, so it is locked on from the start. Trailers
            -- behind the first are saved `lift` voxels higher and settle onto their fifth wheels with it
            local x, y, z = CARGO.local2world(ox, oy, oz, yaw, 0, 6 + (chain[i].lift or 0), cz)
            out.containers[i] = { size = size, comp = box(size), m = CARGO.frame(x, y, z, yaw) }
        end
        return out
    end
    if mode == "ship" then
        local w = place.water
        local need = 0
        for _, size in ipairs(sizes) do need = need + CARGO.TYPES[size].bays end
        if need == 0 then need = 6 end                         -- an empty barge for a route: the biggest
        local barge
        for _, n in ipairs({ 1, 2, 4, 6 }) do
            local b = CARGO.BARGES[n]
            if b and n >= need and (b.front - b.rear + 1) * 0.25 <= w.len then barge = n break end
        end
        if not barge and #sizes == 0 then
            for _, n in ipairs({ 6, 4, 2, 1 }) do
                local b = CARGO.BARGES[n]
                if not barge and b and (b.front - b.rear + 1) * 0.25 <= w.len then barge = n end
            end
        end
        if not barge then return nil, "The water here is too short for a barge that size. Try fewer or shorter containers." end
        local b = CARGO.BARGES[barge]
        local yaw, dx, dz = w.yaw, math.sin(w.yaw), math.cos(w.yaw)
        local free, what = CARGO.areaFree(w.x, w.z, yaw, (b.front - b.rear) * 0.125 + 2, 4)
        if not free then
            return nil, "The water at the quay here isn't clear (" .. what .. " in the way). Move it and try again."
        end
        local mid = (b.front + b.rear) / 2 * 0.25
        local ox, oy, oz = w.x - dx * mid, 0.3, w.z - dz * mid
        out.carrier = { comp = ids.barge[barge], m = CARGO.frame(ox, oy, oz, yaw), kind = "barge",
            fp = { x = w.x, z = w.z, yaw = yaw, halfL = (b.front - b.rear) * 0.125, halfW = 2.7 } }
        local bay = 0
        for i, size in ipairs(sizes) do
            local t = CARGO.TYPES[size]
            local cz = b.bow - bay * b.bay - t.hz
            bay = bay + t.bays
            local x, y, z = CARGO.local2world(ox, oy, oz, yaw, 0, 6, cz)       -- resting on the deck, locked on
            out.containers[i] = { size = size, comp = box(size), m = CARGO.frame(x, y, z, yaw) }
        end
        return out
    end
    if mode == "train" then
        local r = place.rail
        local cars = CARGO.WAGONS[#sizes]
        if not cars then return nil, "Trains carry 1 to 3 containers." end
        local lengthM = ((cars.half + 1) * 2 + cars.pitch * (#sizes - 1)) * 0.25
        if lengthM > r.len then
            return nil, "That train is " .. math.ceil(lengthM) .. " m and the straight track here is " ..
                math.floor(r.len) .. " m. Try fewer containers."
        end
        local yaw, dx, dz = r.heading, math.sin(r.heading), math.cos(r.heading)
        local runX, runZ = r.x + dx * r.len / 2, r.z + dz * r.len / 2
        local free, what = CARGO.areaFree(runX, runZ, yaw, lengthM / 2, 2.5)
        if not free then
            return nil, "The track here isn't clear (" .. what .. " in the way). Move it and try again."
        end
        local back = cars.pitch * (#sizes - 1) * 0.125
        local ox, oy, oz = runX + dx * back, r.y + CARGO.TRAIN_LIFT, runZ + dz * back
        out.carrier = { comp = ids.wagon[#sizes], m = CARGO.frame(ox, oy, oz, yaw), kind = "train",
            fp = { x = runX, z = runZ, yaw = yaw, halfL = lengthM / 2, halfW = 1.6 } }
        for i, size in ipairs(sizes) do
            local cz = cars.front - cars.pitch * (i - 1) - CARGO.TYPES[size].hz
            local x, y, z = CARGO.local2world(ox, oy, oz, yaw, 0, 5, cz)       -- resting on the deck, locked on
            out.containers[i] = { size = size, comp = box(size), m = CARGO.frame(x, y, z, yaw) }
        end
        return out
    end
    return nil, "Unknown kind of cargo."
end

-- Spawns one addon component. Returns vehicle id, group id, or nil.
function CARGO.spawn(comp, m)
    local aq, addonIndex, aok = safeServerQuery("getAddonIndex")
    if not (aq and aok and addonIndex) then return nil end
    local sq, vid, sok, _, gid = safeServerQuery("spawnAddonVehicle", m, addonIndex, comp)
    if sq and sok and type(vid) == "number" and vid > 0 then return vid, gid end
    return nil
end

-- ── markers ───────────────────────────────────────────────────────────────────────────

function CARGO.clearMarkers(peer_id)
    local base = CARGO.ID_BASE + peer_id * CARGO.IDS_PER_PEER
    for id = base, base + 5 do
        safeServer("removeMapObject", peer_id, id)
        g_savedata.markerIds[id] = nil
    end
    safeServer("removeMapLine", peer_id, base + 6)
    g_savedata.markerIds[base + 6] = nil
end

function CARGO.drawMarkers(peer_id, job)
    CARGO.clearMarkers(peer_id)
    local d = CARGO.PLACES[job.dest]
    if not d then return end
    local ax, az = CARGO.anchor(d, job.mode)
    local base = CARGO.ID_BASE + peer_id * CARGO.IDS_PER_PEER
    for vid, c in pairs(job.containers) do
        local t = CARGO.TYPES[c.size]
        safeServer("addMapObject", peer_id, base + c.mark - 1, MAP.POS_VEHICLE, MAP.ICON_CARGO, 0, 0, 0, 0, vid, 0,
            "Your " .. t.name, 0, "Your " .. t.name .. "\nTake it to " .. job.dest_name .. " for $" .. fmtMoney(c.payout),
            255, 190, 0, 255)
        g_savedata.markerIds[base + c.mark - 1] = peer_id
    end
    local legNote = job.legs and (" (leg " .. job.leg .. " of " .. #job.legs .. ")") or ""
    safeServer("addMapObject", peer_id, base + 5, MAP.POS_FIXED, MAP.ICON_DELIVERY, ax, az, 0, 0, 0, 0,
        "Deliver here: " .. job.dest_name .. legNote, CONFIG.CARGO_DELIVERY_RADIUS,
        "Bring your containers inside this circle by " .. CARGO.MODES[job.mode].name .. ".", 255, 190, 0, 255)
    g_savedata.markerIds[base + 5] = peer_id
    local o = CARGO.PLACES[job.origin]
    if o then
        local ox, oz = CARGO.anchor(o, job.mode)
        safeServer("addMapLine", peer_id, base + 6, matrix.translation(ox, 0, oz), matrix.translation(ax, 0, az),
            0.5, 255, 190, 0, 200)
        g_savedata.markerIds[base + 6] = peer_id
    end
end

-- ── job lifecycle ─────────────────────────────────────────────────────────────────────

function CARGO.dropCarriers(job)
    for _, c in ipairs(job.carriers or {}) do
        if c.gid and c.gid >= 0 then
            safeServer("despawnVehicleGroup", c.gid, true)
        else
            safeServer("despawnVehicle", c.vid, true)
        end
    end
    job.carriers = {}
end

-- Ends a whole job: forgets it, takes its markers down and removes its containers (unless they're
-- already gone) and its carriers.
function CARGO.finish(steam_id, keepContainers)
    local job = g_savedata.cargo[steam_id]
    if not job then return nil end
    g_savedata.cargo[steam_id] = nil
    for vid in pairs(job.containers or {}) do
        CARGO.byVid[vid] = nil
        if not keepContainers then safeServer("despawnVehicle", vid, true) end
    end
    CARGO.dropCarriers(job)
    local peer = steamToPeer[steam_id]
    if peer then CARGO.clearMarkers(peer) end
    return job
end

-- Takes one container out of its job (delivered or lost); the job ends with its last container.
function CARGO.drop(steam_id, vid, despawn)
    local job = g_savedata.cargo[steam_id]
    CARGO.byVid[vid] = nil
    if despawn then safeServer("despawnVehicle", vid, true) end
    if not job or not job.containers[vid] then return end
    job.containers[vid] = nil
    local peer = steamToPeer[steam_id]
    if not next(job.containers) then
        g_savedata.cargo[steam_id] = nil
        CARGO.dropCarriers(job)
        if peer then CARGO.clearMarkers(peer) end
    elseif peer then
        CARGO.drawMarkers(peer, job)
    end
end

-- Where a container is and how far it is from the nearest point of the job's destination, or nil.
function CARGO.locate(job, vid)
    local q, m, ok = safeServerQuery("getVehiclePos", vid)
    if not (q and ok and m) then return nil end
    local x, _, z = matrix.position(m)
    local d = CARGO.PLACES[job.dest]
    if not d then return x, z, nil end
    local best
    for _, s in ipairs(CARGO.spots(d)) do
        local dist = math.sqrt((x - s[1]) ^ 2 + (z - s[2]) ^ 2)
        if not best or dist < best then best = dist end
    end
    return x, z, best
end

-- The closest of the job's containers to the destination, in metres (nil if none can be found).
function CARGO.nearest(job)
    local best
    for vid in pairs(job.containers) do
        local _, _, dist = CARGO.locate(job, vid)
        if dist and (not best or dist < best) then best = dist end
    end
    return best
end

-- A route leg is done: every container is at this leg's destination. Set the next leg up, with its
-- carrier (an empty barge at the quay, or empty trailers in the truck lanes) waiting there.
function CARGO.nextLeg(steam_id, job)
    local peer = steamToPeer[steam_id]
    local here = CARGO.PLACES[job.dest]
    job.leg = job.leg + 1
    local leg = job.legs[job.leg]
    job.origin, job.dest, job.mode = job.dest, leg.dest, leg.mode
    job.dest_name = CARGO.PLACES[leg.dest].name
    for _, c in pairs(job.containers) do c.arrived, c.toldArrived = nil, nil end
    local note = ""
    if (leg.mode == "ship" and here.water) or (leg.mode == "truck" and here.lanes) then
        local plan = CARGO.plan(leg.mode, here, {}, false)
        if plan and plan.carrier then
            local vid, gid = CARGO.spawn(plan.carrier.comp, plan.carrier.m)
            if vid then
                job.carriers[#job.carriers + 1] = { vid = vid, gid = gid, kind = plan.carrier.kind, fp = plan.carrier.fp }
                note = leg.mode == "ship" and " An empty barge is waiting at the quay for them." or
                    " Empty trailers are waiting in the truck lanes for them."
            end
        end
    end
    if peer then
        notify(peer, "Leg done",
            "Your containers made it to " .. here.name .. ". Next: " .. CARGO.MODES[leg.mode].name .. " to " ..
            job.dest_name .. "." .. note, "GREEN")
        CARGO.drawMarkers(peer, job)
    end
end

-- One delivery/teleport check for one container. Returns true if it was paid.
function CARGO.check(steam_id, job, vid, nowMs)
    local c = job.containers[vid]
    local x, z, distToDest = CARGO.locate(job, vid)
    local peer = steamToPeer[steam_id]
    if not x then
        CARGO.drop(steam_id, vid)
        if peer then say(peer, "One of your containers is gone (removed or destroyed), so that one won't pay.") end
        return false
    end
    if c.lastMs and nowMs > c.lastMs then
        local moved = math.sqrt((x - c.lastX) ^ 2 + (z - c.lastZ) ^ 2)
        if moved > CONFIG.CARGO_MAX_SPEED * (nowMs - c.lastMs) / 1000 + 50 then c.teleported = true end
    end
    c.lastX, c.lastZ, c.lastMs = x, z, nowMs
    if not distToDest or distToDest > CONFIG.CARGO_DELIVERY_RADIUS then return false end
    if c.teleported then
        if not c.warnedTp then
            c.warnedTp = true
            if peer then say(peer, "That " .. CARGO.TYPES[c.size].name .. " was teleported, so it doesn't pay.") end
        end
        return false
    end
    if job.legs and job.leg < #job.legs then
        c.arrived = true
        for _, other in pairs(job.containers) do
            if not other.arrived then
                if peer and not c.toldArrived then
                    c.toldArrived = true
                    say(peer, "One container is at " .. job.dest_name .. ", waiting for the rest.")
                end
                return false
            end
        end
        CARGO.nextLeg(steam_id, job)
        return false
    end
    CARGO.drop(steam_id, vid, true)
    addBalance(steam_id, c.payout)
    if peer then
        local left = g_savedata.cargo[steam_id] and CARGO.count(g_savedata.cargo[steam_id]) or 0
        notify(peer, "Delivered",
            "Your " .. CARGO.TYPES[c.size].name .. " made it to " .. job.dest_name .. ": +$" .. fmtMoney(c.payout) ..
            ". You now have $" .. fmtMoney(getBalance(steam_id)) .. "." ..
            (left > 0 and (" " .. left .. " more to go.") or ""), "GREEN")
    end
    dbgLog(4, "ECONOMY", tostring(job.owner_name) .. " delivered a " .. c.size .. " container to " .. job.dest_name ..
        " for $" .. fmtMoney(c.payout))
    return true
end

-- Every container on the map right now, all players.
function CARGO.activeCount()
    local n = 0
    for _ in pairs(CARGO.byVid) do n = n + 1 end
    return n
end

-- After a reload: re-link containers to their jobs, drop jobs whose containers are gone or whose
-- owner isn't here, and put the owner's markers back.
function CARGO.restore()
    CARGO.byVid = {}
    for steam_id, job in pairs(g_savedata.cargo) do
        if type(job) ~= "table" or type(job.containers) ~= "table" or not CARGO.MODES[job.mode or "base"]
            or not CARGO.PLACES[tonumber(job.dest) or 0] then
            -- a job saved by an older version of this script
            if type(job) == "table" then
                if job.vid then safeServer("despawnVehicle", job.vid, true) end
                for vid in pairs(type(job.containers) == "table" and job.containers or {}) do
                    safeServer("despawnVehicle", vid, true)
                end
            end
            g_savedata.cargo[steam_id] = nil
        elseif not steamToPeer[steam_id] then
            CARGO.finish(steam_id)
        else
            job.mode = job.mode or "base"
            job.carriers = job.carriers or {}
            for vid, c in pairs(job.containers) do
                if CARGO.TYPES[c.size] and CARGO.locate(job, vid) then
                    c.lastMs = nil
                    CARGO.byVid[vid] = steam_id
                else
                    job.containers[vid] = nil
                end
            end
            if next(job.containers) then
                CARGO.drawMarkers(steamToPeer[steam_id], job)
            else
                CARGO.finish(steam_id, true)
            end
        end
    end
end


--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- UI
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

-- Updates a player's popup screen, skipping the server call if the content is unchanged from the cache.
local function sendPopup(peer_id, ui_id, name, show, text, x, y)
    popupCache[peer_id] = popupCache[peer_id] or {}
    local key = show and (text .. "\0" .. tostring(x) .. "," .. tostring(y)) or "__HIDDEN__"
    if popupCache[peer_id][ui_id] == key then return end
    popupCache[peer_id][ui_id] = key
    server.setPopupScreen(peer_id, ui_id, name, show, text, x, y)
end

local UI_SEP = "________________"

-- Builds the main HUD panel text for a player (uptime, playtime, owned vehicles, settings).
local function buildMain(peer_id, playerCount)
    local p = getP(peer_id)
    if not p then return "" end
    local uptime = (server.getTimeMillisec() - TIMER.startMs) / 1000
    local playtime = g_savedata.playtime[p.steam_id] or 0

    local myGroups = groupsOwnedBy(p.steam_id)
    local vehText
    if #myGroups == 0 then
        vehText = "none"
    else
        local parts = {}
        for _, gid in ipairs(myGroups) do parts[#parts + 1] = "#" .. gid end
        vehText = table.concat(parts, ", ")
    end

    return
        "" .. CONFIG.SERVER_NAME .. "\n" ..
        (workshopAllowed(p.steam_id) and "Workshop allowed" or "No workshop") .. "\n" ..
        UI_SEP .. "\n" ..
        fmtHMSShort(uptime) .. "\n" ..
        "TPS: " .. string.format("%.0f", TIMER.tpsNow) .. "\n" ..
        "Players: " .. playerCount .. "\n" ..
        UI_SEP .. "\n" ..
        fmtHMSShort(playtime) .. "\n" ..
        "Vehicles: " .. vehText .. "\n" ..
        "Balance: $" .. fmtMoney(getBalance(p.steam_id)) .. "\n" ..
        UI_SEP .. "\n" ..
        "Antisteal: " .. onOff(p.antisteal) .. "\n" ..
        "PvP: " .. onOff(p.pvp) .. "\n" ..
        "Hidden: " .. onOff(p.hidden)
end

-- Builds the center-screen auth-gate text shown to unauthed players, pointing at ?auth or ?noworkshop.
local function buildCenter(peer_id)
    local p = getP(peer_id)
    if not p or p.authed then return "" end
    return
        "" .. CONFIG.SERVER_NAME .. "\n" ..
        (g_savedata.workshopAll and "Workshop vehicles are allowed.\n" or "Only vehicles you built yourself, no workshop.\n") ..
        (p.revoked and "Type ?auth to start building again." or "Type ?noworkshop to start building.") .. "\n" ..
        "Have a quick look at ?rules first."
end

-- Pushes both the auth-gate popup and the main stats popup to a player, only if not authed/UI-enabled respectively.
local function refreshUI(peer_id, playerCount)
    local p = getP(peer_id)
    if not p then return end
    sendPopup(peer_id, UI.CENTER, "Auth", not p.authed, buildCenter(peer_id), UI.X_CENTER, UI.Y_CENTER)
    sendPopup(peer_id, UI.MAIN, "Stats", p.ui, p.ui and buildMain(peer_id, playerCount) or "", UI.X_MAIN, UI.Y_MAIN)
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- HELP
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
local COMMAND_HELP = {
    ["?help"] = {
        tier = "everyone",
        usage = "?help [command]",
        detail = "Shows the full command list, or the same short detail for just one command if given.",
    },
    ["?man"] = {
        tier = "everyone",
        usage = "?man [command]",
        detail = "Shows the full manpage-style documentation for a command.",
    },
    ["?noworkshop"] = {
        tier = "everyone",
        usage = "?noworkshop",
        detail = "First-time auth that unlocks the workbench.",
    },
    ["?auth"] = {
        tier = "everyone",
        usage = "?auth",
        detail = "Re-authorizes you after a revoke.",
    },
    ["?ui"] = {
        tier = "everyone",
        usage = "?ui",
        detail = "Toggles your on-screen stats panel on or off.",
    },
    ["?die"] = {
        tier = "everyone",
        usage = "?die",
        detail = "Kills your own character.",
    },
    ["?heal"] = {
        tier = "everyone",
        usage = "?heal",
        detail = "Fully heals you (with PvP on, not while dead or within " .. CONFIG.PVP_COMBAT_LOCK_SEC .. "s of taking damage).",
    },
    ["?admins"] = {
        tier = "everyone",
        usage = "?admins",
        detail = "Lists every admin currently online with their rank.",
    },
    ["?link"] = {
        tier = "everyone",
        usage = "?link",
        detail = "Shows a 6-digit code that links your Steam account to Discord (/link code: there).",
    },
    ["?unlink"] = {
        tier = "everyone",
        usage = "?unlink",
        detail = "Unlinks your Steam account from Discord.",
    },
    ["?rules"] = {
        tier = "everyone",
        usage = "?rules",
        detail = "Shows the server rules.",
    },
    ["?tp"] = {
        tier = "everyone",
        usage = "?tp [location id]",
        detail = "Teleports you to one of the named map locations.",
    },
    ["?c"] = {
        tier = "authed",
        usage = "?c [vehicle # | all]",
        detail = "Removes your oldest vehicle, or one by vehicle number, or all of them with a/all.",
    },
    ["?r"] = {
        tier = "authed",
        usage = "?r [vehicle #]",
        detail = "Repairs one of your vehicles (and refills its fuel for free), or all of them if no id is given.",
    },
    ["?f"] = {
        tier = "authed",
        usage = "?f [vehicle #]",
        detail = "Flips one of your vehicles upright, or all of them if no id is given.",
    },
    ["?vtp"] = {
        tier = "authed",
        usage = "?vtp [vehicle #]",
        detail = "Teleports one of your vehicles to you.",
    },
    ["?goto"] = {
        tier = "authed",
        usage = "?goto [vehicle #]",
        detail = "Teleports you into a seat on one of your vehicles, the main seat if it has one.",
    },
    ["?as"] = {
        tier = "authed",
        usage = "?as",
        detail = "Toggles antisteal on all your vehicles, blocking other players from editing or deleting them.",
    },
    ["?pvp"] = {
        tier = "authed",
        usage = "?pvp",
        detail = "Toggles whether your vehicles and you personally can take damage.",
    },
    ["?hide"] = {
        tier = "authed",
        usage = "?hide",
        detail = "Toggles hiding you and your vehicles from the map for everyone else.",
    },
    ["?tool"] = {
        tier = "authed",
        usage = "?tool [id|name]",
        detail = "Buys and gives you one piece of equipment.",
    },
    ["?balance"] = {
        tier = "authed",
        usage = "?balance",
        detail = "Shows your current money balance.",
    },
    ["?pay"] = {
        tier = "authed",
        usage = "?pay [player] [amount]",
        detail =
        "Pays another player money directly; admins instead inject (or with a negative amount, deduct) money without spending their own.",
    },
    ["?requestpay"] = {
        tier = "authed",
        usage = "?requestpay [player] [amount]",
        detail = "Asks another player to pay you, which they must accept via ?accept or ?decline.",
    },
    ["?accept"] = {
        tier = "authed",
        usage = "?accept",
        detail = "Pays whatever pending ?requestpay request is currently aimed at you.",
    },
    ["?decline"] = {
        tier = "authed",
        usage = "?decline",
        detail = "Refuses whatever pending ?requestpay request is currently aimed at you.",
    },
    ["?cargo"] = {
        tier = "authed",
        usage = "?cargo [double|triple] [base|truck|ship|plane|train] [short|standard|extended|hc ...] | route ship|plane | status | cancel | places",
        detail = "Cargo by platform, SIBTaT truck trailers, barge, plane or train from any cargo place on Sawyer and Arid. ?man cargo explains it all.",
    },
    ["?deliver"] = {
        tier = "authed",
        usage = "?deliver",
        detail = "Checks your cargo job: pays for every container at the destination, otherwise tells you how far off they are.",
    },
    ["?warn"] = {
        tier = "moderator",
        usage = "?warn [player] [reason]",
        detail =
        "Warns a player, de-auths them, and removes all their vehicles; repeated warnings escalate to a kick or ban.",
    },
    ["?kill"] = {
        tier = "moderator",
        usage = "?kill [player]",
        detail = "Kills a player's character.",
    },
    ["?ban"] = {
        tier = "moderator",
        usage = "?ban [player|steam id] [reason]",
        detail = "Bans a player permanently, online or not; with the PolarManager link on, everywhere they're linked.",
    },
    ["?unban"] = {
        tier = "moderator",
        usage = "?unban [steam_id]",
        detail = "Lifts a ban by steam ID so that player can rejoin.",
    },
    ["?msg"] = {
        tier = "moderator",
        usage = "?msg [player] [message]",
        detail = "Sends a private message that only that one player sees.",
    },
    ["?tpp"] = {
        tier = "admin",
        usage = "?tpp [player]",
        detail = "Teleports you to another player.",
    },
    ["?bring"] = {
        tier = "admin",
        usage = "?bring [player]",
        detail = "Teleports another player to you.",
    },
    ["?freeze"] = {
        tier = "admin",
        usage = "?freeze [player]",
        detail = "Locks a player in their exact current position until ?unfreeze is run on them.",
    },
    ["?unfreeze"] = {
        tier = "admin",
        usage = "?unfreeze [player]",
        detail = "Releases a player who is currently frozen (?freeze) or held (?hold).",
    },
    ["?hold"] = {
        tier = "admin",
        usage = "?hold [player]",
        detail = "Holds a player in front of you until ?unfreeze is run on them.",
    },
    ["?crash"] = {
        tier = "admin",
        usage = "?crash [player]",
        detail = "Ejects a player from the world entirely by teleporting them to invalid coordinates.",
    },
    ["?revoke"] = {
        tier = "admin",
        usage = "?revoke [player]",
        detail = "Revokes a player's auth and removes every vehicle they own.",
    },
    ["?despawn"] = {
        tier = "admin",
        usage = "?despawn [player | all]",
        detail = "Removes every vehicle one player owns, or every vehicle on the server with a/all.",
    },
    ["?setlimit"] = {
        tier = "admin",
        usage = "?setlimit [1-" .. CONFIG.MAX_LIMIT .. "] | ?setlimit [player] [1-" .. CONFIG.MAX_LIMIT .. "]",
        detail = "Sets the global vehicle limit, or one player's limit if a player is given.",
    },
    ["?nuke"] = {
        tier = "admin",
        usage = "?nuke [v|p] [id]",
        detail = "Triggers a single explosion at a vehicle or player, requiring the Search and Destroy DLC.",
    },
    ["?hypernuke"] = {
        tier = "admin",
        usage = "?hypernuke [v|p] [id]",
        detail =
        "Triggers 125 explosions in a 5x5x5 grid centered on a vehicle or player, requiring the Search and Destroy DLC.",
    },
    ["?meganuke"] = {
        tier = "admin",
        usage = "?meganuke [v|p] [id]",
        detail =
        "Triggers 729 explosions in a 9x9x9 grid centered on a vehicle or player, requiring the Search and Destroy DLC.",
    },
    ["?flares"] = {
        tier = "admin",
        usage = "?flares",
        detail = "Removes loose dropped equipment that this script has tracked being dropped this session.",
    },
    ["?announce"] = {
        tier = "admin",
        usage = "?announce [message]",
        detail = "Broadcasts a message to everyone as a chat line and a toast popup.",
    },
    ["?dbg"] = {
        tier = "admin",
        usage = "?dbg [0-5|off]",
        detail = "Streams live debug logs to your screen only, at the verbosity level you pick.",
    },
    ["?perf"] = {
        tier = "admin",
        usage = "?perf",
        detail = "Shows a one-shot performance snapshot of TPS, queue sizes, and antilag state.",
    },
    ["?workshop"] = {
        tier = "admin",
        usage = "?workshop [on|off] | ?workshop [player] [on|off]",
        detail = "Allows or bans workshop vehicles for everyone, or makes an exception for one player.",
    },
    ["?antilag"] = {
        tier = "admin",
        usage = "?antilag [trigger|10-50]",
        detail = "No argument toggles antilag on/off. trigger forces a cull now. A number sets the TPS threshold.",
    },
}
COMMAND_HELP["?h"] = COMMAND_HELP["?help"]
COMMAND_HELP["?dsp"] = COMMAND_HELP["?despawn"]
COMMAND_HELP["?cleanup"] = COMMAND_HELP["?c"]
COMMAND_HELP["?repair"] = COMMAND_HELP["?r"]
COMMAND_HELP["?flip"] = COMMAND_HELP["?f"]
COMMAND_HELP["?antisteal"] = COMMAND_HELP["?as"]

-- Grouped into one table: the main chunk is at Lua's 200-local cap.
local HELP_ORDER = {}
HELP_ORDER.EVERYONE = { "?help", "?man", "?noworkshop", "?auth", "?ui", "?die", "?heal", "?admins", "?rules", "?tp", "?link", "?unlink" }
HELP_ORDER.AUTHED = {
    "?c", "?r", "?f", "?vtp", "?goto", "?as", "?pvp", "?hide", "?tool",
    "?balance", "?pay", "?requestpay", "?accept", "?decline", "?cargo", "?deliver",
}
HELP_ORDER.MODERATION = { "?warn", "?kill", "?ban", "?unban", "?msg" }
HELP_ORDER.ADMIN = {
    "?tpp", "?bring", "?freeze", "?unfreeze", "?hold", "?crash", "?revoke", "?despawn", "?setlimit",
    "?nuke", "?hypernuke", "?meganuke", "?flares", "?announce", "?dbg", "?perf", "?antilag", "?workshop",
}

local MAN_HELP = {
    ["?help"] = {
        description = "Prints either the full command list (grouped by tier, filtered to what you can " ..
            "actually run) or, with an argument, the one-line usage + short-detail entry for a single command.",
        whenToUse = "Use this for a quick reminder of a command's syntax. When you want the full story, " ..
            "edge cases, and worked examples, reach for ?man instead.",
        variants = "No argument lists every command you have permission to see. With an argument it shows " ..
            "just that one command's short entry, same text as that command's own bad-argument error.",
        examples = { "?help", "?help tpp", "?help ?pay" },
    },
    ["?man"] = {
        description = "The exhaustive reference for a single command: description, when to use it, its " ..
            "different forms, and worked examples, everything ?help's one-liner leaves out.",
        whenToUse = "Use this when ?help's short summary isn't enough to know exactly how a command behaves, " ..
            "or before running something unfamiliar or irreversible (nukes, ?revoke, ?crash, etc).",
        examples = { "?man tpp", "?man ?pay", "?man setlimit" },
    },
    ["?noworkshop"] = {
        description = "One-time first-auth command. Unlocks the workbench for a player who has never had " ..
            "auth revoked before.",
        whenToUse = "Run this the very first time you join and want workbench access. If you were ever " ..
            "warned or revoked in the past, this will refuse, use ?auth instead.",
        variants = "Mutually exclusive with ?auth: ?noworkshop only works if you've NEVER been revoked. " ..
            "Once you've been revoked even once, ?noworkshop permanently refuses and tells you to use ?auth " ..
            "instead; ?auth in turn refuses for a player who has never been revoked and tells them to use " ..
            "?noworkshop instead. Pick whichever one your current state actually calls for.",
        examples = { "?noworkshop" },
    },
    ["?auth"] = {
        description = "Re-auth command for a player who previously had access revoked (via ?revoke or an " ..
            "auto de-auth from ?warn).",
        whenToUse = "Run this to regain workbench access after being warned or revoked. Your vehicles from " ..
            "before the revoke are not restored, they were removed for good when it happened.",
        variants = "Mutually exclusive with ?noworkshop: ?auth only works if you've been revoked at least " ..
            "once. If you've never been revoked, ?auth refuses and tells you to use ?noworkshop instead; " ..
            "?noworkshop in turn refuses once you HAVE been revoked and tells you to use ?auth instead. Pick " ..
            "whichever one your current state actually calls for.",
        examples = { "?auth" },
    },
    ["?ui"] = {
        description = "Toggles your on-screen stats panel showing uptime, TPS, player count, your playtime, " ..
            "vehicle count, money balance, and your current antisteal/PvP/hidden toggle states.",
        whenToUse = "Turn it on when you want a persistent glance at your stats and toggle states without " ..
            "running ?balance/?pvp/?hide/?as separately; turn it off if it's cluttering your screen.",
        examples = { "?ui" },
    },
    ["?die"] = {
        description = "Kills your own character outright.",
        whenToUse = "Stuck somewhere with no way out, or just want a clean respawn.",
        variants = "Only affects you, and works with PvP off too: auto-revive leaves a death you asked for alone " ..
            "until you respawn. To kill someone ELSE, a moderator or admin needs to run ?kill on them.",
        examples = { "?die" },
    },
    ["?heal"] = {
        description = "Fully heals and revives your own character.",
        whenToUse = "Low HP or downed and want back to full without waiting on the auto-heal loop, which only " ..
            "runs if your PvP is off.",
        variants = "With PvP on it's locked while you're dead and for " .. CONFIG.PVP_COMBAT_LOCK_SEC ..
            "s after you last took damage, so it can't be used to win a fight you're losing.",
        examples = { "?heal" },
    },
    ["?link"] = {
        description = "Links your Steam account to your Discord account: shows a 6-digit code to enter " ..
            "with /link code: in the Discord server, valid for 5 minutes and only once.",
        whenToUse = "Once, to get verified and have bans, mutes and ranks follow you between Discord, " ..
            "this server and Minecraft.",
        variants = "Only works while the server is connected to PolarManager. ?unlink undoes it.",
        examples = { "?link" },
    },
    ["?unlink"] = {
        description = "Removes the link between your Steam account and Discord.",
        whenToUse = "When you no longer want the accounts connected. Moderation history stays.",
        examples = { "?unlink" },
    },
    ["?admins"] = {
        description = "Lists every admin currently online along with their rank (OWNER/ADMIN/MODERATOR).",
        whenToUse = "Use this to find out who's online and able to help, or to get a name or number for someone " ..
            "you need to contact.",
        examples = { "?admins" },
    },
    ["?rules"] = {
        description = "Prints the server rules, one line per rule.",
        whenToUse = "Read this before you build or interact with anyone, especially right after joining, " ..
            "the auth screen points you at it.",
        examples = { "?rules" },
    },
    ["?tp"] = {
        description = "Teleports you to one of the 16 named map locations, and best-effort re-seats you in " ..
            "your vehicle on arrival if you own one.",
        whenToUse = "Use this to quickly travel to a named location on the map, a base, an airport, a " ..
            "delivery zone, etc, instead of flying or driving there yourself.",
        variants = "With no argument, prints the full numbered list of the 16 locations instead of " ..
            "teleporting. Not the same as ?tpp, which is admin-only and teleports you to a PLAYER instead of " ..
            "a fixed location." ..
            " With PvP on, locked for " .. CONFIG.PVP_COMBAT_LOCK_SEC .. "s after you take damage, and while dead.",
        examples = { "?tp", "?tp 3" },
    },
    ["?c"] = {
        description = "Removes your longest-standing vehicle, or a specific one by vehicle number, or all of " ..
            "them at once.",
        whenToUse = "Use this to clear out the vehicle you've had out longest, without hunting for its group " ..
            "id, or to wipe your whole fleet and start fresh.",
        variants = "With no argument, removes only your OLDEST vehicle, the same one the vehicle limit would " ..
            "take. With a vehicle number, removes just that " ..
            "one. With \"a\" or \"all\", removes every vehicle you own at once. Alias: ?cleanup (identical " ..
            "behavior, just the long-form name).",
        examples = { "?c", "?c 12", "?c all", "?cleanup" },
    },
    ["?r"] = {
        description = "Repairs one of your vehicles by vehicle number (or all of them with no id given), and also " ..
            "refills fuel/tanks for free as part of the repair.",
        whenToUse = "Use this after a crash or combat damage to get a vehicle flyable/drivable again.",
        variants = "With a vehicle number, repairs just that one vehicle. With no argument, repairs ALL of your " ..
            "vehicles at once. Alias: ?repair (identical behavior, just the long-form name)." ..
            " With PvP on, locked for " .. CONFIG.PVP_COMBAT_LOCK_SEC .. "s after you or your vehicles take damage.",
        examples = { "?r", "?r 12", "?repair" },
    },
    ["?f"] = {
        description = "Flips one of your vehicles right-side-up by vehicle number, or all of them with no id given.",
        whenToUse = "Use this when a vehicle has rolled or landed upside down but isn't actually damaged, so " ..
            "you don't need a full ?r repair.",
        variants = "With a vehicle number, flips just that one vehicle. With no argument, flips ALL of your " ..
            "vehicles at once. Does NOT repair damage, pair it with ?r if the vehicle is also broken. " ..
            "Alias: ?flip (identical behavior, just the long-form name).",
        examples = { "?f", "?f 12", "?flip" },
    },
    ["?vtp"] = {
        description = "Teleports one of your vehicles to your current location.",
        whenToUse = "Use this to bring a vehicle you left somewhere back to you, instead of walking or " ..
            "flying back to fetch it.",
        variants = "The vehicle number is REQUIRED if you own more than one vehicle; it's optional (and inferred) " ..
            "if you only own exactly one." ..
            " With PvP on, locked for " .. CONFIG.PVP_COMBAT_LOCK_SEC .. "s after you or your vehicles take damage.",
        examples = { "?vtp", "?vtp 12" },
    },
    ["?goto"] = {
        description = "Teleports you into a seat on one of your vehicles. Prefers the main seat (a seat " ..
            "named pilot, driver, captain, helm, main or cockpit), otherwise the first free seat.",
        whenToUse = "Use this to get back into a vehicle you left somewhere, the mirror image of ?vtp: " ..
            "the vehicle stays put and you go to it.",
        variants = "The vehicle number is REQUIRED if you own more than one vehicle; it's optional (and inferred) " ..
            "if you only own exactly one. If the vehicle isn't loaded yet you're first teleported next to " ..
            "it and seated once it has loaded in." ..
            " With PvP on, locked for " .. CONFIG.PVP_COMBAT_LOCK_SEC .. "s after you take damage, and while dead.",
        examples = { "?goto", "?goto 12" },
    },
    ["?as"] = {
        description = "Toggles antisteal on ALL your vehicles at once, blocking other players from editing " ..
            "or deleting them.",
        whenToUse = "Turn this on when you want to protect your vehicles from griefing or accidental edits " ..
            "by others; turn it off if you want to let someone else work on them.",
        variants = "Saved between sessions, like ?pvp. Applies to every vehicle you own simultaneously, there's no per-vehicle toggle. Alias: " ..
            "?antisteal (identical behavior, just the long-form name).",
        examples = { "?as", "?antisteal" },
    },
    ["?pvp"] = {
        description = "Toggles whether your vehicles can take damage and whether you personally can be hurt.",
        whenToUse = "Turn this on if you want to fight or be shot at; leave it off for a purely peaceful, " ..
            "no-damage session.",
        variants = "Saved between sessions, it survives a reload or reconnect, unlike ?hide. Turning PvP OFF " ..
            "is locked while you're dead and for " .. CONFIG.PVP_COMBAT_LOCK_SEC .. "s after you last took " ..
            "damage; turning it on is always allowed.",
        examples = { "?pvp" },
    },
    ["?hide"] = {
        description = "Toggles hiding you and your vehicles from the map for everyone except you.",
        whenToUse = "Use this if you want to operate without other players seeing your position or vehicles " ..
            "on the map.",
        variants = "Session-only, NOT saved, so it always resets back to visible when you rejoin. Unlike " ..
            "?pvp, this does not persist.",
        examples = { "?hide" },
    },
    ["?tool"] = {
        description = "Buys and gives you one piece of equipment: outfits, weapons/ammo, or general items.",
        whenToUse = "Use this to gear up without needing to find and interact with a physical vendor.",
        variants = "With no argument, lists every available id/name and its price instead of buying anything. " ..
            "Name lookup is case-insensitive and forgiving of underscore-vs-space (\"fire_extinguisher\", " ..
            "\"Fire_Extinguisher\", and \"fire extinguisher\" all resolve the same). Outfits cost $" ..
            CONFIG.TOOL_PRICE_OUTFIT .. ", weapons $" .. CONFIG.TOOL_PRICE_WEAPON .. ", ammo $" ..
            CONFIG.TOOL_PRICE_AMMO .. ", everything else $" .. CONFIG.TOOL_PRICE_ITEM ..
            ". You're only charged if the item is confirmed to have actually been given, a failed attempt " ..
            "(e.g. every slot full) never costs anything.",
        examples = { "?tool", "?tool fire_extinguisher", "?tool 4" },
    },
    ["?balance"] = {
        description = "Shows your current money balance.",
        whenToUse = "Use this for a quick check of your funds before an expensive command like ?tool. " ..
            "The same number is also shown on the ?ui stats panel if it's open.",
        examples = { "?balance" },
    },
    ["?pay"] = {
        description = "Pays another player money directly and immediately, no confirmation needed from " ..
            "them.",
        whenToUse = "Use this to send money to another player right away. If you instead want to ASK someone " ..
            "to pay YOU (with them able to accept/decline), use ?requestpay.",
        variants = "For a normal player, ?pay deducts the amount from your own balance and adds it to the " ..
            "target's, failing with no charge if you can't afford it. For an admin, ?pay behaves differently: " ..
            "it injects money into the target's balance instead of deducting from the admin's own (this " ..
            "replaced the old separate ?givemoney command), and a negative amount deducts from the target " ..
            "instead of adding.",
        examples = { "?pay Sam 100", "?pay 3 50" },
    },
    ["?requestpay"] = {
        description = "Asks another player to pay YOU a given amount.",
        whenToUse = "Use this when you want someone else to send you money but want them to explicitly " ..
            "confirm it rather than having it taken automatically, the reverse of ?pay.",
        variants = "If the target can currently afford the amount, they get notified and must run ?accept " ..
            "or ?decline themselves, nothing is taken automatically. If they CAN'T currently afford it, the " ..
            "request is never even sent, you're told immediately that it failed and why. An unanswered " ..
            "request expires after " .. math.floor(CONFIG.PAYREQUEST_TTL_SEC / 60) .. " minutes.",
        examples = { "?requestpay Sam 100" },
    },
    ["?accept"] = {
        description = "Pays whatever pending ?requestpay request is currently aimed at you.",
        whenToUse = "Use this once someone has sent you a ?requestpay and you're willing to pay it.",
        variants = "Fails with no charge if you don't have enough money, or if there's no pending request at " ..
            "all. To refuse instead, use ?decline.",
        examples = { "?accept" },
    },
    ["?decline"] = {
        description = "Refuses whatever pending ?requestpay request is currently aimed at you.",
        whenToUse = "Use this to turn down a payment request without paying it. The requester is notified " ..
            "that you declined.",
        examples = { "?decline" },
    },
    ["?cargo"] = {
        description = "Starts a cargo job of ISO containers (short 4.75 m, standard 7.25 m like the game's Container Preset, extended 10.75 m, extended high cube) from " ..
            "the cargo place you're at: every named place on Sawyer and Arid/Meier and every ?tp place. Your map " ..
            "shows each container (the marker follows it), the destination circle and the route.",
        whenToUse = "base: containers on the place's platform, carry them any way you like. truck: already locked " ..
            "onto SIBTaT trailers in a truck lane; doubles and triples come coupled, back a SIBTaT tractor under " ..
            "the front one and drive (same island only). ship: locked onto a barge at the quay, tow it. train: on " ..
            "coupled flatcars on the track (same island). plane: light air-freight boxes, airfield to airfield. " ..
            "route ship|plane: truck to a port or airfield, ship or plane to another island, truck to the end; the " ..
            "next carrier waits at each stop.",
        variants = "Order doesn't matter: ?cargo double truck extended standard, ?cargo triple ship, ?cargo train ext ext double. " ..
            "Sizes you leave out are picked at random. Pay per container is $" .. CONFIG.CARGO_PAYOUT_BASE ..
            " plus $" .. CONFIG.CARGO_PAYOUT_PER_KM .. " per km, times its size (short x1, standard x1.6, extended x2.2, high cube x2.5) and the " ..
            "mode (plane x1.3, ship x1.15, train x0.9, route x1.3), capped at $" .. CONFIG.CARGO_PAYOUT_CAP ..
            " ($" .. (CONFIG.CARGO_PAYOUT_CAP * 2) .. " on a route), paid the moment it's inside the circle. " ..
            "Nothing spawns where something's in the way. Up to " .. CONFIG.CARGO_MAX_PER_PLAYER ..
            " containers per job; teleported ones don't pay. ?cargo status, ?cargo cancel, ?cargo places.",
        examples = { "?cargo", "?cargo double truck extended standard", "?cargo triple truck extended standard short",
            "?cargo ship extended", "?cargo route plane standard", "?cargo places" },
    },
    ["?deliver"] = {
        description = "Checks your cargo job right now: pays for every container inside the destination circle, " ..
            "otherwise tells you how far away the closest one still is.",
        whenToUse = "Delivery is automatic, so you rarely need this; it's there to check the distance or skip " ..
            "the second or two before the automatic check.",
        variants = "A container must be within " .. CONFIG.CARGO_DELIVERY_RADIUS ..
            " m of the destination. Teleported cargo doesn't count.",
        examples = { "?deliver" },
    },
    ["?warn"] = {
        description = "Warns a player: notifies them with the reason, de-auths them, and removes all their " ..
            "vehicles.",
        whenToUse = "Use this as the standard moderation escalation step for rule-breaking that doesn't " ..
            "warrant an immediate kick or ban.",
        variants = CONFIG.WARNS_BEFORE_KICK .. " warnings auto-kicks the player (and resets their warning " ..
            "count back to zero), and " .. CONFIG.KICKS_BEFORE_BAN ..
            " auto-kicks auto-bans them instead of kicking. Everything after the name is the reason.",
        examples = { "?warn Sam griefing", "?warn 3 spam" },
    },
    ["?kill"] = {
        description = "Kills another player's character outright.",
        whenToUse = "Enforcing a rule in the moment (combat where PvP was off, ignoring a warning to stop) " ..
            "without the lasting consequences ?warn carries (de-auth, vehicle remove).",
        variants = "Moderator-tier, same as ?warn. Sticks even if the target has PvP off (auto-revive skips it " ..
            "until they respawn or someone runs ?heal). Can't target staff of your rank or higher. To kill " ..
            "YOURSELF instead, use ?die.",
        examples = { "?kill Sam", "?kill 3" },
    },
    ["?ban"] = {
        description = "Bans a player permanently and removes everything they own.",
        whenToUse = "For offences serious enough to skip the ?warn escalation ladder entirely.",
        variants = "Accepts a player name or number for someone currently connected, or a raw 17-digit steam ID " ..
            "for someone who has already left. Everything after the target is the reason. The ban is saved " ..
            "with the world and, with the relay on, on the relay too, so it also survives a world reset. " ..
            "A banned player is kicked the moment they join; ?unban reverses it completely.",
        examples = { "?ban Sam griefing", "?ban 76561198305443102 evasion" },
    },
    ["?unban"] = {
        description = "Clears a player from the PolarScript banlist so it stops blocking them at join.",
        whenToUse = "Reversing a ban after an appeal, or undoing one issued by mistake.",
        variants = "Takes the 17-digit steam ID only, since a banned player is not connected and so has no " ..
            "player number or resolvable name. Find the ID in the relay's moderation log or the Discord ban notice. " ..
            "Bans are enforced by PolarScript itself (kick at join), so this lifts them completely.",
        examples = { "?unban 76561198305443102" },
    },
    ["?msg"] = {
        description = "Sends a private message that ONLY the targeted player sees.",
        whenToUse = "Use this to talk to one player without broadcasting to the whole server, e.g. warning " ..
            "them privately or coordinating a moderation action.",
        variants = "Not a broadcast filtered client-side, other players never receive it at all. Logged at " ..
            "debug level 3, so only admins actively streaming ?dbg 3 or higher can see it happened.",
        examples = { "?msg Sam stop that", "?msg 3 come here" },
    },
    ["?tpp"] = {
        description = "Teleports YOU to another player.",
        whenToUse = "Use this to quickly reach a player, to help them, spectate, or investigate something.",
        variants = "Not the same as ?tp, which teleports you to a fixed map location instead of a player. " ..
            "To bring the player TO you instead, use ?bring.",
        examples = { "?tpp Sam", "?tpp 3" },
    },
    ["?bring"] = {
        description = "Teleports another player TO you.",
        whenToUse = "Use this when you want a player brought to your location instead of traveling to them " ..
            "yourself, the reverse of ?tpp.",
        examples = { "?bring Sam", "?bring 3" },
    },
    ["?freeze"] = {
        description = "Locks a player in their exact current position, unable to move.",
        whenToUse = "Use this to hold a player in place, e.g. during an investigation or to stop them " ..
            "fleeing, without ejecting them from the world.",
        variants = "Release a frozen player with ?unfreeze, the same command used to release someone held " ..
            "with ?hold.",
        examples = { "?freeze Sam", "?freeze 3" },
    },
    ["?unfreeze"] = {
        description = "Releases a player who is currently frozen (?freeze) or held (?hold).",
        whenToUse = "Use this once you're done holding a player with ?freeze or ?hold.",
        examples = { "?unfreeze Sam", "?unfreeze 3" },
    },
    ["?hold"] = {
        description = "Holds a player in front of you, following your position and facing.",
        whenToUse = "Use this to keep a player right next to you, e.g. to escort or observe them without " ..
            "letting them wander off.",
        variants = "Release a held player with ?unfreeze, the same command used to release someone frozen " ..
            "with ?freeze.",
        examples = { "?hold Sam", "?hold 3" },
    },
    ["?crash"] = {
        description = "Teleports a player to NaN coordinates, ejecting them from the world entirely.",
        whenToUse = "A blunt, drastic tool, there's no confirmation step, so only reach for this when you " ..
            "genuinely need a player forcibly removed from the world right now.",
        variants = "Use with care, unlike other teleport commands there is no safe fallback behavior if " ..
            "used by mistake.",
        examples = { "?crash Sam", "?crash 3" },
    },
    ["?revoke"] = {
        description = "Revokes a player's auth and removes every vehicle they own.",
        whenToUse = "Use this as a stronger moderation action than ?warn when a player shouldn't keep " ..
            "workbench access, or as a manual reset of someone's fleet and permissions.",
        variants = "The player can run ?auth again afterward to re-unlock the workbench, but their vehicles " ..
            "are gone for good, ?revoke does not come back automatically the way a timed punishment would.",
        examples = { "?revoke Sam", "?revoke 3" },
    },
    ["?despawn"] = {
        description = "Removes every vehicle a player owns, or every vehicle on the entire server, without " ..
            "revoking anyone's auth or affecting their permissions.",
        whenToUse = "Use the targeted form when you just want someone's vehicles gone (lag, clutter, a build " ..
            "that broke rules) without treating it as a moderation strike, unlike ?revoke this doesn't touch " ..
            "their access. Use a/all to clear the whole server at once.",
        variants = "With \"a\" or \"all\", wipes EVERY player-spawned vehicle server-wide via " ..
            "server.cleanVehicles, including any this script never tracked (orphans left by a crash, a script " ..
            "reload, or another addon), and resets all vehicle tracking state to match. Alias: ?dsp (identical " ..
            "behavior, just the short-form name).",
        examples = { "?despawn Sam", "?despawn 3", "?despawn all", "?dsp Sam" },
    },
    ["?setlimit"] = {
        description = "Sets the maximum number of vehicles a player (or everyone) is allowed to own at once.",
        whenToUse = "Use the global form to tune the server-wide vehicle cap, or the per-player form to give " ..
            "one specific player a different limit (e.g. a trusted builder who needs more).",
        variants = "One argument (?setlimit <n>) sets the GLOBAL vehicle limit for everyone. Two arguments " ..
            "(?setlimit <player number|name> <n>) sets that ONE player's limit instead, overriding the global limit " ..
            "just for them. Capped at " .. CONFIG.MAX_LIMIT .. " either way.",
        examples = { "?setlimit 5", "?setlimit Sam 10" },
    },
    ["?nuke"] = {
        description = "A single explosion at a vehicle vehicle number or a player's location.",
        whenToUse = "Use this for a single, targeted destructive hit, e.g. testing damage, clearing a " ..
            "specific vehicle, or a punitive strike on a player's position.",
        variants = "Target a vehicle with ?nuke v <vehicle #>, or a player with ?nuke p <player>. Requires " ..
            "the Search and Destroy DLC to be enabled on this server. For bigger effects, see ?hypernuke (125 " ..
            "explosions) and ?meganuke (729 explosions).",
        examples = { "?nuke v 12", "?nuke p 3" },
    },
    ["?hypernuke"] = {
        description = "125 explosions in a 5x5x5 grid centered on a vehicle vehicle number or a player's location.",
        whenToUse = "Use this when a single ?nuke isn't enough destructive coverage but you don't need the " ..
            "full scale of ?meganuke.",
        variants = "Target a vehicle with ?hypernuke v <vehicle #>, or a player with ?hypernuke p <player>. " ..
            "Requires the Search and Destroy DLC.",
        examples = { "?hypernuke v 12", "?hypernuke p 3" },
    },
    ["?meganuke"] = {
        description = "729 explosions in a 9x9x9 grid centered on a vehicle vehicle number or a player's location.",
        whenToUse = "Use this for maximum-scale destruction, the biggest of the three nuke tiers " ..
            "(?nuke, ?hypernuke, ?meganuke).",
        variants = "Target a vehicle with ?meganuke v <vehicle #>, or a player with ?meganuke p <player>. " ..
            "Requires the Search and Destroy DLC.",
        examples = { "?meganuke v 12", "?meganuke p 3" },
    },
    ["?flares"] = {
        description = "Removes loose equipment (flares, coal, dropped weapons, anything not on a vehicle or " ..
            "held by a character) that this script has personally tracked being dropped this session.",
        whenToUse = "Use this to manually clean up clutter left on the ground when the game's own auto-" ..
            "remove didn't catch it.",
        variants = "Dropped items already auto-remove on their own, this is a manual retry for anything " ..
            "that failed to. There's no API to scan the whole map for objects, so this can never reach items " ..
            "that were on the ground before the script last loaded.",
        examples = { "?flares" },
    },
    ["?announce"] = {
        description = "Broadcasts a message to everyone as both a plain chat line and a green toast popup.",
        whenToUse = "Use this for server-wide announcements, event start, restart warning, rule reminder, " ..
            "that everyone should see prominently.",
        variants = "Everything after ?announce is the message, any length up to " .. CONFIG.HTTP_MAX_MSG_LEN .. " characters.",
        examples = { "?announce Restarting in 5 minutes" },
    },
    ["?dbg"] = {
        description = "Streams live debug logs to YOUR screen only, at the verbosity level you pick.",
        whenToUse = "Use this to watch what the script is doing in real time, diagnosing a problem, " ..
            "monitoring moderation activity, or checking performance-sensitive events as they happen.",
        variants = "Cumulative: level N shows everything from level 1 up to N. 1 = crash risk/conflicts " ..
            "only, 2 = + moderation/structural events, 3 = + every admin command run plus join/leave, 4 = + " ..
            "per-vehicle detail, 5 = + everything else (apply-queue writes, HTTP calls, heal actions, nuke " ..
            "blasts, marker placements, a full state heartbeat once/sec). ?dbg off or ?dbg 0 turns it off.",
        examples = { "?dbg 3", "?dbg 5", "?dbg off" },
    },
    ["?perf"] = {
        description = "A one-shot performance snapshot: current/average TPS, how much of the time PolarScript " ..
            "itself is using, whether the last second was a hitch, queue sizes, and antilag's current state " ..
            "(slow-window count, a cull being judged, or a pause after culls that didn't help).",
        whenToUse = "Use this for a quick health check of the server without leaving a live stream running, " ..
            "unlike ?dbg, this is a single reply, not continuous.",
        examples = { "?perf" },
    },
    ["?workshop"] = {
        description = "Turns workshop vehicles (and vehicles built by someone else) on or off for the whole " ..
            "server, or lets one specific player use them while they stay banned for everyone else.",
        whenToUse = "Events, trusted builders, or a player who wants to show off a friend's build.",
        variants = "No argument shows the current setting and who has an exception. on/off sets it for " ..
            "everyone. With a player (name, number, or a 17-digit Steam ID for someone offline) it sets an " ..
            "exception just for them; on/off after the name sets it, leaving it out flips it. Saved with " ..
            "the world. Vehicles already out stay out when you turn it off; it applies to the next spawn.",
        examples = { "?workshop", "?workshop on", "?workshop off", "?workshop Sam on", "?workshop Sam" },
    },
    ["?antilag"] = {
        description = "Turns the whole antilag system on/off, forces a cull now, or sets its TPS threshold.",
        whenToUse = "No argument to disable antilag entirely (or re-enable it), trigger to force a cull the " ..
            "moment you suspect lag, or a number to retune how sensitive the normal tier is.",
        variants = "No argument: toggles CONFIG.ANTILAG_ENABLED. trigger: starts the countdown on the heaviest " ..
            "simulating vehicle right now. A number: sets the normal-tier TPS threshold (clamped 10-50). " ..
            "How it decides on its own: one long frame (autosave, a join) is a hitch and never culls anything; " ..
            "only " .. CONFIG.ANTILAG_CONFIRM_WINDOWS .. " slow seconds in a row do. Only vehicles that are " ..
            "actually simulating can be picked. After each cull it measures whether TPS improved, and if it " ..
            "didn't, it concludes vehicles aren't the cause and pauses instead of removing the next one. If " ..
            "PolarScript itself is using the time, nothing is culled. Critical tier (10 TPS for 5s) removes one " ..
            "vehicle at a time, worst first, and stops as soon as TPS recovers.",
        examples = { "?antilag", "?antilag trigger", "?antilag 25" },
    },
}
MAN_HELP["?h"] = MAN_HELP["?help"]
MAN_HELP["?dsp"] = MAN_HELP["?despawn"]
MAN_HELP["?cleanup"] = MAN_HELP["?c"]
MAN_HELP["?repair"] = MAN_HELP["?r"]
MAN_HELP["?flip"] = MAN_HELP["?f"]
MAN_HELP["?antisteal"] = MAN_HELP["?as"]

-- Checks whether a player's rank meets a command's required tier (everyone/authed/moderator/admin).
-- Same rules the dispatcher enforces (canAdmin/canModerate), so help never hides a command an owner
-- can run or shows one a player can't.
local function canSeeCommand(p, tier)
    if tier == "everyone" then return true end
    if tier == "authed" then return p ~= nil and (p.authed == true or canAdmin(p)) end
    if tier == "moderator" then return canModerate(p) end
    if tier == "admin" then return canAdmin(p) end
    return false
end

-- Prints one command's usage + short detail, respecting tier visibility and the missing-"?" convenience.
local function showCommandHelp(peer_id, cmd)
    cmd = tostring(cmd):lower()
    if cmd:sub(1, 1) ~= "?" then cmd = "?" .. cmd end
    local info = COMMAND_HELP[cmd]
    if not info or not canSeeCommand(getP(peer_id), info.tier) then
        say(peer_id, "There's no help for \"" .. cmd .. "\". Type ?help to see every command you can use.")
        return
    end
    announceTo("[Help]", cmd .. " | Usage: " .. info.usage .. ", " .. info.detail, peer_id)
end

-- Renders the full manpage-style entry (description, when-to-use, variants, examples) for a command.
local function showManPage(peer_id, cmd)
    cmd = tostring(cmd):lower()
    if cmd:sub(1, 1) ~= "?" then cmd = "?" .. cmd end
    local info = COMMAND_HELP[cmd]
    local man = MAN_HELP[cmd]
    if not info or not man or not canSeeCommand(getP(peer_id), info.tier) then
        say(peer_id, "There's no manual for \"" .. cmd .. "\". Type ?help to see every command you can use.")
        return
    end
    local lines = {
        cmd .. " | Usage: " .. info.usage .. " | tier: " .. info.tier,
        "",
        "DESCRIPTION",
        "  " .. man.description,
        "",
        "WHEN TO USE",
        "  " .. man.whenToUse,
    }
    if man.variants then
        lines[#lines + 1] = ""
        lines[#lines + 1] = "VARIANTS"
        lines[#lines + 1] = "  " .. man.variants
    end
    lines[#lines + 1] = ""
    lines[#lines + 1] = "EXAMPLES"
    for _, ex in ipairs(man.examples) do
        lines[#lines + 1] = "  " .. ex
    end
    announceTo("[Man]", table.concat(lines, "\n"), peer_id)
end

-- Prints the full command list, grouped by tier and filtered to what the caller can actually run.
local function sendHelp(peer_id)
    local p         = getP(peer_id)
    local authed    = p and (p.authed or canAdmin(p))
    local admin     = canAdmin(p)
    local moderator = canModerate(p)
    local lines     = { "Commands (run \"?help <command>\" for full detail on any of these):" }
    for _, cmd in ipairs(HELP_ORDER.EVERYONE) do
        lines[#lines + 1] = cmd .. " | " .. COMMAND_HELP[cmd].usage
    end
    if authed then
        for _, cmd in ipairs(HELP_ORDER.AUTHED) do
            lines[#lines + 1] = cmd .. " | " .. COMMAND_HELP[cmd].usage
        end
    else
        lines[#lines + 1] = (p and p.revoked)
            and "(type ?auth to unlock the rest of the commands)"
            or "(type ?noworkshop to unlock the rest of the commands)"
    end
    if admin or moderator then
        lines[#lines + 1] = ""
        lines[#lines + 1] = "Moderation:"
        for _, cmd in ipairs(HELP_ORDER.MODERATION) do
            lines[#lines + 1] = cmd .. " | " .. COMMAND_HELP[cmd].usage
        end
    end
    if admin then
        lines[#lines + 1] = ""
        lines[#lines + 1] = "Admin:"
        for _, cmd in ipairs(HELP_ORDER.ADMIN) do
            lines[#lines + 1] = cmd .. " | " .. COMMAND_HELP[cmd].usage
        end
    end
    if CONFIG.CMD_CHAIN_ENABLED then
        local sep = CONFIG.CMD_CHAIN_SEPARATOR
        lines[#lines + 1] = ""
        lines[#lines + 1] = "Chain up to " .. (CONFIG.CMD_CHAIN_MAX or 6) .. " commands with " .. sep ..
            " to run them in order, e.g. \"?c " .. sep .. " ?tp 4\"."
    end
    announceTo("[Help]", table.concat(lines, "\n"), peer_id)
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- COMMAND SETS (for permission + unknown-command detection)
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

local ADMIN_CMDS = {
    ["?tpp"] = true,
    ["?bring"] = true,
    ["?freeze"] = true,
    ["?unfreeze"] = true,
    ["?hold"] = true,
    ["?crash"] = true,
    ["?revoke"] = true,
    ["?dsp"] = true,
    ["?despawn"] = true,
    ["?setlimit"] = true,
    ["?nuke"] = true,
    ["?hypernuke"] = true,
    ["?meganuke"] = true,
    ["?flares"] = true,
    ["?announce"] = true,
    ["?dbg"] = true,
    ["?perf"] = true,
    ["?antilag"] = true,
    ["?workshop"] = true,
}
local KNOWN_CMDS = {
    ["?help"] = true,
    ["?h"] = true,
    ["?man"] = true,
    ["?noworkshop"] = true,
    ["?auth"] = true,
    ["?ui"] = true,
    ["?die"] = true,
    ["?heal"] = true,
    ["?c"] = true,
    ["?cleanup"] = true,
    ["?r"] = true,
    ["?repair"] = true,
    ["?f"] = true,
    ["?flip"] = true,
    ["?vtp"] = true,
    ["?goto"] = true,
    ["?as"] = true,
    ["?antisteal"] = true,
    ["?pvp"] = true,
    ["?hide"] = true,
    ["?tpp"] = true,
    ["?bring"] = true,
    ["?freeze"] = true,
    ["?unfreeze"] = true,
    ["?hold"] = true,
    ["?crash"] = true,
    ["?revoke"] = true,
    ["?dsp"] = true,
    ["?despawn"] = true,
    ["?setlimit"] = true,
    ["?nuke"] = true,
    ["?hypernuke"] = true,
    ["?meganuke"] = true,
    ["?tool"] = true,
    ["?flares"] = true,
    ["?announce"] = true,
    ["?dbg"] = true,
    ["?perf"] = true,
    ["?antilag"] = true,
    ["?workshop"] = true,
    ["?warn"] = true,
    ["?kill"] = true,
    ["?ban"] = true,
    ["?unban"] = true,
    ["?admins"] = true,
    ["?link"] = true,
    ["?unlink"] = true,
    ["?rules"] = true,
    ["?tp"] = true,
    ["?msg"] = true,
    ["?balance"] = true,
    ["?pay"] = true,
    ["?requestpay"] = true,
    ["?accept"] = true,
    ["?decline"] = true,
    ["?cargo"] = true,
    ["?deliver"] = true,
}

local QWERTY_NEIGHBOURS = {
    q = "was",
    w = "qeasd",
    e = "wrsdf",
    r = "etdfg",
    t = "ryfgh",
    y = "tughj",
    u = "yihjk",
    i = "uojkl",
    o = "ipkl",
    p = "ol",
    a = "qwszx",
    s = "qweadzxc",
    d = "wersfxcv",
    f = "ertdgcvb",
    g = "rtyfhvbn",
    h = "tyugjbnm",
    j = "yuihknm",
    k = "uiojlm",
    l = "iopk",
    z = "asx",
    x = "asdzc",
    c = "sdfxv",
    v = "dfgcb",
    b = "fghvn",
    n = "ghjbm",
    m = "hjkn",
}

-- Cost of typing one character where another was meant. Keys that sit next to each other
-- on a QWERTY keyboard count as half a mistake, since that is a slip of the finger rather
-- than a different word.
local function substitutionCost(from, to)
    if from == to then return 0 end
    local near = QWERTY_NEIGHBOURS[from]
    if near and near:find(to, 1, true) then return 0.5 end
    return 1
end

-- Keyboard-aware edit distance. Adjacent-key slips and swapped neighbouring characters
-- score cheaply, so real typos stay close to the command they were aiming at.
local function editDistance(a, b)
    local la, lb = #a, #b
    local d = {}
    for i = 0, la do d[i] = { [0] = i } end
    for j = 0, lb do d[0][j] = j end
    for i = 1, la do
        for j = 1, lb do
            local best = math.min(
                d[i - 1][j] + 1,
                d[i][j - 1] + 1,
                d[i - 1][j - 1] + substitutionCost(a:sub(i, i), b:sub(j, j)))
            if i > 1 and j > 1 and a:sub(i, i) == b:sub(j - 1, j - 1) and a:sub(i - 1, i - 1) == b:sub(j, j) then
                best = math.min(best, d[i - 2][j - 2] + 0.5)
            end
            d[i][j] = best
        end
    end
    return d[la][lb]
end

-- True when a player's rank is high enough to run commands of the given help tier.
local tierAllowed = canSeeCommand

-- How many leading characters two strings share.
local function commonPrefixLen(a, b)
    local shortest = math.min(#a, #b)
    for i = 1, shortest do
        if a:sub(i, i) ~= b:sub(i, i) then return i - 1 end
    end
    return shortest
end

-- Scores a candidate command against what was typed, as the fraction of characters already
-- correct: 1 means identical, 0 means nothing salvageable. An adjacent-key slip or a swap of
-- neighbouring letters counts as only half a wrong character. Returns that fraction plus a
-- ranking score that also rewards a shared opening, since typos rarely hit the first letters.
local function matchScore(input, cmd)
    local longest = math.max(#input, #cmd)
    if longest == 0 then return 0, 0 end
    local correct = 1 - (editDistance(input, cmd) / longest)
    local ranking = correct + (commonPrefixLen(input, cmd) / longest) * CONFIG.CMD_SUGGEST_PREFIX_WEIGHT
    return correct, ranking
end

-- Short forms that exist only as an alias of a long-form command with identical behavior. Excluded
-- from suggestions entirely so a typo always points at the full name (?cleanup, not ?c), never the
-- abbreviation, regardless of which one is textually closer to what was typed.
local SUGGEST_EXCLUDE = {
    ["?h"] = true, ["?c"] = true, ["?r"] = true, ["?f"] = true, ["?as"] = true, ["?dsp"] = true,
}

-- Picks the best-matching known command, skipping any the player is not allowed to see so a
-- typo can never reveal that a higher-rank command exists. Returns nil when nothing clears
-- the minimum-correctness bar, rather than guessing wildly.
local function suggestCommand(input, p)
    local best, bestRank
    for cmd in pairs(KNOWN_CMDS) do
        local help = COMMAND_HELP[cmd]
        if help and not SUGGEST_EXCLUDE[cmd] and tierAllowed(p, help.tier) then
            local correct, ranking = matchScore(input, cmd)
            if correct >= CONFIG.CMD_SUGGEST_MIN_CORRECT
                and (not bestRank or ranking > bestRank or (ranking == bestRank and cmd < best)) then
                best, bestRank = cmd, ranking
            end
        end
    end
    return best
end

-- Tells a player their command does not exist, pointing at the nearest match if one is close
-- enough to be worth guessing.
local function sayUnknownCommand(peer_id, command, p)
    local guess = suggestCommand(command, p)
    if guess then
        notify(peer_id, "Unknown Command",
            command .. " isn't a command, did you mean " .. guess .. "?", "YELLOW")
    else
        notify(peer_id, "Unknown Command",
            command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
    end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- CALLBACKS
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

-- A dedicated server lists itself as a player: peer 0, steam_id 0, named "Server". It has no
-- character and is nobody, so it never gets a player record (it used to get a wallet, playtime,
-- a relay sync and one of the MAX_NON_ADMIN slots).
local function isHostPeer(steam_id)
    return tostring(steam_id) == "0"
end

-- Builds a fresh in-memory player state record with all default toggles and saved PvP preference applied.
local function makePlayerRecord(steam_id, name, is_admin, authed)
    local savedPvp = g_savedata.pvp[steam_id]
    if savedPvp == nil then savedPvp = CONFIG.DEFAULT_PVP end
    return {
        steam_id    = steam_id,
        name        = name,
        is_admin    = (is_admin == true),
        authed      = (authed == true),
        revoked     = g_savedata.revoked[steam_id] == true,
        ui          = CONFIG.DEFAULT_UI_ON,
        pvp         = savedPvp,
        antisteal   = (g_savedata.antisteal[steam_id] == nil) and CONFIG.DEFAULT_ANTISTEAL
            or g_savedata.antisteal[steam_id],
        limit       = tonumber(g_savedata.limits[steam_id]),
        speed       = 0,
        alt         = 0,
        last_pos    = nil,
        dbgLevel    = 0,
        hidden      = false,
        lastCargoMs = nil,
        payRequest  = nil,
        rootBypass  = false,
    }
end

-- Mission-start callback: resets all timers/counters, cleans stray vehicles, and rebuilds state for already-connected players.
local function onCreate_impl(is_world_create)
    initSavedata()
    HTTP.event("server_start", nil, nil, "PolarScript " .. CONFIG.SCRIPT_VERSION .. " loaded")
    TIMER.startMs = server.getTimeMillisec()
    TIMER.tpsLastMs = TIMER.startMs

    if type(math.randomseed) == "function" then
        math.randomseed(TIMER.startMs)
    end

    TIMER.tickCount = 0
    TIMER.uiTimer, TIMER.healTimer, TIMER.tpsTimer, TIMER.freezeTimer, TIMER.dbgHeartbeatTimer = 0, 0, 0, 0, 0
    TIMER.reconcileTimer = 0
    TIMER.tpsNow, TIMER.tpsAvg = 60, 60
    lastPlayerCount = 0
    TIMER.criticalWasHealthy = true
    TIMER.criticalSinceMs = TIMER.startMs
    TIMER.antilagNormalUiShown = false
    TIMER.antilagCriticalUiShown = false

    if CONFIG.CLEAN_VEHICLES_ON_LOAD then
        server.cleanVehicles()
    end

    -- Vehicle groups survive a script reload same as their vehicles do; the plain-Lua tables tracking
    -- them (groups, vehicleToGroup) don't. g_savedata.groups remembers only group_id -> owner_steam
    -- across the reload (like aussie.lua's g_savedata["usercreations"]); reconcile it against the live
    -- simulation via server.getVehicleGroup rather than trusting it blindly, exactly like aussie.lua's
    -- gexists check. A group that's actually gone gets dropped; one that's still alive gets its full
    -- current membership pulled straight from the engine and vehicleToGroup pre-populated, so when
    -- onVehicleLoad refires for each of its bodies it finds a group to reconnect to instead of bailing
    -- out on a nil lookup (that refire only relinks a vehicle if vehicleToGroup already knows its group).
    if is_world_create then
        g_savedata.groups = {}
    end
    g_savedata.groups = g_savedata.groups or {}
    -- g_savedata round-trips through an XML save file, which doesn't reliably keep numeric table
    -- keys numeric (aussie.lua works around the same thing by keying everything with tostring()).
    -- tonumber() every key on the way in and rebuild fresh rather than mutating in place, so a group
    -- can never survive under a stringified key that group_id-numeric lookups elsewhere would miss.
    local rehydratedGroups = {}
    for gidRaw, saved in pairs(g_savedata.groups) do
        local gid = tonumber(gidRaw)
        if gid then
            local vids, exists = server.getVehicleGroup(gid)
            if exists and vids and #vids > 0 then
                local g = {
                    owner_steam = saved.owner_steam,
                    vehicles    = {},
                    bodyCount   = #vids,
                    spawn_tick  = TIMER.tickCount,
                    spawn_ms    = TIMER.startMs,
                    cost        = 0,
                    voxels      = 0,
                    freshSpawn  = false,
                }
                for i = 1, #vids do
                    g.vehicles[vids[i]] = true
                    vehicleToGroup[vids[i]] = gid
                end
                groups[gid] = g
                rehydratedGroups[gid] = { owner_steam = saved.owner_steam }
                dbgLog(3, "GROUP", "group " .. gid .. " reconnected after reload (" .. #vids .. " body/bodies)")
            end
        end
    end
    g_savedata.groups = rehydratedGroups

    -- Map objects survive a script reload; the tables tracking them (groups, players) do not. Sweep
    -- every marker id from the last epoch here, strictly after the despawn above, so a vehicle that's
    -- about to be wiped can never get re-tracked in between and left half-cleaned.
    g_savedata.markerIds = g_savedata.markerIds or {}
    for id, alsoPeer in pairs(g_savedata.markerIds) do
        clearMapObject(id, alsoPeer or nil)
    end
    g_savedata.markerIds = {}

    for setting, value in pairs(CONFIG.INIT_GAME_SETTINGS) do
        safeServer("setGameSetting", setting, value)
    end

    local list = server.getPlayers()
    if list then
        for _, pl in pairs(list) do
            local sid = tostring(pl.steam_id)
            if isHostPeer(sid) then goto continue end
            players[pl.id] = makePlayerRecord(sid, pl.name, pl.admin, pl.auth)
            steamToPeer[sid] = pl.id
            -- Someone already lying dead when the script (re)loads died for a reason this epoch never
            -- saw, quite possibly ?die; the reload must not drag them out of the respawn screen.
            local cid, cok = server.getPlayerCharacterID(pl.id)
            local cdata = cok and cid and server.getObjectData(cid)
            if cdata and (cdata.dead or cdata.incapacitated) then
                players[pl.id].deathChar, players[pl.id].deathSeenDead = cid, true
                players[pl.id].deathMs = TIMER.startMs
            end
            g_savedata.playtime[sid] = g_savedata.playtime[sid] or 0
            getBalance(sid)
            popupCache[pl.id] = {}
            server.removePopup(pl.id, UI.MAIN)
            server.removePopup(pl.id, UI.CENTER)
            server.removePopup(pl.id, 9004)
            server.removePopup(pl.id, UI.COUNTDOWN)
            server.removePopup(pl.id, UI.ANTILAG_NORMAL)
            server.removePopup(pl.id, UI.ANTILAG_CRITICAL)
            server.removePopup(pl.id, 9002)
            ::continue::
        end
    end

    -- Cargo jobs outlive a reload in g_savedata; re-link them now that the players are known again.
    CARGO.restore()

    -- Fetch the verified/admin lists on the first tick.
    HTTP.listsTimer = CONFIG.HTTP_LISTS_SEC * 60

    chatMessages = {}
    if CONFIG.CHAT_TAGS_ENABLED then
        for _ = 1, CONFIG.CHAT_BUFFER_SIZE do
            chatMessages[#chatMessages + 1] = { name = " ", msg = "" }
        end
        -- One full reprint on load clears whatever the previous script epoch left on screen.
        LAG.chatRedraw = true
        LAG.chatRedrawTick = -1000
    end

    broadcast("[" .. CONFIG.SCRIPT_NAME .. "]",
        CONFIG.SCRIPT_NAME .. " v" .. CONFIG.SCRIPT_VERSION .. " is up and running.")
end

-- Player-join callback: enforces the banlist (and tempbans from PolarManager), then creates player state, applies access,
-- and shows the appropriate welcome/auth-gate message.
local function onPlayerJoin_impl(steam_id, name, peer_id, is_admin, is_auth)
    steam_id = tostring(steam_id)
    if isHostPeer(steam_id) then return end

    if bannedSet[steam_id] or HTTP.tempbanned(steam_id) then
        dbgLog(2, "MODERATION", name .. " (" .. steam_id .. ") rejected at join: on the banlist")
        safeServer("kickPlayer", peer_id)
        return
    end

    if not isAdminSteam(steam_id) then
        local nonAdminCount = 0
        for _, pl in pairs(players) do
            if not isAdminSteam(pl.steam_id) then nonAdminCount = nonAdminCount + 1 end
        end
        if nonAdminCount >= CONFIG.MAX_NON_ADMIN then
            dbgLog(2, "PLAYER", name .. " (" .. steam_id .. ") rejected at join: non-admin slots full (" ..
                nonAdminCount .. "/" .. CONFIG.MAX_NON_ADMIN .. ")")
            safeServer("kickPlayer", peer_id)
            return
        end
    end

    local isReturning = g_savedata.playtime[steam_id] ~= nil

    players[peer_id] = makePlayerRecord(steam_id, name, is_admin, false)
    steamToPeer[steam_id] = peer_id
    g_savedata.playtime[steam_id] = g_savedata.playtime[steam_id] or 0
    getBalance(steam_id)
    popupCache[peer_id] = {}

    broadcast("[Server]", (isReturning and "Welcome back, " or "Say hi to ") .. name .. (isReturning and "!" or ", they're new here!"))

    server.removeAuth(peer_id)
    applyAccess(peer_id)

    local p = players[peer_id]
    if p and p.authed then
        notify(peer_id, rankOf(p) .. " access",
            "Welcome back, you're all set to build. Type ?rules for a quick look at how things run here.",
            "GREEN")
    elseif p and p.revoked then
        notify(peer_id, "Access Revoked",
            "You were warned last time, so building is locked. Type ?auth to unlock it, and have a look at ?rules.", "RED")
    else
        notify(peer_id, "Welcome to " .. CONFIG.SERVER_NAME,
            (g_savedata.workshopAll and "Workshop vehicles are allowed right now. " or
                "We only allow vehicles you built yourself here, no workshop. ") ..
            "Type ?noworkshop to start building, and ?rules for a quick look at how things run.", "YELLOW")
    end
    queueApplyAllOf(steam_id)
    -- PolarManager answers with any ban or mute in force for this player's linked accounts.
    queueHttpEvent("join", { "steam_id", steam_id, "name", HTTP.name(name) })
    dbgLog(3, "JOIN", name .. " (" .. steam_id .. ") joined as peer " .. peer_id .. " rank " .. rankOf(players[peer_id]))
end

-- Player-leave callback: despawns their vehicles if configured, despawns their character body
-- (backing up CONFIG.INIT_GAME_SETTINGS.despawn_on_leave in case that native setting doesn't take
-- on this build), releases anyone they had frozen, and clears their state.
local function onPlayerLeave_impl(steam_id, name, peer_id, is_admin, is_auth)
    steam_id = tostring(steam_id)
    if isHostPeer(steam_id) then return end
    dbgLog(3, "LEAVE", name .. " (" .. steam_id .. ") left, peer " .. peer_id)
    queueHttpEvent("leave", { "steam_id", steam_id, "name", HTTP.name(name) })
    if CONFIG.DESPAWN_VEHICLES_ON_LEAVE then destroyAllGroupsOf(steam_id) end
    -- Nobody's left to haul it, and the markers were theirs alone.
    CARGO.finish(steam_id)

    -- getPlayerCharacterID(peer_id) can fail here if the engine has already torn down this peer's
    -- state by the time onPlayerLeave runs -- when that happens, fall back to mapCharId, the id
    -- updatePlayerMarker last cached for this player (refreshed every UI_REFRESH_TICKS while they
    -- were connected), so the leaving character still gets a despawn attempt either way instead of
    -- silently surviving as an ownerless AI "survivor".
    local charId, charOk = server.getPlayerCharacterID(peer_id)
    if not charOk or not charId then
        charId = players[peer_id] and players[peer_id].mapCharId
    end
    if charId then
        safeServer("despawnObject", charId, true)
        -- Verified retry: if the object is still there a moment later (the despawn didn't take in
        -- the same tick as the disconnect, the same class of stale-action issue this project has
        -- hit before with teleports and map markers), the onTick sweep below tries again a few
        -- times before giving up, rather than firing once and trusting it silently worked.
        pendingCharDespawn[charId] = {
            tries = 0,
            retry_ms = server.getTimeMillisec() + CONFIG.CHAR_DESPAWN_RETRY_MS,
        }
    end

    frozen[peer_id] = nil
    pendingTpVerify[peer_id] = nil
    for held, f in pairs(frozen) do
        if f.anchor == peer_id then
            frozen[held] = nil
            notify(held, "Released", "The admin holding you left, so you're free to go.", "YELLOW")
        end
    end

    server.removePopup(peer_id, UI.MAIN)
    server.removePopup(peer_id, UI.CENTER)
    server.removePopup(peer_id, 9004)
    server.removePopup(peer_id, UI.COUNTDOWN)
    removePlayerMarker(peer_id)
    players[peer_id] = nil
    popupCache[peer_id] = nil
    if steamToPeer[steam_id] == peer_id then steamToPeer[steam_id] = nil end
end

-- A PvP-off death needs nothing here: an incapacitated character is picked up by the heal sweep
-- within a few frames, and a fully dead one is left to respawn normally (see reviveIfPvpOff).
local function onPlayerDie_impl(steam_id, name, peer_id, is_admin, is_auth)
    local p = players[peer_id]
    if p and p.pvp then p.lastHurtMs = server.getTimeMillisec() end
    if p then HTTP.event("death", p.steam_id, name, "died") end
end

function onPlayerRespawn(peer_id)
    local p = players[peer_id]
    if p then HTTP.event("respawn", p.steam_id, p.name, "respawned") end
end

-- Despawns every AI-controlled character (NPC) the instant it loads into simulation. There is no
-- server.getObjects()-style enumeration API in this sandbox, so a one-shot "sweep everything right
-- now" on init or on a player leaving isn't something the addon Lua API can do -- there's nothing
-- to list. This is the actual mechanism available: onObjectLoad fires for every object (including
-- characters) as it loads, the same way onVehicleLoad already refires for vehicles that existed
-- before a reload, so this reactively catches NPCs already in the world at ?reload_scripts time
-- as well as any that spawn later, rather than a sweep at specific moments.
-- data.ai is false for a real player's own character -- that check is what stops this from ever
-- despawning a connected player.
local function onObjectLoad_impl(object_id)
    if not CONFIG.DESPAWN_NPCS_ON_LOAD then return end
    local data = server.getObjectData(object_id)
    if not data or data.ai ~= true then return end
    if data.creature_type then return end
    if safeServer("despawnObject", object_id, true) then
        dbgLog(4, "NPC", "despawned AI character (object " .. object_id .. ") on load")
    end
end

-- Auto-despawns equipment the moment a player drops it, if that behavior is enabled.
local function onEquipmentDrop_impl(character_object_id, equipment_object_id, equipment_id)
    if not CONFIG.AUTO_DESPAWN_DROPPED_EQUIPMENT then return end
    looseEquipment[equipment_object_id] = true
    if safeServer("despawnObject", equipment_object_id, true) then
        looseEquipment[equipment_object_id] = nil
        dbgLog(4, "EQUIPMENT", "despawned dropped equipment id " .. tostring(equipment_id) ..
            " (object " .. equipment_object_id .. ")")
    end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- POLARMANAGER (poll protocol, kt/polarmanager/README.md)
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- Every HTTP_POLL_SEC one GET /stormworks/v1/poll?token=..&events=<batch> carries up to
-- HTTP_MAX_RECORDS queued events up; its reply ("v=1", then one command per line) brings
-- commands down. A batch whose reply never comes, or comes back empty (PolarManager down,
-- wrong token, rate limited), is sent again; one PolarManager refused as malformed is dropped.
-- Each poll is also this server's heartbeat for PolarManager's health check.

function HTTP.tempbanned(steam_id)
    local untilMs = HTTP.tempbans[steam_id]
    if not untilMs then return false end
    if server.getTimeMillisec() < untilMs then return true end
    HTTP.tempbans[steam_id] = nil
    return false
end

function HTTP.muted(steam_id)
    local untilMs = HTTP.mutes[steam_id]
    if not untilMs then return false end
    if untilMs == 0 or server.getTimeMillisec() < untilMs then return true end
    HTTP.mutes[steam_id] = nil
    return false
end

-- Splits one reply record "t=chat&name=..&text=.." into decoded fields; f.raw keeps the
-- undecoded values (ranks are encoded one by one and joined with commas).
function HTTP.fields(line)
    local f = { raw = {} }
    for k, v in line:gmatch("([^&=]+)=([^&]*)") do
        f.raw[k] = v
        f[k] = urlDecode(v)
    end
    return f
end

-- A verified/admins list reply ("v=1", then one steam id per line) as a set, or nil if the
-- reply is anything else (failed request, bad token): then the previous list stays.
function HTTP.parseList(reply)
    local set, first = {}, true
    for raw in (reply .. "\n"):gmatch("([^\n]*)\n") do
        local line = raw:gsub("\r$", "")
        if first then
            if line ~= "v=1" then return nil end
            first = false
        elseif line ~= "" then
            if not HTTP.isSteam(line) then return nil end
            set[line] = true
        end
    end
    if first then return nil end
    return set
end

-- Puts the events of a failed poll back in front of the queue, in order.
function HTTP.requeue(records)
    for i = #records, 1, -1 do table.insert(HTTP.queue, 1, records[i]) end
    while #HTTP.queue > CONFIG.HTTP_QUEUE_MAX do
        table.remove(HTTP.queue, 1)
        HTTP.dropped = HTTP.dropped + 1
    end
end

-- Saves the world if this build has server.save. Returns whether it could.
function HTTP.doSave()
    if type(server.save) ~= "function" then return false end
    server.save()
    return true
end

-- t=save from PolarManager (polar-game-stop asks before it ends the server): save, then answer
-- on the very next poll.
function HTTP.save(ref)
    if not (ref and ref:match("^[%w_-]+$")) then return end
    local ok = HTTP.doSave()
    dbgLog(2, "RELAY", ok and "world saved before a server stop" or "save asked for, but server.save is unavailable")
    queueHttpEvent("saved", { "ref", ref, "ok", ok and 1 or 0 })
    HTTP.pollTimer = CONFIG.HTTP_POLL_SEC * 60
end

-- t=console from PolarManager (/server console in Discord, Owner only, audit-logged there). A
-- small fixed set; moderation goes through Discord's own commands instead.
function HTTP.console(ref, command)
    if not (ref and ref:match("^[%w_-]+$")) then return end
    local verb, rest = tostring(command or ""):match("^%s*(%S*)%s*(.-)%s*$")
    verb = (verb or ""):lower()
    local out
    if verb == "say" and rest ~= "" then
        rest = HTTP.clean(rest, CONFIG.HTTP_MAX_MSG_LEN)
        broadcast("[Server]", rest)
        out = "said: " .. rest
    elseif verb == "players" then
        local lines = {}
        for _, pl in pairs(players) do
            lines[#lines + 1] = pl.name .. " (" .. pl.steam_id .. ") [" .. rankOf(pl) .. "]"
        end
        table.sort(lines)
        out = #lines .. " player(s) online" .. (#lines > 0 and (":\n" .. table.concat(lines, "\n")) or "")
    elseif verb == "status" then
        local count = 0
        for _ in pairs(players) do count = count + 1 end
        out = string.format("%d player(s) online, %.1f TPS, %d queued event(s)", count, TIMER.tpsNow or 0, #HTTP.queue)
    elseif verb == "save" then
        out = HTTP.doSave() and "world saved" or "server.save is unavailable in this build"
    else
        out = "PolarScript console: say <text> | players | status | save"
    end
    queueHttpEvent("console_output", { "ref", ref, "output", HTTP.clean(out, 4000, true) })
end

-- Discord ranks of a linked player: the booster tag; admin ranks arrive with the admins list,
-- which is fetched again right away.
function HTTP.ranks(steam_id, raw)
    local booster = false
    for r in tostring(raw or ""):gmatch("[^,]+") do
        if urlDecode(r):lower() == CONFIG.HTTP_BOOSTER_RANK then booster = true end
    end
    boosterSet[steam_id] = booster or nil
    HTTP.listsTimer = CONFIG.HTTP_LISTS_SEC * 60
end

-- Applies one command from PolarManager. Moderation from Discord or Minecraft is enforced here
-- and not reported back (PolarManager already has it); its consequences here (a third warning's
-- kick) are reported like any other.
function HTTP.apply(f)
    local t, sid = f.t, f.steam_id
    if t == "chat" then
        local text = HTTP.clean(f.text, CONFIG.HTTP_MAX_MSG_LEN)
        if text:match("%S") then
            broadcast((f.origin == "minecraft" and "[Minecraft] " or "[Discord] ") .. HTTP.name(f.name), text)
        end
        return
    elseif t == "console" then
        HTTP.console(f.ref, f.command)
        return
    elseif t == "save" then
        HTTP.save(f.ref)
        return
    elseif t == "error" then
        dbgLog(1, "RELAY", "PolarManager: " .. tostring(f.code) .. ": " .. HTTP.clean(f.message, 200))
        return
    elseif t == "moderation_result" then
        dbgLog(3, "RELAY", f.ok == "1" and ("stored as case " .. tostring(f.case or "-")) or
            ("not stored: " .. HTTP.clean(f.message, 200)))
        return
    end
    if not HTTP.isSteam(sid) then return end
    local peer_id = steamToPeer[sid]
    local tp = peer_id and players[peer_id]
    local name = tp and tp.name or sid
    local by = HTTP.name(f.by or "PolarManager")
    local reason = (f.reason and f.reason ~= "") and HTTP.clean(f.reason, CONFIG.HTTP_MAX_MSG_LEN) or "No reason given"
    if t == "ban" or t == "tempban" then
        if t == "ban" then
            bannedSet[sid] = true
        else
            HTTP.tempbans[sid] = server.getTimeMillisec() + (tonumber(f.duration) or 0) * 1000
        end
        if tp then
            destroyAllGroupsOf(sid)
            safeServer("kickPlayer", peer_id)
            broadcast("[MODERATION]", name .. " was " .. (t == "ban" and "banned" or "banned for a while") ..
                " by " .. by .. ": " .. reason)
        end
        dbgLog(2, "MODERATION", by .. " " .. t .. " " .. name .. " (" .. sid .. ") via PolarManager: " .. reason)
    elseif t == "unban" then
        bannedSet[sid] = nil
        HTTP.tempbans[sid] = nil
        dbgLog(2, "MODERATION", by .. " unbanned " .. sid .. " via PolarManager")
    elseif t == "kick" then
        if tp then
            broadcast("[MODERATION]", name .. " was kicked by " .. by .. ": " .. reason)
            safeServer("kickPlayer", peer_id)
        end
    elseif t == "warn" then
        warnSteam(sid, name, tp and peer_id or nil, reason, by, true)
    elseif t == "mute" then
        local d = tonumber(f.duration)
        HTTP.mutes[sid] = d and (server.getTimeMillisec() + d * 1000) or 0
        if tp then
            notify(peer_id, "Muted", "Your chat is no longer relayed to Discord" ..
                (d and (" for " .. math.ceil(d / 60) .. " min") or "") .. ": " .. reason, "RED")
        end
    elseif t == "unmute" then
        HTTP.mutes[sid] = nil
    elseif t == "link_code" then
        if tp and f.code and f.code:match("^%d%d%d%d%d%d$") then
            local minutes = math.max(1, math.floor((tonumber(f.expires) or 300) / 60))
            announceTo("[Link]", "Your code is " .. f.code .. ". In Discord, type /link code:" .. f.code ..
                " within " .. minutes .. " min. Don't share it with anyone.", peer_id)
            notify(peer_id, "Link code " .. f.code, "In Discord: /link code:" .. f.code, "GREEN")
        end
    elseif t == "link_result" then
        if f.ok == "1" then
            verifiedSet[sid] = true
            if tp then
                applyAccess(peer_id)
                notify(peer_id, "Linked", "Your Steam account is now linked to Discord.", "GREEN")
            end
        end
    elseif t == "ranks" then
        HTTP.ranks(sid, f.raw.ranks)
    end
end

-- Handles the replies to our own requests (poll and lists); anything else is ignored.
local function httpReply_impl(port, request, reply)
    if port ~= CONFIG.HTTP_PORT or type(request) ~= "string" then return end
    reply = type(reply) == "string" and reply or ""

    local which = HTTP.lists[request]
    if which then
        HTTP.lists[request] = nil
        HTTP.listsSent[which] = nil
        local set = HTTP.parseList(reply)
        if not set then
            dbgLog(3, "HTTP", "the " .. which .. " list request failed, keeping the old list")
            return
        end
        if which == "verified" then verifiedSet = set else adminSet = set end
        applyAccessToAll()
        return
    end

    local inflight = HTTP.inflight
    if not inflight or request ~= inflight.path then return end
    HTTP.inflight = nil
    local lines = {}
    for line in (reply .. "\n"):gmatch("([^\n]*)\n") do
        lines[#lines + 1] = (line:gsub("\r$", ""))
    end
    if lines[1] ~= "v=1" then
        if reply:find("^malformed request") or reply:find("^query too long") then
            HTTP.dropped = HTTP.dropped + #inflight.records
            dbgLog(1, "HTTP", "PolarManager refused " .. #inflight.records .. " event(s): " .. HTTP.clean(reply, 160))
        else
            HTTP.requeue(inflight.records)
            HTTP.failures = HTTP.failures + 1
            if HTTP.failures == 3 then
                dbgLog(1, "HTTP", "PolarManager is not answering (not running, wrong token or rate limited); events are kept")
            end
        end
        return
    end
    if HTTP.failures >= 3 then dbgLog(1, "HTTP", "PolarManager answers again") end
    HTTP.failures = 0
    local commands = 0
    for i = 2, #lines do
        if lines[i] ~= "" then
            commands = commands + 1
            HTTP.apply(HTTP.fields(lines[i]))
        end
    end
    -- A full reply means more may be waiting: poll again on the next tick.
    if commands >= 32 then HTTP.pollTimer = CONFIG.HTTP_POLL_SEC * 60 end
end

-- One step of the link, from onTick: timeouts, the status heartbeat, list refreshes and the poll.
function HTTP.tick(game_ticks)
    if not CONFIG.HTTP_ENABLED or CONFIG.HTTP_TOKEN == "" then
        if #HTTP.queue > 0 then HTTP.queue = {} end
        return
    end
    local now = server.getTimeMillisec()
    local timeoutMs = CONFIG.HTTP_TIMEOUT_SEC * 1000
    HTTP.pollTimer = HTTP.pollTimer + game_ticks
    HTTP.listsTimer = HTTP.listsTimer + game_ticks
    HTTP.statusTimer = HTTP.statusTimer + game_ticks

    if HTTP.inflight and now - HTTP.inflight.sentMs > timeoutMs then
        HTTP.requeue(HTTP.inflight.records)
        HTTP.inflight = nil
    end

    if HTTP.statusTimer >= CONFIG.HTTP_STATUS_SEC * 60 then
        HTTP.statusTimer = 0
        local count = 0
        for _ in pairs(players) do count = count + 1 end
        queueHttpEvent("status", { "players", count })
    end

    local token = urlEncode(CONFIG.HTTP_TOKEN)
    if HTTP.listsTimer >= CONFIG.HTTP_LISTS_SEC * 60 then
        HTTP.listsTimer = 0
        for _, which in ipairs({ "verified", "admins" }) do
            local sent = HTTP.listsSent[which]
            if not sent or now - sent > timeoutMs then
                local path = "/stormworks/v1/" .. which .. "?token=" .. token .. "&v=1"
                HTTP.lists[path] = which
                HTTP.listsSent[which] = now
                server.httpGet(CONFIG.HTTP_PORT, path)
            end
        end
    end

    if not HTTP.inflight and HTTP.pollTimer >= CONFIG.HTTP_POLL_SEC * 60 then
        HTTP.pollTimer = 0
        local prefix = "/stormworks/v1/poll?token=" .. token
        local records, batch = {}, nil
        while #HTTP.queue > 0 and #records < CONFIG.HTTP_MAX_RECORDS do
            local candidate = batch and (batch .. "\n" .. HTTP.queue[1]) or HTTP.queue[1]
            if #records > 0 and #prefix + 8 + #urlEncode(candidate) > CONFIG.HTTP_MAX_PATH then break end
            batch = candidate
            records[#records + 1] = table.remove(HTTP.queue, 1)
        end
        local path = batch and (prefix .. "&events=" .. urlEncode(batch)) or prefix
        HTTP.inflight = { path = path, records = records, sentMs = now }
        server.httpGet(CONFIG.HTTP_PORT, path)
        dbgLog(5, "HTTP", "poll with " .. #records .. " event(s)")
    end
end

-- Seats a player in one of their own vehicles if one is parked where they just arrived.
local function seatOnArrival(peer_id, steam_id, pos, label)
    local owned = groupsOwnedBy(steam_id)
    local firstVid, seatName = nil, nil
    for i = 1, #owned do
        local g = groups[owned[i]]
        local vid = g and next(g.vehicles)
        if vid then
            local vpQueried, vpm, vpOk = safeServerQuery("getVehiclePos", vid)
            if vpQueried and vpOk and vpm then
                local vx, vy, vz = matrix.position(vpm)
                if dist3({ vx, vy, vz }, pos) <= CONFIG.TP_SEAT_RADIUS then
                    local dQueried, d, dok = safeServerQuery("getVehicleComponents", vid)
                    if dQueried and dok and d and d.components and d.components.seats then
                        for _, seat in pairs(d.components.seats) do
                            if seat.name then
                                firstVid, seatName = vid, seat.name
                                break
                            end
                        end
                    end
                end
            end
        end
        if seatName then break end
    end
    if firstVid and seatName then
        local charId, cok = server.getPlayerCharacterID(peer_id)
        if cok and charId then
            safeServer("setSeated", charId, firstVid, seatName)
            dbgLog(4, "TELEPORT", "seated peer " .. peer_id .. " in vehicle " .. firstVid .. " on arrival at " .. label)
        end
    end
end

-- Seat names that count as "the main seat" for ?goto, best first. Matched case-insensitively as a
-- substring so "Pilot Seat", "Driver 1" and "Main Helm" all qualify.
local MAIN_SEAT_PATTERNS = { "pilot", "driver", "captain", "helm", "main", "cockpit" }

-- Picks the best free seat across every vehicle in a group: a main-seat match beats any other seat,
-- and an earlier pattern beats a later one. Occupied seats are skipped. Returns vehicle id + seat
-- name, or nil when the group has no usable seat (including when its vehicles aren't loaded yet,
-- since getVehicleComponents only answers for simulated vehicles).
local function findGroupSeat(group_id)
    local g = groups[group_id]
    if not g then return nil end
    local bestVid, bestName, bestRank = nil, nil, math.huge
    for vid in pairs(g.vehicles) do
        local dQueried, d, dok = safeServerQuery("getVehicleComponents", vid)
        if dQueried and dok and d and d.components and d.components.seats then
            for _, seat in pairs(d.components.seats) do
                local occupied = (seat.seated_id or -1) >= 0
                if seat.name and not occupied then
                    local rank = #MAIN_SEAT_PATTERNS + 1
                    local lname = seat.name:lower()
                    for i = 1, #MAIN_SEAT_PATTERNS do
                        if lname:find(MAIN_SEAT_PATTERNS[i], 1, true) then
                            rank = i
                            break
                        end
                    end
                    if rank < bestRank then
                        bestVid, bestName, bestRank = vid, seat.name, rank
                    end
                end
            end
        end
    end
    return bestVid, bestName
end

-- Puts a player straight into the best free seat of one of their groups. Returns true on success.
local function seatInGroup(peer_id, group_id)
    local vid, seatName = findGroupSeat(group_id)
    if not vid then return false end
    local charId, cok = server.getPlayerCharacterID(peer_id)
    if not cok or not charId then return false end
    if not safeServer("setSeated", charId, vid, seatName) then return false end
    dbgLog(4, "TELEPORT", "seated peer " .. peer_id .. " in vehicle " .. vid .. " seat \"" .. seatName ..
        "\" via ?goto")
    return true
end

-- Main tick loop: updates TPS, HTTP polling, pending destroy/vtp-verify/apply/nuke queues, freeze/heal, antilag,
-- and UI refresh. Group markers are also swept here every UI_REFRESH_TICKS, since -- unlike player markers,
-- refreshed in the same loop -- they have no other periodic refresh, and a same-tick position read right after
-- a vehicle (re)loads can be stale; this self-heals the icon onto the real position within one cycle instead of
-- leaving it stuck wherever that first bad read landed.
-- Records that removing creations didn't help at this TPS level (see the antilag block in onTick).
local function antilagGaveUp(tps)
    LAG.uselessTps = math.min(LAG.uselessTps or math.huge, tps)
end

local function onTick_impl(game_ticks)
    TIMER.tickCount = TIMER.tickCount + game_ticks

    local tickNowMs = server.getTimeMillisec()
    if LAG.lastTickMs > 0 then
        local frame = tickNowMs - LAG.lastTickMs
        if frame > LAG.windowMaxFrame then LAG.windowMaxFrame = frame end
    end
    LAG.lastTickMs = tickNowMs

    if LAG.chatRedraw and TIMER.tickCount - LAG.chatRedrawTick >= CONFIG.CHAT_REDRAW_MIN_TICKS then
        LAG.chatRedraw = false
        LAG.chatRedrawTick = TIMER.tickCount
        printChatMessages()
    end

    -- One TPS window, classified rather than just averaged. A window that is slow only because of
    -- one long frame (autosave, a join, a big spawn) is a hitch: deleting the most expensive
    -- vehicle does nothing about it, and spawn stalls are judged by the spawn check instead. Only
    -- windows that stay slow with their longest frame removed count as sustained lag.
    TIMER.tpsTimer = TIMER.tpsTimer + game_ticks
    if TIMER.tpsTimer >= CONFIG.TPS_WINDOW_TICKS then
        local elapsedMs = tickNowMs - TIMER.tpsLastMs
        if elapsedMs > 0 then
            local threshold = normalTpsThreshold()
            if LAG.forcedTps then
                TIMER.tpsNow = LAG.forcedTps
                LAG.lastWindowHitch = false
            else
                TIMER.tpsNow = TIMER.tpsTimer / (elapsedMs / 1000)
                local restMs = elapsedMs - LAG.windowMaxFrame
                local restTps = restMs > 0 and (TIMER.tpsTimer - 1) / (restMs / 1000) or 0
                LAG.lastWindowHitch = LAG.windowMaxFrame >= CONFIG.ANTILAG_HITCH_FRAME_MS and restTps >= threshold
            end
            TIMER.tpsAvg = (TIMER.tpsAvg * 0.9) + (TIMER.tpsNow * 0.1)
            LAG.scriptShare = LAG.windowScriptMs / elapsedMs
            if TIMER.tpsNow < threshold and not LAG.lastWindowHitch then
                LAG.slowWindows = LAG.slowWindows + 1
            else
                LAG.slowWindows = 0
            end
            LAG.windowSeq = LAG.windowSeq + 1
            if LAG.lastWindowHitch then
                dbgLog(4, "ANTILAG", "hitch: one " .. LAG.windowMaxFrame .. "ms frame, ignored (not sustained)")
            end
        end
        TIMER.tpsTimer = 0
        TIMER.tpsLastMs = tickNowMs
        LAG.windowMaxFrame = 0
        LAG.windowScriptMs = 0
    end

    HTTP.tick(game_ticks)

    if next(pendingDestroy) then
        local nowMs = server.getTimeMillisec()
        for group_id, pd in pairs(pendingDestroy) do
            if not groups[group_id] then
                pendingDestroy[group_id] = nil
                dbgLog(3, "ANTILAG", "countdown abandoned, group " .. group_id .. " already gone")
            elseif pd.cancelIfHealthy and TIMER.tpsNow >= normalTpsThreshold() then
                pendingDestroy[group_id] = nil
                dbgLog(2, "ANTILAG", "countdown cancelled, group " .. group_id .. " spared (TPS recovered)")
            else
                if nowMs >= pd.deadline_ms then
                    local nm = ownerName(groups[group_id])
                    pendingDestroy[group_id] = nil
                    destroyGroup(group_id, true)
                    if pd.cancelIfHealthy then
                        -- Judge the cull by what it did: the normal tier stays paused until enough
                        -- fresh windows have been measured to compare against the TPS that led to it.
                        LAG.verify = {
                            tpsBefore = pd.tpsBefore or TIMER.tpsNow,
                            afterSeq  = LAG.windowSeq + CONFIG.ANTILAG_VERIFY_WINDOWS,
                            group_id  = group_id,
                        }
                    end
                    broadcastNotify("Antilag",
                        nm .. "'s vehicle #" .. group_id .. " was removed to get the server running smoothly again.", "ORANGE")
                    dbgLog(2, "ANTILAG",
                        "countdown finished, group " .. group_id .. " removed (" .. pd.publicReason .. ")")
                end
            end
        end
    end

    do
        local activeText = nil
        if TIMER.tpsNow >= CONFIG.ANTILAG_CRITICAL_TPS then
            for group_id, pd in pairs(pendingDestroy) do
                if pd.cancelIfHealthy then
                    local secLeft = math.max(0, math.ceil((pd.deadline_ms - server.getTimeMillisec()) / 1000))
                    local nm = groups[group_id] and ownerName(groups[group_id]) or "a player"
                    activeText = "ANTILAG" ..
                        "\nTPS: " .. string.format("%.0f", TIMER.tpsNow) ..
                        "\nOwner " .. nm ..
                        "\nID: " .. group_id ..
                        "\nTime: " .. secLeft .. "s"
                    break
                end
            end
        end
        if activeText or TIMER.antilagNormalUiShown then
            local show = activeText ~= nil
            for peer_id in pairs(players) do
                sendPopup(peer_id, UI.ANTILAG_NORMAL, "Antilag", show, activeText or "",
                    UI.X_ANTILAG_NORMAL, UI.Y_ANTILAG_NORMAL)
            end
            TIMER.antilagNormalUiShown = show
        end
    end

    if next(pendingVtpVerify) then
        local nowMs = server.getTimeMillisec()
        for group_id, v in pairs(pendingVtpVerify) do
            if nowMs >= v.verify_ms then
                pendingVtpVerify[group_id] = nil
                local g = groups[group_id]
                if not g then
                    say(v.peer_id, "That vehicle is gone.")
                else
                    local posQueried, vm, posOk = safeServerQuery("getVehiclePos", v.repVid)
                    local success = true
                    if posQueried and posOk and vm then
                        local afterPos = { matrix.position(vm) }
                        local nearTarget = dist3(afterPos, v.target) <= CONFIG.VTP_VERIFY_TOLERANCE
                        local movedFar = v.beforePos and dist3(afterPos, v.beforePos) >= CONFIG.VTP_MOVED_MIN
                        success = nearTarget or movedFar
                    end
                    if success then
                        for vid in pairs(g.vehicles) do pendingApply[vid] = true end
                        notify(v.peer_id, "?vtp", "Your vehicle is here.", "GREEN")
                        dbgLog(3, "VTP", "group " .. group_id .. " teleported to peer " .. v.peer_id)
                    else
                        say(v.peer_id, "Your vehicle didn't budge, give it another try in a second.")
                        dbgLog(1, "VTP", "group " .. group_id .. " didn't verifiably move (no-op)")
                    end
                end
            end
        end
    end

    if next(pendingTpVerify) then
        local nowMs = server.getTimeMillisec()
        for subject, v in pairs(pendingTpVerify) do
            if nowMs >= v.verify_ms then
                pendingTpVerify[subject] = nil
                local vm, vok = server.getPlayerPos(subject)
                local arrived = vok and vm and
                    dist3({ matrix.position(vm) }, v.target) <= CONFIG.VTP_VERIFY_TOLERANCE
                if players[subject] then
                    if arrived then
                        if v.kind == "tp" then
                            notify(v.watcher, "?tp", "Welcome to " .. v.label .. ".", "GREEN")
                            seatOnArrival(subject, v.steam_id, v.target, v.label)
                        elseif v.kind == "tpp" then
                            notify(v.watcher, "?tpp", "You're now with " .. v.label .. ".", "GREEN")
                        elseif v.kind == "goto" then
                            if seatInGroup(subject, v.group_id) then
                                notify(v.watcher, "?goto", "You're in your seat in " .. v.label .. ".", "GREEN")
                            else
                                notify(v.watcher, "?goto", "You're next to " .. v.label .. ", but every seat is taken.",
                                    "YELLOW")
                            end
                        else
                            notify(v.watcher, "?bring", v.label .. " is here.", "GREEN")
                            notify(subject, "Summoned", "An admin brought you to them.", "YELLOW")
                        end
                        dbgLog(3, "TELEPORT", "peer " .. subject .. " " .. v.kind .. " -> " .. v.label .. " confirmed")
                    else
                        say(v.watcher, (v.kind == "bring" and "They didn't move" or "You didn't move") ..
                            ", give it another try in a second.")
                        dbgLog(1, "TELEPORT", "peer " .. subject .. " " .. v.kind .. " -> " .. v.label ..
                            " not confirmed after " .. CONFIG.TP_VERIFY_DELAY_MS .. "ms")
                    end
                end
            end
        end
    end

    if next(pendingCharDespawn) then
        local nowMs = server.getTimeMillisec()
        for charId, v in pairs(pendingCharDespawn) do
            if nowMs >= v.retry_ms then
                local data = server.getObjectData(charId)
                if not data then
                    pendingCharDespawn[charId] = nil
                elseif v.tries >= CONFIG.CHAR_DESPAWN_MAX_TRIES then
                    pendingCharDespawn[charId] = nil
                    dbgLog(1, "LEAVE", "character " .. charId ..
                        " would not despawn after " .. CONFIG.CHAR_DESPAWN_MAX_TRIES .. " attempts, giving up")
                else
                    safeServer("despawnObject", charId, true)
                    v.tries = v.tries + 1
                    v.retry_ms = nowMs + CONFIG.CHAR_DESPAWN_RETRY_MS
                end
            end
        end
    end

    if next(pendingLimit) then
        local nowMs = server.getTimeMillisec()
        for steam_id, due in pairs(pendingLimit) do
            if nowMs >= due then
                pendingLimit[steam_id] = nil
                applyLimit(steam_id)
            end
        end
    end

    local processed = 0
    local vid = next(pendingApply)
    while vid and processed < CONFIG.APPLY_PER_TICK do
        applyVehicleSettings(vid)
        pendingApply[vid] = nil
        processed = processed + 1
        vid = next(pendingApply)
    end

    -- Paced by how the server is coping: the full NUKE_PER_TICK at 60 TPS, proportionally fewer as
    -- TPS falls, never below one. A fixed rate kept piling explosions onto a server that was already
    -- choking on the previous batch.
    if #nukeQueue > 0 then
        local budget = math.max(1, math.floor(CONFIG.NUKE_PER_TICK * math.min(1, TIMER.tpsNow / 60)))
        local blasts = 0
        while #nukeQueue > 0 and blasts < budget do
            local b = table.remove(nukeQueue)
            server.spawnExplosion(b.m, b.mag)
            blasts = blasts + 1
        end
        LAG.explosionsMs = tickNowMs
        dbgLog(5, "NUKE", blasts .. " blast(s) fired, " .. #nukeQueue .. " left queued")
    end

    TIMER.freezeTimer = TIMER.freezeTimer + game_ticks
    if TIMER.freezeTimer >= CONFIG.FREEZE_UPDATE_TICKS then
        TIMER.freezeTimer = 0
        for held, f in pairs(frozen) do
            if f.mode == "spot" then
                server.setPlayerPos(held, f.pos)
            elseif f.mode == "front" then
                local am, ok = server.getPlayerPos(f.anchor)
                if ok and am then
                    local ax, ay, az = matrix.position(am)
                    local yaw = math.atan(am[9] or 0, am[11] or 1)
                    local fx = ax + math.sin(yaw) * CONFIG.HOLD_RADIUS
                    local fz = az + math.cos(yaw) * CONFIG.HOLD_RADIUS
                    server.setPlayerPos(held, matrix.translation(fx, ay + CONFIG.HOLD_HEIGHT, fz))
                end
            end
        end
    end

    TIMER.healTimer = TIMER.healTimer + game_ticks
    if TIMER.healTimer >= CONFIG.HEAL_CHECK_TICKS then
        TIMER.healTimer = 0
        for peer_id in pairs(players) do reviveIfPvpOff(peer_id) end
    end

    TIMER.cargoTimer = TIMER.cargoTimer + game_ticks
    if TIMER.cargoTimer >= CONFIG.CARGO_CHECK_TICKS and next(CARGO.byVid) then
        TIMER.cargoTimer = 0
        local nowMs = server.getTimeMillisec()
        -- Collected first: a check can remove its container (or the whole job), and pairs() mustn't
        -- see the table change under it.
        local due = {}
        for vid, steam_id in pairs(CARGO.byVid) do due[#due + 1] = { steam_id, vid } end
        for i = 1, #due do
            local job = g_savedata.cargo[due[i][1]]
            if job and job.containers[due[i][2]] then CARGO.check(due[i][1], job, due[i][2], nowMs) end
        end
    end

    if CONFIG.ANTILAG_ENABLED then
        local normalTps = normalTpsThreshold()
        local nowMs = server.getTimeMillisec()
        local inCritical = TIMER.tpsNow < CONFIG.ANTILAG_CRITICAL_TPS and not LAG.lastWindowHitch

        -- Once removals have been shown not to help at some TPS level, that level is known
        -- background lag. Waiting longer doesn't make culling at the same level any more useful,
        -- so neither tier acts again until either the server has been healthy (the known lag is
        -- gone) or TPS falls clearly below that level (something new is making it worse).
        if TIMER.tpsNow >= normalTps and not LAG.lastWindowHitch then LAG.uselessTps = nil end
        local worseThanKnown = LAG.uselessTps == nil or
            TIMER.tpsNow * CONFIG.ANTILAG_IMPROVE_RATIO < LAG.uselessTps
        -- Lag while (and just after) a nuke is going off has a known cause, and it isn't anyone's
        -- creation; culling during it would delete a player's work for lag the script itself made.
        if nowMs - (LAG.explosionsMs or -math.huge) < 5000 then worseThanKnown = false end

        -- Verdict on the last normal-tier cull. If removing the "worst" creation didn't move TPS,
        -- the lag isn't coming from vehicle size, and removing the next one won't help either:
        -- pause instead of working down the list deleting everyone's creations in turn.
        if LAG.verify and LAG.windowSeq >= LAG.verify.afterSeq then
            local before, now = LAG.verify.tpsBefore, TIMER.tpsNow
            if now >= normalTps or now >= before * CONFIG.ANTILAG_IMPROVE_RATIO then
                LAG.ineffective = 0
                dbgLog(2, "ANTILAG", "cull of group " .. LAG.verify.group_id .. " helped: TPS " ..
                    string.format("%.1f -> %.1f", before, now))
            else
                LAG.ineffective = LAG.ineffective + 1
                local pause = math.min(CONFIG.ANTILAG_BACKOFF_MAX_SEC,
                    CONFIG.ANTILAG_BACKOFF_SEC * 2 ^ (LAG.ineffective - 1))
                LAG.backoffUntilMs = nowMs + pause * 1000
                antilagGaveUp(now)
                dbgLog(1, "ANTILAG", "cull of group " .. LAG.verify.group_id .. " did not help (TPS " ..
                    string.format("%.1f -> %.1f", before, now) .. "), so vehicle size is not what's " ..
                    "lagging the server. Normal tier paused " .. math.floor(pause) .. "s.")
            end
            LAG.verify = nil
        end

        -- Normal tier: only after ANTILAG_CONFIRM_WINDOWS slow windows in a row that weren't hitches,
        -- never while a previous cull is still being judged or during a backoff, and never when the
        -- time is going into PolarScript itself.
        if not inCritical and not LAG.critQueue and LAG.slowWindows >= CONFIG.ANTILAG_CONFIRM_WINDOWS
            and not LAG.verify and nowMs >= LAG.backoffUntilMs and worseThanKnown then
            local alreadyCounting = false
            for _, pd in pairs(pendingDestroy) do
                if pd.cancelIfHealthy then
                    alreadyCounting = true
                    break
                end
            end

            if not alreadyCounting then
                LAG.slowWindows = 0
                if LAG.scriptShare >= CONFIG.ANTILAG_SCRIPT_SHARE_MAX then
                    dbgLog(1, "ANTILAG", "TPS " .. string.format("%.1f", TIMER.tpsNow) .. " but PolarScript " ..
                        "itself used " .. math.floor(LAG.scriptShare * 100) .. "% of the time, no vehicle culled")
                else
                    local worst = cullCandidates(false)[1]
                    if worst then
                        local worstGroup = groups[worst.gid]
                        local worstOwnerPeer = steamToPeer[worstGroup.owner_steam]
                        dbgLog(2, "ANTILAG",
                            "TPS-cull: group " .. worst.gid .. " (" .. ownerName(worstGroup) .. ") cost " ..
                            fmtCost(worst.ec) .. " at TPS " .. string.format("%.1f", TIMER.tpsNow))
                        scheduleGroupDestroy(worst.gid, worstOwnerPeer,
                            "heaviest simulating creation, TPS " .. string.format("%.1f", TIMER.tpsNow),
                            "TPS cull", true)
                    else
                        antilagGaveUp(TIMER.tpsNow)
                        dbgLog(2, "ANTILAG", "TPS " .. string.format("%.1f", TIMER.tpsNow) ..
                            " but no simulating creation to blame, the lag is not from tracked vehicles")
                    end
                end
            end
        end

        if inCritical then
            if TIMER.criticalWasHealthy then
                TIMER.criticalSinceMs = nowMs
                TIMER.criticalWasHealthy = false
                for group_id, pd in pairs(pendingDestroy) do
                    if pd.cancelIfHealthy then pendingDestroy[group_id] = nil end
                end
                dbgLog(2, "ANTILAG", "critical sustain window started, TPS " .. string.format("%.1f", TIMER.tpsNow))
            end
            local sustainedSec = (nowMs - TIMER.criticalSinceMs) / 1000
            if not LAG.critQueue and sustainedSec >= CONFIG.ANTILAG_CRITICAL_SUSTAIN_SEC
                and nowMs >= (LAG.critBackoffUntilMs or 0) and worseThanKnown then
                -- Worst first, simulating only, fresh spawns included (a fresh spawn is a prime
                -- suspect at critical TPS). Removed one at a time, measuring in between, and stopped
                -- as soon as TPS is back over the critical line: only as much as it takes, rather
                -- than wiping every creation on the server in one frame.
                LAG.critQueue = cullCandidates(true)
                LAG.critRemoved = 0
                LAG.critPrevTps, LAG.critNoGain = TIMER.tpsNow, 0
                LAG.critStepMs, LAG.critStepTick = nil, TIMER.tickCount
                LAG.critFirst = true
                if #LAG.critQueue == 0 then
                    LAG.critQueue = nil
                    TIMER.criticalSinceMs = nowMs
                    antilagGaveUp(TIMER.tpsNow)
                    dbgLog(1, "ANTILAG", "critical TPS " .. string.format("%.1f", TIMER.tpsNow) ..
                        " but no simulating creation to remove, the lag is not from tracked vehicles")
                end
            end
        elseif not LAG.critQueue then
            TIMER.criticalWasHealthy = true
        end

        if LAG.critQueue then
            if LAG.critStepMs == nil then
                -- Measuring starts on the tick after a removal, so the despawn's own frame isn't
                -- counted against the result.
                LAG.critStepMs, LAG.critStepTick = nowMs, TIMER.tickCount
            end
            local stepTicks = TIMER.tickCount - LAG.critStepTick
            if LAG.critFirst or stepTicks >= CONFIG.ANTILAG_CRIT_STEP_TICKS then
                local stepMs = nowMs - LAG.critStepMs
                local stepTps = (stepMs > 0 and stepTicks > 0) and stepTicks / (stepMs / 1000) or 0
                if LAG.forcedTps then stepTps = LAG.forcedTps end
                if LAG.critFirst then stepTps = TIMER.tpsNow end
                -- Two removals in a row that didn't move TPS mean the creations aren't what's
                -- dragging the server down; stop instead of emptying the server one by one.
                if not LAG.critFirst then
                    if stepTps < LAG.critPrevTps * CONFIG.ANTILAG_IMPROVE_RATIO then
                        LAG.critNoGain = LAG.critNoGain + 1
                    else
                        LAG.critNoGain = 0
                    end
                    LAG.critPrevTps = stepTps
                end
                if not LAG.critFirst and stepTps >= CONFIG.ANTILAG_CRITICAL_TPS then
                    dbgLog(1, "ANTILAG", "critical TPS recovered (" .. string.format("%.1f", stepTps) ..
                        ") after removing " .. LAG.critRemoved .. " creation(s)")
                    LAG.critQueue = nil
                elseif LAG.critNoGain >= 2 then
                    dbgLog(1, "ANTILAG", "critical cull stopped after " .. LAG.critRemoved .. " removal(s): TPS " ..
                        "stayed at " .. string.format("%.1f", stepTps) .. ", the lag is not from tracked vehicles")
                    LAG.critQueue = nil
                    LAG.critBackoffUntilMs = nowMs + CONFIG.ANTILAG_BACKOFF_SEC * 1000
                    antilagGaveUp(stepTps)
                else
                    local nextC
                    while #LAG.critQueue > 0 and not nextC do
                        local c = table.remove(LAG.critQueue, 1)
                        if groups[c.gid] then nextC = c end
                    end
                    if nextC then
                        local nm = ownerName(groups[nextC.gid])
                        pendingDestroy[nextC.gid] = nil
                        destroyGroup(nextC.gid, true)
                        LAG.critRemoved = LAG.critRemoved + 1
                        broadcastNotify("Antilag", "The server was close to freezing, so " .. nm ..
                            "'s vehicle #" .. nextC.gid .. " was removed.", "ORANGE")
                        dbgLog(1, "ANTILAG", "critical cull: group " .. nextC.gid .. " (" .. nm .. ", cost " ..
                            fmtCost(nextC.ec) .. ") removed at TPS " .. string.format("%.1f", stepTps))
                        LAG.critStepMs = nil
                    else
                        dbgLog(1, "ANTILAG", "critical cull removed " .. LAG.critRemoved .. " creation(s) and " ..
                            "TPS is still " .. string.format("%.1f", stepTps) .. ", the rest of the lag is not " ..
                            "from tracked vehicles")
                        LAG.critQueue = nil
                        LAG.critBackoffUntilMs = nowMs + CONFIG.ANTILAG_BACKOFF_SEC * 1000
                        antilagGaveUp(stepTps)
                    end
                end
                LAG.critFirst = false
                if not LAG.critQueue then
                    TIMER.criticalWasHealthy = true
                    TIMER.criticalSinceMs = nowMs
                end
            end
        end

        local criticalActive = (not TIMER.criticalWasHealthy) and (inCritical or LAG.critQueue ~= nil)
        local criticalText = nil
        if criticalActive then
            if LAG.critQueue then
                criticalText = "CRITICAL TPS" ..
                    "\nTPS: " .. string.format("%.0f", TIMER.tpsNow) ..
                    "\nRemoving heaviest creations"
            elseif nowMs < (LAG.critBackoffUntilMs or 0) then
                criticalText = "CRITICAL TPS" ..
                    "\nTPS: " .. string.format("%.0f", TIMER.tpsNow) ..
                    "\nNot caused by vehicles"
            else
                local secLeft = math.max(0,
                    CONFIG.ANTILAG_CRITICAL_SUSTAIN_SEC - (nowMs - TIMER.criticalSinceMs) / 1000)
                criticalText = "CRITICAL TPS" ..
                    "\nTPS: " .. string.format("%.0f", TIMER.tpsNow) ..
                    "\nTime: " .. math.ceil(secLeft) .. "s"
            end
        end
        if criticalActive or TIMER.antilagCriticalUiShown then
            for peer_id in pairs(players) do
                sendPopup(peer_id, UI.ANTILAG_CRITICAL, "Antilag", criticalActive, criticalText or "",
                    UI.X_ANTILAG_CRITICAL, UI.Y_ANTILAG_CRITICAL)
            end
            TIMER.antilagCriticalUiShown = criticalActive
        end
    end

    TIMER.uiTimer = TIMER.uiTimer + game_ticks
    if TIMER.uiTimer >= CONFIG.UI_REFRESH_TICKS then
        -- Playtime and speed use wall time, not ticks/60: a live server ran ~56 ticks a second,
        -- which made every hour played count as ~56 minutes.
        local uiNowMs = server.getTimeMillisec()
        local dt = TIMER.uiLastMs and (uiNowMs - TIMER.uiLastMs) / 1000 or TIMER.uiTimer / 60
        if dt <= 0 then dt = TIMER.uiTimer / 60 end
        TIMER.uiLastMs = uiNowMs
        TIMER.uiTimer = 0
        local list = server.getPlayers()
        local playerCount = 0
        for _, pl in pairs(list) do
            if players[pl.id] then playerCount = playerCount + 1 end
        end
        lastPlayerCount = playerCount
        for _, pl in pairs(list) do
            local p = players[pl.id]
            if p then
                p.is_admin = (pl.admin == true)
                g_savedata.playtime[p.steam_id] = (g_savedata.playtime[p.steam_id] or 0) + dt
                local m, ok = server.getPlayerPos(pl.id)
                if ok and m then
                    local x, y, z = matrix.position(m)
                    if p.last_pos then
                        local dx = x - p.last_pos.x
                        local dy = y - p.last_pos.y
                        local dz = z - p.last_pos.z
                        p.speed = (math.sqrt(dx * dx + dy * dy + dz * dz) / dt) * 3.6
                    else
                        p.speed = 0
                    end
                    p.alt = y
                    p.last_pos = { x = x, y = y, z = z }
                else
                    p.speed = 0
                end
                refreshUI(pl.id, playerCount)
                updatePlayerMarker(pl.id)
            end
        end
        for gid in pairs(groups) do updateGroupMarker(gid) end
    end

    TIMER.reconcileTimer = TIMER.reconcileTimer + game_ticks
    if TIMER.reconcileTimer >= CONFIG.RECONCILE_INTERVAL_TICKS then
        TIMER.reconcileTimer = 0
        reconcileGroups()
    end

    TIMER.dbgHeartbeatTimer = TIMER.dbgHeartbeatTimer + game_ticks
    if TIMER.dbgHeartbeatTimer >= 60 then
        TIMER.dbgHeartbeatTimer = 0
        local anyLvl5 = false
        for _, pl in pairs(players) do
            if canAdmin(pl) and (pl.dbgLevel or 0) >= 5 then
                anyLvl5 = true
                break
            end
        end
        if anyLvl5 then
            local applyQ = 0
            for _ in pairs(pendingApply) do applyQ = applyQ + 1 end
            local totalGroups, totalVehicles = 0, 0
            for _, g in pairs(groups) do
                totalGroups = totalGroups + 1
                totalVehicles = totalVehicles + (g.bodyCount or 0)
            end
            local frozenCount = 0
            for _ in pairs(frozen) do frozenCount = frozenCount + 1 end
            dbgLog(5, "TICK",
                "tick " .. TIMER.tickCount .. " | TPS " .. string.format("%.1f", TIMER.tpsNow) ..
                " | players " .. lastPlayerCount .. " | groups " .. totalGroups ..
                " | vehicles " .. totalVehicles .. " | frozen " .. frozenCount ..
                " | applyQ " .. applyQ .. " | nukeQ " .. #nukeQueue)
        end
    end
end

-- Registers a newly spawned group under its owner and enforces the owner's vehicle count limit.
-- Runs the hard-limit preflight first, before any of the group's bodies have loaded or begun to
-- simulate, so an oversized creation never gets the chance to cost a tick.
local function onGroupSpawn_impl(group_id, peer_id, x, y, z, group_cost)
    if peer_id == nil or peer_id == -1 then return end
    if blockedGroups[group_id] then return end
    local p = getP(peer_id)
    if not p then return end

    if preflightGroup(group_id, p.steam_id) then return end

    local g = getOrCreateGroup(group_id, p.steam_id)
    g.owner_steam = p.steam_id
    g.spawn_tick = TIMER.tickCount
    g.spawn_ms = server.getTimeMillisec()
    g.freshSpawn = true
    -- What a tick normally costs right now, so a load on an already slow server is judged by the
    -- extra freeze it adds, not by the slowness that was there before it.
    g.baseFrameMs = 1000 / math.max(1, math.min(60, TIMER.tpsAvg))
    dbgLog(2, "GROUP", "group " .. group_id .. " spawned by " .. p.name)
    enforceLimit(p.steam_id)
end

-- Tracks a spawned vehicle body under its group, rejecting it if the group is already blocked or over the subbody limit.
local function onVehicleSpawn_impl(vehicle_id, peer_id, x, y, z, group_cost, group_id)
    if peer_id == nil or peer_id == -1 then return end
    local p = getP(peer_id)
    if not p then return end
    HTTP.event("vehicle", p.steam_id, p.name, "spawned vehicle " .. tostring(vehicle_id))

    if blockedGroups[group_id] then
        dbgLog(1, "CONFLICT", "vehicle " .. vehicle_id .. " tried to join already-blocked group " .. group_id)
        server.despawnVehicleGroup(group_id, true)
        return
    end

    -- Callback order between onGroupSpawn and the per-body onVehicleSpawn isn't guaranteed, so run
    -- the same preflight on the first body of a group we haven't seen yet. Gating it on "group is
    -- new" keeps this O(1) per body instead of rescanning the whole manifest for every one.
    if groups[group_id] == nil and preflightGroup(group_id, p.steam_id) then return end

    local g = getOrCreateGroup(group_id, p.steam_id)
    g.freshSpawn = true

    if not g.vehicles[vehicle_id] then
        g.vehicles[vehicle_id] = true
        g.bodyCount = g.bodyCount + 1
    end
    vehicleToGroup[vehicle_id] = group_id
    pendingApply[vehicle_id] = true
    dbgLog(4, "VEHICLE", "vehicle " .. vehicle_id .. " spawned in group " .. group_id .. " (owner " .. p.name .. ")")

    if CONFIG.ANTILAG_ENABLED and g.bodyCount > CONFIG.MAX_SUBBODIES_PER_GROUP then
        smiteHardLimit(group_id,
            g.bodyCount .. " physics bodies over the limit of " .. CONFIG.MAX_SUBBODIES_PER_GROUP)
    end
end

-- Marks the owner of a damaged creation as in combat (PvP on only; PvP-off creations are invulnerable).
-- Fires once per hit, so it's a couple of table lookups and nothing more.
local function onVehicleDamaged_impl(vehicle_id, damage_amount)
    if not damage_amount or damage_amount <= 0 then return end
    local gid = vehicleToGroup[vehicle_id]
    local g = gid and groups[gid]
    local peer = g and steamToPeer[g.owner_steam]
    local p = peer and players[peer]
    if p and p.pvp then p.lastVehicleHitMs = server.getTimeMillisec() end
end

-- Untracks a despawned vehicle body, deducting its cost/voxels from the group and cleaning up the group if it's now empty.
local function onVehicleDespawn_impl(vehicle_id, peer_id)
    local dp = players[peer_id]
    if dp then HTTP.event("vehicle", dp.steam_id, dp.name, "despawned vehicle " .. tostring(vehicle_id)) end
    local cargoOwner = CARGO.byVid[vehicle_id]
    if cargoOwner then
        CARGO.drop(cargoOwner, vehicle_id)
        local owner = steamToPeer[cargoOwner]
        if owner then say(owner, "One of your containers is gone (removed or destroyed), so that one won't pay.") end
        return
    end
    local group_id = vehicleToGroup[vehicle_id]
    if not group_id then return end
    dbgLog(4, "VEHICLE", "vehicle " .. vehicle_id .. " despawned (group " .. group_id .. ")")
    vehicleToGroup[vehicle_id] = nil
    pendingApply[vehicle_id] = nil
    local g = groups[group_id]
    if g and g.vehicles[vehicle_id] then
        g.cost = math.max(0, (g.cost or 0) - (vehicleCost[vehicle_id] or 0))
        g.voxels = math.max(0, (g.voxels or 0) - (vehicleVoxels[vehicle_id] or 0))
        g.vehicles[vehicle_id] = nil
        g.bodyCount = math.max(0, g.bodyCount - 1)
        if g.bodyCount == 0 then
            groups[group_id] = nil
            g_savedata.groups[group_id] = nil
            blockedGroups[group_id] = nil
            removeGroupMarker(group_id)
        else
            updateGroupMarker(group_id)
        end
    end
    vehicleCost[vehicle_id] = nil
    vehicleVoxels[vehicle_id] = nil
    spawnAnalysis[vehicle_id] = nil
end

-- Fully loaded callback: enforces "MADE BY" ownership tagging, updates lag-cost tracking, and applies hard
-- antilag limits only to groups this session watched spawn, since ?r/?f/?vtp, simulation range changes and
-- world loads all re-fire this callback on vehicles that already exist.
--
-- A body is measured once per session. getVehicleComponents builds a Lua table with every component
-- on the body, and this callback re-fires every time a body streams back into simulation range, so
-- re-measuring a large creation each time a player flew past it was a recurring spike of its own.
-- Size and authorship don't change while it exists; the first measurement is kept.
local function onVehicleLoad_impl(vehicle_id)
    local gid = vehicleToGroup[vehicle_id]
    if not gid then return end

    if blockedGroups[gid] then
        dbgLog(1, "CONFLICT", "vehicle " .. vehicle_id .. " loaded into already-blocked group " .. gid)
        server.despawnVehicleGroup(gid, true)
        return
    end

    pendingApply[vehicle_id] = true

    local g = groups[gid]
    if not g then return end

    local ownerPeer = steamToPeer[g.owner_steam]
    local ownerP = ownerPeer and players[ownerPeer]

    if vehicleCost[vehicle_id] == nil then
        local c, v, maker, mass
        local pre = spawnAnalysis[vehicle_id]
        if pre then
            spawnAnalysis[vehicle_id] = nil
            c, v, maker, mass = pre.cost, pre.voxels, pre.maker, pre.mass
        else
            c, v, maker, mass = analyzeVehicle(vehicle_id)
        end
        local free = workshopAllowed(g.owner_steam)
        local madeByTag = not free and maker and not MADE_BY_EXCEPTIONS[maker] and ownerP and
            maker ~= normalizeName(ownerP.name)
        -- Workshop authorship is a property of the spawned file, identical on every body, so one
        -- getVehicleData per group is enough.
        local isWorkshop = false
        if not free and g.freshSpawn and ownerP and not g.workshopChecked then
            g.workshopChecked = true
            isWorkshop = isWorkshopCreation(vehicle_id, g.owner_steam)
        end

        if isWorkshop or madeByTag then
            blockedGroups[gid] = true
            warnPlayer(ownerPeer, isWorkshop and "Workshop creation" or "Not your creation", "AntiWorkshop")
            dbgLog(2, "MODERATION", ownerP.name .. " " .. (isWorkshop and "workshop" or "made-by") ..
                " violation, group " .. gid .. " warned")
            return
        end

        g.cost = (g.cost or 0) + c
        g.voxels = (g.voxels or 0) + v
        vehicleCost[vehicle_id] = c
        vehicleVoxels[vehicle_id] = v
        dbgLog(4, "VEHICLE", "vehicle " .. vehicle_id .. " measured, cost " .. fmtCost(c) .. " voxels " .. v)
    end

    updateGroupMarker(gid)

    local ec = effectiveCost(gid)

    if CONFIG.SPAWN_POPUP and not g.announced then
        g.announced = true
        broadcastNotify("Vehicle Spawned",
            ownerName(g) .. " spawned vehicle #" .. gid ..
            "\nLag cost: " .. fmtCost(ec), "GREEN")
    end

    if not g.freshSpawn then return end
    local spawnTicks = TIMER.tickCount - (g.spawn_tick or TIMER.tickCount)
    if spawnTicks > CONFIG.LAG_SPAWN_GRACE_TICKS then
        g.freshSpawn = false
        return
    end
    if not CONFIG.ANTILAG_ENABLED then return end

    if g.voxels > CONFIG.MAX_BLOCKS_PER_GROUP then
        smiteHardLimit(gid, fmtCost(g.voxels) .. " blocks over the limit of " .. CONFIG.MAX_BLOCKS_PER_GROUP)
        return
    end
    if ec > CONFIG.LAG_MAX_COST then
        smiteHardLimit(gid, "lag cost " .. fmtCost(ec) .. " over the limit of " .. CONFIG.LAG_MAX_COST)
        return
    end
    -- The freeze this spawn put on the server: wall time since the spawn minus what the ticks that
    -- ran in between normally cost. A creation that streams in over many healthy ticks scores ~0
    -- however long it takes; one that blocks the server scores the length of the block, even when
    -- that block is longer than the grace window (which wall-clock grace used to let slip through).
    local elapsedMs = server.getTimeMillisec() - (g.spawn_ms or 0)
    local stallSec = (elapsedMs - spawnTicks * (g.baseFrameMs or (1000 / 60))) / 1000
    if stallSec > CONFIG.ANTILAG_MAX_SPAWN_TIME_SEC then
        smiteHardLimit(gid, "loading it froze the server for " .. string.format("%.1f", stallSec) ..
            "s, over the " .. CONFIG.ANTILAG_MAX_SPAWN_TIME_SEC .. "s limit")
        return
    end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- CHAT (profanity ban, rank-tagged rebroadcast)
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- Auto-bans a player whose chat message contains a slur, otherwise records the message
-- with a [Rank] tag for the chat redraw and relays it to Discord. The engine always
-- prints its own untagged copy first and no addon can suppress that, so the redraw in
-- onTick scrolls it out of view rather than replacing it.
local function onChatMessage_impl(peer_id, sender_name, message)
    local p = players[peer_id]

    if CONFIG.PROFANITY_BAN and containsSlur(message) then
        broadcast("[MODERATION]", sender_name .. " was banned for using a slur. That's not okay here.")
        dbgLog(2, "MODERATION", sender_name .. " auto-banned for prohibited language: " .. message)
        if p then
            destroyAllGroupsOf(p.steam_id)
            bannedSet[p.steam_id] = true
            HTTP.moderation("ban", p.steam_id, "prohibited language", "auto")
        end
        safeServer("kickPlayer", peer_id)
        return
    end

    if CONFIG.CHAT_TAGS_ENABLED then
        logChat(chatRankTag(p) .. " " .. sender_name, message)
        LAG.chatRedraw = true
    end

    -- Relayed to Discord through PolarManager (which scans it first), unless muted there.
    local text = HTTP.clean(message, CONFIG.HTTP_MAX_MSG_LEN)
    if p and text:match("%S") and not HTTP.muted(p.steam_id) then
        queueHttpEvent("chat", { "steam_id", p.steam_id, "name", HTTP.name(sender_name), "text", text })
    end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- ROOT ACCESS SYSTEM
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━

local function rootSay(peer_id, msg)
    announceTo("[ROOT]", msg, peer_id)
end

-- Splits any tokens after the third root command argument out of the raw chat message, for variadic root commands.
local function rootExtraArgs(full_message, arg3)
    local extra = {}
    if type(full_message) == "string" and arg3 ~= nil then
        local tokens = {}
        for tok in full_message:gmatch("%S+") do tokens[#tokens + 1] = tok end
        for i = 4, #tokens do
            if tokens[i] == tostring(arg3) then
                for j = i + 1, #tokens do extra[#extra + 1] = tokens[j] end
                break
            end
        end
    end
    return extra
end

-- Runs any ordinary command with every permission and rank check skipped. Arguments are
-- re-read from the raw message so the inner command still gets its own three slots
-- instead of losing one to "?root".
function runAsRoot(peer_id, p, full_message, sub)
    local tokens = {}
    for tok in tostring(full_message or ""):gmatch("%S+") do tokens[#tokens + 1] = tok end

    local inner = tokens[2] and tostring(tokens[2]):lower() or ("?" .. tostring(sub))
    if inner:sub(1, 1) ~= "?" then inner = "?" .. inner end
    if not KNOWN_CMDS[inner] then
        rootSay(peer_id, tostring(inner) .. " is neither a root command nor a normal command. " ..
            "Type ?root help for the root list, or ?help for the normal one.")
        return
    end

    local rest = {}
    for i = 3, #tokens do rest[#rest + 1] = tokens[i] end
    local innerFull = inner
    for i = 1, #rest do innerFull = innerFull .. " " .. rest[i] end

    local savedAdmin, savedBypass = p.is_admin, p.rootBypass
    p.rootBypass = true
    dbgLog(2, "ROOT", p.name .. " ran " .. innerFull .. " as root (checks skipped)")
    onCustomCommand(innerFull, peer_id, true, true, inner, rest[1], rest[2], rest[3])
    p.rootBypass = savedBypass
    p.is_admin = savedAdmin
end

-- Resolves a raw root command argument to a tracked player record and peer_id, erroring to the caller if invalid.
local function rootPlayer(caller, rawId)
    local id = tonumber(rawId)
    local tp = id and players[id]
    if not tp then
        rootSay(caller, "No such peer: " .. tostring(rawId))
        return nil
    end
    return tp, id
end

-- Resolves a raw root command argument to a tracked vehicle group, erroring to the caller if invalid.
local function rootGroup(caller, rawId)
    local id = tonumber(rawId)
    local g = id and groups[id]
    if not g then
        rootSay(caller, "No such tracked group: " .. tostring(rawId))
        return nil
    end
    return g, id
end

local rootCommands = {
    -- Teleports a peer to the caller's current position. No bounds check on the destination (root
    -- is trusted to know what it's doing there), but the target peer itself is validated -- an
    -- unchecked tonumber(a[1]) feeding straight into setPlayerPos on a bad id previously failed
    -- silently instead of telling the caller what went wrong.
    ["tphere"] = function(caller, a)
        local _, target = rootPlayer(caller, a[1])
        if not target then return end
        local m, ok = server.getPlayerPos(caller)
        if not ok or not m then
            rootSay(caller, "Couldn't get your own position.")
            return
        end
        server.setPlayerPos(target, m)
        rootSay(caller, "tphere -> peer " .. target)
    end,
    -- Teleports the caller to another peer's current position.
    ["goto"] = function(caller, a)
        local _, target = rootPlayer(caller, a[1])
        if not target then return end
        local m, ok = server.getPlayerPos(target)
        if not ok or not m then
            rootSay(caller, "Couldn't get that peer's position.")
            return
        end
        server.setPlayerPos(caller, m)
        rootSay(caller, "goto -> peer " .. target)
    end,
    -- Kills a peer's character directly, no confirmation or logging.
    ["kill"] = function(caller, a)
        local _, target = rootPlayer(caller, a[1])
        if not target then return end
        local charId, ok = server.getPlayerCharacterID(target)
        if not ok or not charId then
            rootSay(caller, "Couldn't find that peer's character.")
            return
        end
        allowDeath(target, charId)
        server.killCharacter(charId)
        rootSay(caller, "killed peer " .. target)
    end,
    -- Revives and fully heals a peer's character regardless of their PvP setting.
    ["heal"] = function(caller, a)
        local _, target = rootPlayer(caller, a[1])
        if not target then return end
        local charId, ok = server.getPlayerCharacterID(target)
        if not ok or not charId then
            rootSay(caller, "Couldn't find that peer's character.")
            return
        end
        players[target].deathChar = nil
        server.reviveCharacter(charId)
        server.setCharacterData(charId, 100, true, false)
        rootSay(caller, "healed peer " .. target)
    end,
    -- Sets a peer's HP to a huge value as a crude god-mode.
    ["god"] = function(caller, a)
        local _, target = rootPlayer(caller, a[1])
        if not target then return end
        local charId, ok = server.getPlayerCharacterID(target)
        if not ok or not charId then
            rootSay(caller, "Couldn't find that peer's character.")
            return
        end
        server.setCharacterData(charId, 999999, true, false)
        rootSay(caller, "god (hp 999999) -> peer " .. target)
    end,
    -- Sets a peer's HP to any raw value, no 0-100 clamp.
    ["sethp"] = function(caller, a)
        local _, target = rootPlayer(caller, a[1])
        if not target then return end
        local hp = tonumber(a[2])
        if not hp then
            rootSay(caller, "sethp needs a numeric hp value.")
            return
        end
        local charId, ok = server.getPlayerCharacterID(target)
        if not ok or not charId then
            rootSay(caller, "Couldn't find that peer's character.")
            return
        end
        server.setCharacterData(charId, hp, true, false)
        rootSay(caller, "sethp " .. hp .. " -> peer " .. target)
    end,
    -- Force-sets a peer's authed flag and syncs it directly to the server auth API.
    ["forceauth"] = function(caller, a)
        local tp, target = rootPlayer(caller, a[1])
        if not tp then return end
        local on = a[2] == "1"
        tp.authed = on
        if on then server.addAuth(target) else server.removeAuth(target) end
        rootSay(caller, "forceauth " .. tostring(on) .. " -> peer " .. tostring(target))
    end,
    -- Force-sets a peer's admin flag; setting it false does not revoke server-side admin.
    ["forceadmin"] = function(caller, a)
        local tp, target = rootPlayer(caller, a[1])
        if not tp then return end
        tp.is_admin = a[2] == "1"
        safeServer("addAdmin", target)
        rootSay(caller, "forceadmin " .. tostring(tp.is_admin) .. " -> peer " .. tostring(target))
    end,
    -- Force-sets a peer's revoked flag directly, bypassing the normal warn/kick flow.
    ["forcerevoked"] = function(caller, a)
        local tp = rootPlayer(caller, a[1])
        if not tp then return end
        tp.revoked = a[2] == "1"
        g_savedata.revoked[tp.steam_id] = tp.revoked or nil
        rootSay(caller, "forcerevoked " .. tostring(tp.revoked) .. " -> peer " .. tostring(a[1]))
    end,
    -- Force-sets a peer's PvP toggle and requeues their vehicles for the setting to take effect.
    ["setpvp"] = function(caller, a)
        local tp = rootPlayer(caller, a[1])
        if not tp then return end
        tp.pvp = a[2] == "1"
        queueApplyAllOf(tp.steam_id)
        rootSay(caller, "setpvp " .. tostring(tp.pvp) .. " -> peer " .. tostring(a[1]))
    end,
    -- Force-sets a peer's hidden flag and refreshes their and their vehicles' map markers.
    ["sethidden"] = function(caller, a)
        local tp, target = rootPlayer(caller, a[1])
        if not tp then return end
        tp.hidden = a[2] == "1"
        updatePlayerMarker(target)
        local owned = groupsOwnedBy(tp.steam_id)
        for i = 1, #owned do updateGroupMarker(owned[i]) end
        rootSay(caller, "sethidden " .. tostring(tp.hidden) .. " -> peer " .. tostring(target))
    end,
    -- Force-sets a peer's debug log verbosity level, unclamped.
    ["setdbg"] = function(caller, a)
        local tp = rootPlayer(caller, a[1])
        if not tp then return end
        tp.dbgLevel = tonumber(a[2])
        rootSay(caller, "setdbg " .. tostring(tp.dbgLevel) .. " -> peer " .. tostring(a[1]))
    end,
    -- Directly overwrites a peer's wallet balance, bypassing setBalance's clamp to zero.
    ["setbalance"] = function(caller, a)
        local tp = rootPlayer(caller, a[1])
        if not tp then return end
        g_savedata.wallet = g_savedata.wallet or {}
        g_savedata.wallet[tp.steam_id] = tonumber(a[2])
        rootSay(caller, "setbalance " .. tostring(a[2]) .. " -> peer " .. tostring(a[1]))
    end,
    -- Directly adjusts a peer's wallet balance by a delta, bypassing addBalance's clamp to zero.
    ["addbalance"] = function(caller, a)
        local tp = rootPlayer(caller, a[1])
        if not tp then return end
        g_savedata.wallet = g_savedata.wallet or {}
        g_savedata.wallet[tp.steam_id] = (g_savedata.wallet[tp.steam_id] or 0) + tonumber(a[2])
        rootSay(caller, "addbalance " .. tostring(a[2]) .. " -> peer " .. tostring(a[1]) ..
            " (new: " .. tostring(g_savedata.wallet[tp.steam_id]) .. ")")
    end,
    -- Prints a peer's full in-memory player state record for debugging.
    ["dumpplayer"] = function(caller, a)
        local tp = rootPlayer(caller, a[1])
        if not tp then return end
        rootSay(caller, "peer " .. tostring(a[1]) .. " dump:\n" ..
            "steam_id=" .. tostring(tp.steam_id) .. " name=" .. tostring(tp.name) ..
            " is_admin=" .. tostring(tp.is_admin) .. " authed=" .. tostring(tp.authed) ..
            " revoked=" .. tostring(tp.revoked) .. "\n" ..
            "ui=" .. tostring(tp.ui) .. " pvp=" .. tostring(tp.pvp) ..
            " antisteal=" .. tostring(tp.antisteal) .. " hidden=" .. tostring(tp.hidden) ..
            " limit=" .. tostring(tp.limit) .. "\n" ..
            "dbgLevel=" .. tostring(tp.dbgLevel) .. " speed=" .. tostring(tp.speed) ..
            " alt=" .. tostring(tp.alt) .. " lastCargoMs=" .. tostring(tp.lastCargoMs))
    end,

    -- Teleports a vehicle group to the caller's position, no tracking-state sync.
    ["vtphere"] = function(caller, a)
        local m, ok = server.getPlayerPos(caller)
        if not ok or not m then
            rootSay(caller, "Couldn't get your own position.")
            return
        end
        server.setGroupPosSafe(tonumber(a[1]), m)
        rootSay(caller, "vtphere -> group " .. tostring(a[1]))
    end,
    -- Teleports a vehicle group to arbitrary raw world coordinates.
    ["vteleport"] = function(caller, a)
        server.setGroupPosSafe(tonumber(a[1]), matrix.translation(tonumber(a[2]), tonumber(a[3]), tonumber(a[4])))
        rootSay(caller, "vteleport group " .. tostring(a[1]) .. " -> " .. tostring(a[2]) .. "," ..
            tostring(a[3]) .. "," .. tostring(a[4]))
    end,
    -- Despawns a vehicle group directly through the server API, bypassing destroyGroup's tracking cleanup.
    ["vdespawn"] = function(caller, a)
        server.despawnVehicleGroup(tonumber(a[1]), true)
        rootSay(caller, "despawned group " .. tostring(a[1]))
    end,
    -- Directly sets a single vehicle's invulnerability flag, independent of the owner's PvP setting.
    ["vinv"] = function(caller, a)
        server.setVehicleInvulnerable(tonumber(a[1]), a[2] == "1")
        rootSay(caller, "vehicle " .. tostring(a[1]) .. " invulnerable=" .. tostring(a[2] == "1"))
    end,
    -- Sets a fluid level directly in one of a vehicle's tanks by name.
    ["settank"] = function(caller, a)
        server.setVehicleTank(tonumber(a[1]), a[2], tonumber(a[3]), tonumber(a[4]))
        rootSay(caller, "settank v" .. tostring(a[1]) .. " " .. tostring(a[2]) .. "=" .. tostring(a[3]) ..
            " fluid " .. tostring(a[4]))
    end,
    -- Directly overwrites a tracked group's lag cost value, bypassing analyzeVehicle.
    ["vcost"] = function(caller, a)
        local g = rootGroup(caller, a[1])
        if not g then return end
        g.cost = tonumber(a[2])
        rootSay(caller, "vcost group " .. tostring(a[1]) .. " = " .. tostring(g.cost))
    end,
    -- Directly toggles a group id's blocked flag, without requiring the group to currently exist.
    ["vblock"] = function(caller, a)
        local gid = tonumber(a[1])
        if a[2] == "1" then blockedGroups[gid] = true else blockedGroups[gid] = nil end
        rootSay(caller, "vblock group " .. tostring(gid) .. " = " .. tostring(a[2] == "1"))
    end,
    -- Reassigns a tracked group's owner_steam without touching vehicle settings, which only reapply on the next queue pass.
    ["chown"] = function(caller, a)
        local g = rootGroup(caller, a[1])
        if not g then return end
        local tp = rootPlayer(caller, a[2])
        if not tp then return end
        g.owner_steam = tp.steam_id
        rootSay(caller, "chown group " .. tostring(a[1]) .. " -> peer " .. tostring(a[2]) .. " (" .. tp.name .. ")")
    end,
    -- Directly sets antisteal/invulnerability on every vehicle in a group, bypassing owner preferences.
    ["chmod"] = function(caller, a)
        local g = rootGroup(caller, a[1])
        if not g then return end
        local antisteal, invuln = a[2] == "1", a[3] == "1"
        for vehicle_id in pairs(g.vehicles) do
            server.setVehicleEditable(vehicle_id, not antisteal)
            server.setVehicleInvulnerable(vehicle_id, invuln)
        end
        rootSay(caller, "chmod group " .. tostring(a[1]) .. " antisteal=" .. tostring(antisteal) ..
            " invulnerable=" .. tostring(invuln))
    end,
    -- Cancels any pending countdown and immediately destroys a group.
    ["forcecull"] = function(caller, a)
        local gid = tonumber(a[1])
        pendingDestroy[gid] = nil
        destroyGroup(gid)
        rootSay(caller, "forcecull group " .. tostring(gid))
    end,
    -- Prints a tracked group's full state (owner, cost, voxels, blocked/pending flags) for debugging.
    ["dumpgroup"] = function(caller, a)
        local g = rootGroup(caller, a[1])
        if not g then return end
        local n = 0
        for _ in pairs(g.vehicles) do n = n + 1 end
        rootSay(caller, "group " .. tostring(a[1]) .. " dump:\n" ..
            "owner_steam=" .. tostring(g.owner_steam) .. " bodyCount=" .. tostring(g.bodyCount) ..
            " (counted " .. n .. ")\n" ..
            "cost=" .. tostring(g.cost) .. " voxels=" .. tostring(g.voxels) ..
            " announced=" .. tostring(g.announced) .. " spawn_tick=" .. tostring(g.spawn_tick) ..
            " spawn_ms=" .. tostring(g.spawn_ms) .. "\n" ..
            "blocked=" .. tostring(blockedGroups[tonumber(a[1])] == true) ..
            " pendingDestroy=" .. tostring(pendingDestroy[tonumber(a[1])] ~= nil))
    end,

    -- Holds the TPS reading at a fixed value for testing until "forcetps off". Every TPS window
    -- reports the forced value instead of the measured one, as a normal (non-hitch) window, so
    -- both antilag tiers react exactly as they would to real sustained lag.
    ["forcetps"] = function(caller, a)
        local raw = tostring(a[1]):lower()
        if raw == "off" then
            LAG.forcedTps = nil
            rootSay(caller, "forcetps off, back to measured TPS")
            return
        end
        local n = tonumber(raw)
        if not n or n ~= n or n < 0 or n == math.huge then
            rootSay(caller, "forcetps needs a number >= 0, or off.")
            return
        end
        LAG.forcedTps = n
        TIMER.tpsNow = n
        rootSay(caller, "TPS held at " .. n .. " until ?root forcetps off")
    end,
    -- Overrides the normal-tier antilag TPS threshold, unclamped.
    ["antinormaltps"] = function(caller, a)
        TIMER.antilagNormalTps = tonumber(a[1])
        rootSay(caller, "antilagNormalTps = " .. tostring(TIMER.antilagNormalTps) .. " (unclamped)")
    end,
    -- Overrides the critical-tier antilag TPS threshold in CONFIG directly.
    ["anticrittps"] = function(caller, a)
        CONFIG.ANTILAG_CRITICAL_TPS = tonumber(a[1])
        rootSay(caller, "CONFIG.ANTILAG_CRITICAL_TPS = " .. tostring(CONFIG.ANTILAG_CRITICAL_TPS))
    end,
    -- Overrides the hard lag-cost limit used for spawn-time antilag smites.
    ["maxlagcost"] = function(caller, a)
        CONFIG.LAG_MAX_COST = tonumber(a[1])
        rootSay(caller, "CONFIG.LAG_MAX_COST = " .. tostring(CONFIG.LAG_MAX_COST))
    end,
    -- Overrides the max seconds a group may take to finish loading before a spawn-time smite.
    ["maxspawntime"] = function(caller, a)
        CONFIG.ANTILAG_MAX_SPAWN_TIME_SEC = tonumber(a[1])
        rootSay(caller, "CONFIG.ANTILAG_MAX_SPAWN_TIME_SEC = " .. tostring(CONFIG.ANTILAG_MAX_SPAWN_TIME_SEC))
    end,
    -- Overrides how many seconds critical-tier TPS must sustain before a full antilag cull fires.
    ["anticritsustain"] = function(caller, a)
        CONFIG.ANTILAG_CRITICAL_SUSTAIN_SEC = tonumber(a[1])
        rootSay(caller, "CONFIG.ANTILAG_CRITICAL_SUSTAIN_SEC = " .. tostring(CONFIG.ANTILAG_CRITICAL_SUSTAIN_SEC))
    end,
    -- Clears all pending destroys and blocked groups and hides both global antilag panels for everyone.
    ["resetantilag"] = function(caller, a)
        for gid in pairs(pendingDestroy) do pendingDestroy[gid] = nil end
        for gid in pairs(blockedGroups) do blockedGroups[gid] = nil end
        TIMER.criticalWasHealthy = true
        TIMER.antilagNormalUiShown = false
        TIMER.antilagCriticalUiShown = false
        LAG.forcedTps, LAG.verify, LAG.critQueue = nil, nil, nil
        LAG.backoffUntilMs, LAG.ineffective, LAG.slowWindows = 0, 0, 0
        LAG.critBackoffUntilMs, LAG.uselessTps = 0, nil
        for peer_id in pairs(players) do
            server.removePopup(peer_id, UI.ANTILAG_NORMAL)
            server.removePopup(peer_id, UI.ANTILAG_CRITICAL)
        end
        rootSay(caller, "antilag runtime state fully reset (pendingDestroy, blockedGroups, both global panels)")
    end,

    -- Repositions one of the named UI panels (main/center/antilagnormal/antilagcritical) at runtime.
    ["uimove"] = function(caller, a)
        local panel, x, y = a[1], tonumber(a[2]), tonumber(a[3])
        if panel == "main" then
            UI.X_MAIN, UI.Y_MAIN = x, y
        elseif panel == "center" then
            UI.X_CENTER, UI.Y_CENTER = x, y
        elseif panel == "antilagnormal" then
            UI.X_ANTILAG_NORMAL, UI.Y_ANTILAG_NORMAL = x, y
        elseif panel == "antilagcritical" then
            UI.X_ANTILAG_CRITICAL, UI.Y_ANTILAG_CRITICAL = x, y
        else
            rootSay(caller, "Unknown panel \"" .. tostring(panel) ..
                "\". Valid: main, center, antilagnormal, antilagcritical.")
            return
        end
        rootSay(caller, "uimove " .. panel .. " -> " .. tostring(x) .. "," .. tostring(y))
    end,
    -- Shows an arbitrary raw popup screen to any peer at any UI id, no bounds checks.
    ["uishow"] = function(caller, a)
        local target, ui_id, x, y = tonumber(a[1]), tonumber(a[2]), tonumber(a[3]), tonumber(a[4])
        local text = ""
        for i = 5, #a do text = text .. (i > 5 and " " or "") .. tostring(a[i]) end
        server.setPopupScreen(target, ui_id, "Root", true, text, x, y)
        rootSay(caller, "uishow ui_id " .. tostring(ui_id) .. " -> peer " .. tostring(target) ..
            " @ " .. tostring(x) .. "," .. tostring(y))
    end,
    -- Removes an arbitrary popup screen from any peer by UI id.
    ["uihide"] = function(caller, a)
        server.removePopup(tonumber(a[1]), tonumber(a[2]))
        rootSay(caller, "uihide ui_id " .. tostring(a[2]) .. " -> peer " .. tostring(a[1]))
    end,
    -- Prints the current UI id and position of every fixed panel.
    ["uidump"] = function(caller, a)
        rootSay(caller,
            "main=" .. UI.MAIN .. " @ " .. UI.X_MAIN .. "," .. UI.Y_MAIN .. "\n" ..
            "center=" .. UI.CENTER .. " @ " .. UI.X_CENTER .. "," .. UI.Y_CENTER .. "\n" ..
            "antilagnormal=" ..
            UI.ANTILAG_NORMAL .. " @ " .. UI.X_ANTILAG_NORMAL .. "," .. UI.Y_ANTILAG_NORMAL .. "\n" ..
            "antilagcritical=" .. UI.ANTILAG_CRITICAL .. " @ " .. UI.X_ANTILAG_CRITICAL .. "," .. UI.Y_ANTILAG_CRITICAL)
    end,

    -- Sets an arbitrary CONFIG key to a value parsed as bool/number/string, no key whitelist or type validation.
    -- Only existing keys, and only with a value of the same type: the rest of the script does
    -- arithmetic and comparisons on these every tick, so a typo'd type is a session-ending error.
    ["cfgset"] = function(caller, a)
        local key, raw = a[1], a[2]
        local cur = CONFIG[key]
        local val
        if cur == nil or type(cur) == "table" then
            rootSay(caller, "CONFIG." .. tostring(key) .. " doesn't exist or isn't a plain value. Use cfgget to check the name.")
            return
        elseif type(cur) == "boolean" then
            if raw ~= "true" and raw ~= "false" then
                rootSay(caller, "CONFIG." .. key .. " is a boolean, use true or false.")
                return
            end
            val = raw == "true"
        elseif type(cur) == "number" then
            val = tonumber(raw)
            if not val or val ~= val or val == math.huge or val == -math.huge then
                rootSay(caller, "CONFIG." .. key .. " is a number, \"" .. tostring(raw) .. "\" isn't one.")
                return
            end
        else
            val = raw
        end
        CONFIG[key] = val
        rootSay(caller, "CONFIG." .. tostring(key) .. " = " .. tostring(val))
    end,
    -- Prints the current value of an arbitrary CONFIG key.
    ["cfgget"] = function(caller, a)
        rootSay(caller, "CONFIG." .. tostring(a[1]) .. " = " .. tostring(CONFIG[a[1]]))
    end,

    -- Spawns a single explosion at raw coordinates with a raw magnitude.
    ["explode"] = function(caller, a)
        server.spawnExplosion(matrix.translation(tonumber(a[1]), tonumber(a[2]), tonumber(a[3])), tonumber(a[4]))
        rootSay(caller, "explode @ " .. tostring(a[1]) .. "," .. tostring(a[2]) .. "," .. tostring(a[3]) ..
            " mag " .. tostring(a[4]))
    end,
    -- Despawns every vehicle server-wide, not just tracked ones.
    ["clean"] = function(caller, a)
        server.cleanVehicles()
        rootSay(caller, "cleanVehicles(), every vehicle server-wide despawned")
    end,
    -- Overrides the global vehicle limit directly, unclamped by CONFIG.MAX_LIMIT.
    ["setlimit"] = function(caller, a)
        globalLimit = tonumber(a[1])
        g_savedata.globalLimit = globalLimit
        rootSay(caller, "globalLimit = " .. tostring(globalLimit) .. " (unclamped)")
    end,
    -- Broadcasts arbitrary raw text to everyone under the [ROOT] tag.
    ["announce"] = function(caller, a)
        broadcast("[ROOT]", table.concat(a, " "))
    end,
    -- Re-seeds Lua's RNG from the current server time.
    ["reseed"] = function(caller, a)
        math.randomseed(server.getTimeMillisec())
        rootSay(caller, "RNG re-seeded")
    end,
    -- Prints a global state snapshot: player/group/vehicle counts, antilag queues, TPS, and active root sessions.
    ["dump"] = function(caller, a)
        local playerCount, groupCount, vehicleCount, pendingCount, blockedCount = 0, 0, 0, 0, 0
        for _ in pairs(players) do playerCount = playerCount + 1 end
        for _, g in pairs(groups) do
            groupCount = groupCount + 1
            vehicleCount = vehicleCount + (g.bodyCount or 0)
        end
        for _ in pairs(pendingDestroy) do pendingCount = pendingCount + 1 end
        for _ in pairs(blockedGroups) do blockedCount = blockedCount + 1 end
        rootSay(caller,
            "players=" .. playerCount .. " groups=" .. groupCount .. " vehicles=" .. vehicleCount .. "\n" ..
            "pendingDestroy=" .. pendingCount .. " blockedGroups=" .. blockedCount .. "\n" ..
            "tpsNow=" .. string.format("%.1f", TIMER.tpsNow) .. " tpsAvg=" .. string.format("%.1f", TIMER.tpsAvg) ..
            " globalLimit=" .. tostring(globalLimit) .. "\n" ..
            "uptime=" .. fmtHMSShort((server.getTimeMillisec() - TIMER.startMs) / 1000))
    end,

    -- Grants a steam id permanent owner rank in CONFIG, persisting only for this session (not saved).
    ["addowner"] = function(caller, a)
        CONFIG.OWNERS[tostring(a[1])] = true
        rootSay(caller, "OWNERS += " .. tostring(a[1]))
    end,
    -- Revokes a steam id's owner rank from CONFIG for this session only.
    ["removeowner"] = function(caller, a)
        CONFIG.OWNERS[tostring(a[1])] = nil
        rootSay(caller, "OWNERS -= " .. tostring(a[1]))
    end,
    -- Grants a steam id CONFIG-level admin rank for this session only, does not touch server.addAdmin.
    ["addadmin"] = function(caller, a)
        CONFIG.ADMINS[tostring(a[1])] = true
        rootSay(caller, "ADMINS += " .. tostring(a[1]))
    end,
    -- Revokes a steam id's CONFIG-level admin rank for this session only.
    ["removeadmin"] = function(caller, a)
        CONFIG.ADMINS[tostring(a[1])] = nil
        rootSay(caller, "ADMINS -= " .. tostring(a[1]))
    end,
}

local ROOT_COMMAND_ORDER = {
    "tphere", "goto", "kill", "heal", "god", "sethp", "forceauth", "forceadmin", "forcerevoked",
    "setpvp", "sethidden", "setdbg", "setbalance", "addbalance", "dumpplayer",
    "vtphere", "vteleport", "vdespawn", "vinv", "settank", "vcost", "vblock", "chown", "chmod",
    "forcecull", "dumpgroup",
    "forcetps", "antinormaltps", "maxlagcost", "maxspawntime", "anticrittps", "anticritsustain", "resetantilag",
    "uimove", "uishow", "uihide", "uidump",
    "cfgset", "cfgget",
    "explode", "clean", "setlimit", "announce", "reseed", "dump",
    "addowner", "removeowner", "addadmin", "removeadmin",
}

local ROOT_MIN_ARGS = {
    tphere = 1,
    ["goto"] = 1,
    kill = 1,
    heal = 1,
    god = 1,
    sethp = 2,
    forceauth = 2,
    forceadmin = 2,
    forcerevoked = 2,
    setpvp = 2,
    sethidden = 2,
    setdbg = 2,
    setbalance = 2,
    addbalance = 2,
    dumpplayer = 1,
    vtphere = 1,
    vteleport = 4,
    vdespawn = 1,
    vinv = 2,
    settank = 4,
    vcost = 2,
    vblock = 2,
    chown = 2,
    chmod = 3,
    forcecull = 1,
    dumpgroup = 1,
    forcetps = 1,
    antinormaltps = 1,
    maxlagcost = 1,
    maxspawntime = 1,
    anticrittps = 1,
    anticritsustain = 1,
    resetantilag = 0,
    uimove = 3,
    uishow = 4,
    uihide = 2,
    uidump = 0,
    cfgset = 2,
    cfgget = 1,
    explode = 4,
    clean = 0,
    setlimit = 1,
    announce = 1,
    reseed = 0,
    dump = 0,
    addowner = 1,
    removeowner = 1,
    addadmin = 1,
    removeadmin = 1,
}

-- Argument positions that must parse as a finite number, checked once in the dispatcher before any
-- root command runs. Root skips permission checks, not input checks: "?root forcetps abc" used to
-- store nil as the live TPS, the next tick did arithmetic on it, and that single error stopped the
-- whole addon until ?reload_scripts.
local ROOT_NUMERIC = {
    tphere = { 1 }, ["goto"] = { 1 }, kill = { 1 }, heal = { 1 }, god = { 1 }, sethp = { 1, 2 },
    forceauth = { 1 }, forceadmin = { 1 }, forcerevoked = { 1 }, setpvp = { 1 }, sethidden = { 1 },
    setdbg = { 1, 2 }, setbalance = { 1, 2 }, addbalance = { 1, 2 }, dumpplayer = { 1 },
    vtphere = { 1 }, vteleport = { 1, 2, 3, 4 }, vdespawn = { 1 }, vinv = { 1 }, settank = { 1, 3, 4 },
    vcost = { 1, 2 }, vblock = { 1 }, chown = { 1, 2 }, chmod = { 1 }, forcecull = { 1 }, dumpgroup = { 1 },
    antinormaltps = { 1 }, maxlagcost = { 1 }, maxspawntime = { 1 }, anticrittps = { 1 },
    anticritsustain = { 1 }, uimove = { 2, 3 }, uishow = { 1, 2, 3, 4 }, uihide = { 1, 2 },
    explode = { 1, 2, 3, 4 }, setlimit = { 1 },
}

local ROOT_MAN = {
    ["tphere"] = {
        syntax = "?root tphere <peer_id>",
        description = "Teleports the named player to YOUR current position.",
        whenToUse = "Pulling a test account to you quickly, or recovering a player stuck somewhere.",
        examples = { "?root tphere 3" },
    },
    ["goto"] = {
        syntax = "?root goto <peer_id>",
        description = "Teleports YOU to the named player's current position. Reverse of tphere.",
        whenToUse = "Jumping to wherever a player/bug report is happening without asking them to move.",
        examples = { "?root goto 3" },
    },
    ["kill"] = {
        syntax = "?root kill <peer_id>",
        description = "Kills the named player's character outright. No confirmation, no PvP-off protection.",
        whenToUse = "Testing death/revive flows, or resetting a stuck character state.",
        examples = { "?root kill 3" },
    },
    ["heal"] = {
        syntax = "?root heal <peer_id>",
        description = "Revives (if dead/incapacitated) and fully heals the named player to 100 HP.",
        whenToUse = "Undoing a root kill/sethp test, or helping a stuck player without touching their PvP setting.",
        examples = { "?root heal 3" },
    },
    ["god"] = {
        syntax = "?root god <peer_id>",
        description = "Sets HP to 999999, effectively unkillable by any normal damage source.",
        whenToUse = "Testing damage-heavy scenarios (nukes, falls, combat) without dying mid-test.",
        variants = "For a specific HP value instead of the god-mode default, use sethp.",
        examples = { "?root god 3" },
    },
    ["sethp"] = {
        syntax = "?root sethp <peer_id> <hp>",
        description = "Sets HP to any raw value, no 0-100 clamp. Negative or huge values are passed straight through.",
        whenToUse =
        "Precisely testing low-HP UI/behavior (e.g. sethp 3 5 to see the near-death state) without relying on combat.",
        examples = { "?root sethp 3 1", "?root sethp 3 100000" },
    },
    ["forceauth"] = {
        syntax = "?root forceauth <peer_id> <0|1>",
        description =
        "Directly sets p.authed and calls the matching engine addAuth/removeAuth, bypasses every ?noworkshop/?auth rule (revoked state, already-authed guard).",
        whenToUse =
        "Testing authed-tier commands on a throwaway account without running the real entry flow, or force-fixing a desynced auth state.",
        variants =
        "Does NOT touch p.revoked, pair with forcerevoked if you also need to flip which of ?noworkshop/?auth would normally apply.",
        examples = { "?root forceauth 3 1", "?root forceauth 3 0" },
    },
    ["forceadmin"] = {
        syntax = "?root forceadmin <peer_id> <0|1>",
        description =
        "Directly sets p.is_admin and calls the engine addAdmin, bypasses the OWNERS/ADMINS/HTTP adminSet checks entirely.",
        whenToUse = "Testing admin-tier commands on an account not on any hardcoded/HTTP list.",
        examples = { "?root forceadmin 3 1" },
    },
    ["forcerevoked"] = {
        syntax = "?root forcerevoked <peer_id> <0|1>",
        description =
        "Directly sets p.revoked, which decides whether that player needs ?noworkshop (0) or ?auth (1) to re-enter.",
        whenToUse =
        "Testing the ?noworkshop/?auth mutual-exclusion error paths without actually running ?revoke or warning the player.",
        examples = { "?root forcerevoked 3 1" },
    },
    ["setpvp"] = {
        syntax = "?root setpvp <peer_id> <0|1>",
        description =
        "Directly sets p.pvp and re-queues vehicle settings. Unlike the real ?pvp command, this does NOT write to g_savedata, it does not persist across reload/reconnect.",
        whenToUse =
        "Quickly testing PvP-on/off behavior on someone else's account, or a temporary override you don't want saved.",
        examples = { "?root setpvp 3 1" },
    },
    ["sethidden"] = {
        syntax = "?root sethidden <peer_id> <0|1>",
        description = "Directly sets p.hidden and refreshes that player's and their vehicles' map markers.",
        whenToUse = "Testing the ?hide map-visibility behavior on another account.",
        examples = { "?root sethidden 3 1" },
    },
    ["setdbg"] = {
        syntax = "?root setdbg <peer_id> <0-5>",
        description =
        "Sets ANY peer's debug-stream level, not just an admin's own (the real ?dbg only ever affects the caller).",
        whenToUse =
        "Turning on a live debug stream for a non-admin test account, or forcing an admin's stream on/off remotely.",
        examples = { "?root setdbg 3 5" },
    },
    ["setbalance"] = {
        syntax = "?root setbalance <peer_id> <amount>",
        description = "Directly overwrites g_savedata.wallet for that player's steam_id. No clamp, can be set negative.",
        whenToUse =
        "Setting up a specific economy test state (e.g. exactly enough for one ?tool purchase, or a negative balance to see how the rest of the economy reacts).",
        examples = { "?root setbalance 3 1000", "?root setbalance 3 -50" },
    },
    ["addbalance"] = {
        syntax = "?root addbalance <peer_id> <amount>",
        description =
        "Adds a raw delta to that player's wallet. No clamp, a negative amount can push the balance below zero.",
        whenToUse = "Nudging a balance up/down mid-test without recalculating the absolute target for setbalance.",
        examples = { "?root addbalance 3 500", "?root addbalance 3 -500" },
    },
    ["dumpplayer"] = {
        syntax = "?root dumpplayer <peer_id>",
        description =
        "Prints that peer's entire in-memory player record: steam_id, name, is_admin, authed, revoked, ui, pvp, antisteal, hidden, limit, dbgLevel, speed, alt, lastCargoMs.",
        whenToUse =
        "First command to run when a player's behavior doesn't match what you expect, see the exact state the script thinks they're in.",
        examples = { "?root dumpplayer 3" },
    },
    ["vtphere"] = {
        syntax = "?root vtphere <group_id>",
        description =
        "Teleports a vehicle group to YOUR current position. Works on ANY raw group id, tracked by this script or not.",
        whenToUse =
        "Recovering a vehicle stuck out of reach, or the same job the real ?vtp does but for a group you don't own.",
        variants = "vteleport does the same move but to explicit x/y/z instead of \"to you\".",
        examples = { "?root vtphere 42" },
    },
    ["vteleport"] = {
        syntax = "?root vteleport <group_id> <x> <y> <z>",
        description = "Teleports a vehicle group to explicit raw coordinates.",
        whenToUse =
        "Placing a test vehicle at an exact, repeatable position (e.g. lining it up on a cargo zone to test ?deliver's radius check).",
        examples = { "?root vteleport 42 100 50 -200" },
    },
    ["vdespawn"] = {
        syntax = "?root vdespawn <group_id>",
        description = "Despawns a vehicle group immediately by raw group id.",
        whenToUse = "Cleaning up a test vehicle, including ones this script never tracked.",
        examples = { "?root vdespawn 42" },
    },
    ["vinv"] = {
        syntax = "?root vinv <vehicle_id> <0|1>",
        description =
        "Sets one vehicle's invulnerability directly. Note: this is a VEHICLE id, not a group id, a multi-body group needs one call per body.",
        whenToUse =
        "Testing damage on a specific body inside a group without changing the whole group's PvP-driven invulnerability.",
        examples = { "?root vinv 7 1" },
    },
    ["settank"] = {
        syntax = "?root settank <vehicle_id> <tank_name> <amount> <fluid_type>",
        description =
        "Fills one tank on one vehicle to any raw amount/fluid type, no capacity or fluid-type check.",
        whenToUse = "Setting up an exact fuel-state test (overfilled, wrong fluid, empty) instantly.",
        variants =
        "Fluid type ids: 0=freshwater, 1=diesel, 2=jetfuel, 3=air, 4=exhaust, 5=oil, 6=seawater, 7=steam, 8=slurry, 9=saturated slurry, 10=oxygen, 11=nitrogen, 12=hydrogen.",
        examples = { "?root settank 7 fuel_tank_1 500 1" },
    },
    ["vcost"] = {
        syntax = "?root vcost <group_id> <cost>",
        description =
        "Overwrites this script's TRACKED lag-cost number for a group, the exact value antilag's cost-ceiling check reads. Does not touch the real vehicle at all.",
        whenToUse =
        "Testing the antilag cost-ceiling trigger (now an instant smite, no countdown) without building an actually expensive vehicle.",
        examples = { "?root vcost 42 999999" },
    },
    ["vblock"] = {
        syntax = "?root vblock <group_id> <0|1>",
        description =
        "Sets or clears blockedGroups for a raw group id, the same permanent mark a hard antilag limit leaves, without tripping one for real.",
        whenToUse =
        "Testing what happens when a straggler body tries to join an already-blocked group (onVehicleSpawn's CONFLICT path).",
        examples = { "?root vblock 42 1" },
    },
    ["chown"] = {
        syntax = "?root chown <group_id> <peer_id>",
        description =
        "Reassigns a group's tracked owner to another player, by peer id, the same target format every other root player command uses.",
        whenToUse =
        "Testing ownership-dependent behavior (limits, ?c, ?vtp permission checks) without actually re-spawning the vehicle under a different account.",
        variants =
        "The target must be online, so their steam_id can be resolved. Use forceauth/forceadmin on that same peer if you also need to test their auth/admin state.",
        examples = { "?root chown 42 3" },
    },
    ["chmod"] = {
        syntax = "?root chmod <group_id> <antisteal 0|1> <invuln 0|1>",
        description =
        "Sets a group's antisteal (editable by others) and invulnerable flags directly on every body in the group, bypassing the owner's own ?as/?pvp preference.",
        whenToUse =
        "Testing antisteal/damage behavior on a group you don't own, or forcing a specific permission state for a test build regardless of who owns it.",
        variants =
        "This does not persist. The next queueApplyAllOf for the real owner (their own ?as/?pvp toggle, or a fresh spawn) overwrites it back to their actual preference.",
        examples = { "?root chmod 42 1 1", "?root chmod 42 0 0" },
    },
    ["forcecull"] = {
        syntax = "?root forcecull <group_id>",
        description =
        "Destroys a group immediately, skipping the countdown/warning popup and the public removal broadcast entirely.",
        whenToUse = "Instant cleanup during testing when you don't want antilag's normal 3s countdown UI in the way.",
        examples = { "?root forcecull 42" },
    },
    ["dumpgroup"] = {
        syntax = "?root dumpgroup <group_id>",
        description =
        "Prints a tracked group's full record: owner_steam, bodyCount (and a live recount), cost, voxels, announced, spawn_tick/spawn_ms, and its blocked/pendingDestroy status.",
        whenToUse =
        "Same idea as dumpplayer, first command to run when a vehicle's antilag/ownership behavior looks wrong.",
        examples = { "?root dumpgroup 42" },
    },
    ["forcetps"] = {
        syntax = "?root forcetps <n|off>",
        description =
        "Holds the TPS reading at a fixed value until ?root forcetps off. Every TPS window reports it as normal sustained lag (never as a hitch).",
        whenToUse =
        "THE command for testing antilag without actually lagging the server: forcetps 25 triggers the normal tier, forcetps 5 held for ANTILAG_CRITICAL_SUSTAIN_SEC seconds triggers the critical tier's step-by-step cull.",
        variants =
        "Held until turned off, so the critical sustain window can be crossed without repeating the command. Always finish with ?root forcetps off.",
        examples = { "?root forcetps 5", "?root forcetps off" },
    },
    ["antinormaltps"] = {
        syntax = "?root antinormaltps <n>",
        description =
        "Raw override of the live normal-tier TPS threshold. Unlike the real ?antilag <n>, this has NO 10-50 clamp.",
        whenToUse =
        "Testing extreme or invalid thresholds (0, negative, 1000) to see how the rest of antilag reacts, beyond what the clamped admin command allows.",
        examples = { "?root antinormaltps 0", "?root antinormaltps 55" },
    },
    ["maxlagcost"] = {
        syntax = "?root maxlagcost <n>",
        description =
        "Live override of CONFIG.LAG_MAX_COST, the serverwide lag-cost ceiling. Equivalent to cfgset LAG_MAX_COST <n>, provided as a named shortcut since it's the hard-limit number you'll retune most.",
        whenToUse =
        "Lowering it temporarily to make the cost-ceiling smite easy to trigger for testing, or raising it if real builds are getting caught unfairly.",
        examples = { "?root maxlagcost 500000", "?root maxlagcost 1000" },
    },
    ["maxspawntime"] = {
        syntax = "?root maxspawntime <seconds>",
        description =
        "Live override of CONFIG.ANTILAG_MAX_SPAWN_TIME_SEC, how long a group may take to finish loading before it's smited.",
        whenToUse =
        "Testing the spawn-time smite without building something that's actually slow to load, lower it to something a normal build will exceed.",
        examples = { "?root maxspawntime 0.1", "?root maxspawntime 5" },
    },
    ["anticrittps"] = {
        syntax = "?root anticrittps <n>",
        description =
        "Live override of CONFIG.ANTILAG_CRITICAL_TPS. Equivalent to cfgset ANTILAG_CRITICAL_TPS <n>, provided as a named shortcut.",
        whenToUse =
        "Raising the critical threshold close to the normal one to make it easy to cross both tiers while testing.",
        examples = { "?root anticrittps 35" },
    },
    ["anticritsustain"] = {
        syntax = "?root anticritsustain <sec>",
        description =
        "Live override of CONFIG.ANTILAG_CRITICAL_SUSTAIN_SEC, how long TPS must stay under the critical threshold before the mass cull fires.",
        whenToUse =
        "Shrinking this to 1-2s while testing so you don't have to hold forcetps for the full default 5 seconds each time.",
        examples = { "?root anticritsustain 1" },
    },
    ["resetantilag"] = {
        syntax = "?root resetantilag",
        description =
        "Clears every pending antilag countdown, hard-limit block, forced TPS, cull verdict and backoff, and force-hides both global antilag panels for everyone online.",
        whenToUse =
        "Cleaning up after a round of antilag testing (forcetps, vcost, etc) so leftover fake state doesn't affect real players next.",
        examples = { "?root resetantilag" },
    },
    ["uimove"] = {
        syntax = "?root uimove <main|center|antilagnormal|antilagcritical> <x> <y>",
        description =
        "Live-repositions one of the script's built-in UI panels. Takes effect on that panel's next refresh.",
        whenToUse =
        "THE command for testing where UIs should go, iterate on x/y live without editing and reloading the script for every tweak.",
        variants =
        "main refreshes every UI_REFRESH_TICKS (visible almost immediately). The antilag panels only refresh while actively shown, trigger one with forcetps/anticritsustain first to see the move happen live.",
        examples = { "?root uimove main -0.5 0.3", "?root uimove antilagnormal -0.89 -0.1" },
    },
    ["uishow"] = {
        syntax = "?root uishow <peer_id> <ui_id> <x> <y> <text...>",
        description =
        "Raw server.setPopupScreen call, shows ANY text at ANY ui_id/position to ANY peer, completely bypassing every built-in panel's own logic and sendPopup's dedup cache.",
        whenToUse =
        "Prototyping a brand-new panel layout that doesn't exist in the script yet. Use a scratch ui_id (9999 or higher) so the real refresh loops don't fight you for it.",
        variants =
        "Reusing a built-in id (9001-9007) works too, but the owning system's normal refresh loop will overwrite your test on its own next cycle, it has no idea root touched that id.",
        examples = { "?root uishow 3 9999 0 0.5 Test panel line one" },
    },
    ["uihide"] = {
        syntax = "?root uihide <peer_id> <ui_id>",
        description = "Raw server.removePopup call for any peer/ui_id.",
        whenToUse =
        "Clearing a uishow test panel, or force-clearing a built-in panel that's stuck on-screen without waiting for its normal hide logic.",
        examples = { "?root uihide 3 9999" },
    },
    ["uidump"] = {
        syntax = "?root uidump",
        description = "Lists every built-in panel's ui_id and its CURRENT live x/y position.",
        whenToUse =
        "Always run this before uimove so you know your starting point and aren't guessing at current coordinates.",
        examples = { "?root uidump" },
    },
    ["cfgset"] = {
        syntax = "?root cfgset <key> <value>",
        description =
        "Generic live setter for any existing top-level CONFIG.* field. The new value must have the same type as the current one (true/false for booleans, a number for numbers).",
        whenToUse =
        "Changing any config knob on the fly without a reload, cargo payouts, lag weights, cooldowns, DLC flags, anything in CONFIG. The general-purpose escape hatch beyond the named shortcuts (anticrittps etc).",
        variants =
        "Refuses unknown keys, table values, and values of the wrong type, since a wrong type in a CONFIG number would stop the script on the next tick. Use cfgget first if unsure of the exact name.",
        examples = { "?root cfgset CARGO_PAYOUT_CAP 400", "?root cfgset ANTILAG_ENABLED false", "?root cfgset LAG_MAX_COST 50000" },
    },
    ["cfgget"] = {
        syntax = "?root cfgget <key>",
        description = "Reads back any CONFIG.* field's current live value.",
        whenToUse = "Checking a config value before changing it with cfgset, or confirming a change actually took.",
        examples = { "?root cfgget CARGO_PAYOUT_CAP" },
    },
    ["explode"] = {
        syntax = "?root explode <x> <y> <z> <magnitude>",
        description = "A single explosion at any raw coordinates and any magnitude.",
        whenToUse = "Testing damage/PvP/vehicle-destruction behavior at an exact location.",
        examples = { "?root explode 0 50 0 10" },
    },
    ["clean"] = {
        syntax = "?root clean",
        description =
        "Despawns EVERY vehicle on the server at once (server.cleanVehicles()), not just this script's tracked ones.",
        whenToUse = "Hard reset of the vehicle world state mid-session, without a full script reload.",
        examples = { "?root clean" },
    },
    ["setlimit"] = {
        syntax = "?root setlimit <n>",
        description =
        "Sets the global vehicle limit directly. Unlike the real ?setlimit, there is NO CONFIG.MAX_LIMIT clamp.",
        whenToUse = "Testing an out-of-range limit (0, negative, huge) beyond what the clamped admin command allows.",
        examples = { "?root setlimit 0", "?root setlimit 999" },
    },
    ["announce"] = {
        syntax = "?root announce <text...>",
        description = "Broadcasts a raw chat line to everyone via the [ROOT] tag. No toast, no color, plain chat only.",
        whenToUse = "A quick server-wide message during testing that's visibly tagged as root output.",
        examples = { "?root announce Server restarting for maintenance" },
    },
    ["reseed"] = {
        syntax = "?root reseed",
        description = "Re-seeds math.random with the current wall-clock time.",
        whenToUse =
        "Forcing a fresh random sequence mid-session, e.g. to verify ?cargo's destination roll isn't stuck repeating the same result.",
        examples = { "?root reseed" },
    },
    ["dump"] = {
        syntax = "?root dump",
        description =
        "Server-wide live counters: players online, tracked groups/vehicles, pending antilag countdowns, blocked groups, current TPS/avg TPS, global vehicle limit, uptime, and active root session count.",
        whenToUse = "The \"is anything stuck\" command, run this first when something server-wide seems off.",
        examples = { "?root dump" },
    },
    ["addowner"] = {
        syntax = "?root addowner <steam_id>",
        description =
        "Adds a steam_id to CONFIG.OWNERS in memory, live, that player is OWNER rank immediately (no rejoin needed, applyAccess re-checks aren't required since rankOf() reads CONFIG.OWNERS directly on every call).",
        whenToUse = "Granting a co-tester OWNER rank for a session without editing the file and reloading.",
        variants =
        "IN-MEMORY ONLY, same as every other root effect, a script reload reverts this to whatever's hardcoded in the file. Edit CONFIG.OWNERS in the source directly for a permanent grant.",
        examples = { "?root addowner 76561198000000000" },
    },
    ["removeowner"] = {
        syntax = "?root removeowner <steam_id>",
        description = "Removes a steam_id from CONFIG.OWNERS in memory, live.",
        whenToUse = "Revoking a temporary OWNER grant made with addowner during the same session.",
        variants =
        "IN-MEMORY ONLY, see addowner's note. Root access follows CONFIG.OWNERS directly now, so removing them here takes their root away immediately.",
        examples = { "?root removeowner 76561198000000000" },
    },
    ["addadmin"] = {
        syntax = "?root addadmin <steam_id>",
        description = "Adds a steam_id to CONFIG.ADMINS in memory, live, that player is ADMIN rank immediately.",
        whenToUse = "Granting a co-tester ADMIN rank for a session without editing the file and reloading.",
        variants = "IN-MEMORY ONLY, see addowner's note.",
        examples = { "?root addadmin 76561198000000000" },
    },
    ["removeadmin"] = {
        syntax = "?root removeadmin <steam_id>",
        description = "Removes a steam_id from CONFIG.ADMINS in memory, live.",
        whenToUse = "Revoking a temporary ADMIN grant made with addadmin during the same session.",
        variants = "IN-MEMORY ONLY, see addowner's note.",
        examples = { "?root removeadmin 76561198000000000" },
    },
}

-- Prints either the full root command list or one command's manpage-style entry.
local function rootHelp(peer_id, sub)
    if not sub then
        local lines = { "Root commands (?root help <command> for full detail):" }
        for _, name in ipairs(ROOT_COMMAND_ORDER) do
            lines[#lines + 1] = name .. ", " .. ROOT_MAN[name].syntax
        end
        rootSay(peer_id, table.concat(lines, "\n"))
        return
    end
    local man = ROOT_MAN[sub:lower()]
    if not man then
        rootSay(peer_id, "No root help entry for \"" .. sub .. "\". Run ?root help with no argument for the full list.")
        return
    end
    local lines = {
        man.syntax,
        "",
        "DESCRIPTION",
        "  " .. man.description,
        "",
        "WHEN TO USE",
        "  " .. man.whenToUse,
    }
    if man.variants then
        lines[#lines + 1] = ""
        lines[#lines + 1] = "VARIANTS"
        lines[#lines + 1] = "  " .. man.variants
    end
    lines[#lines + 1] = ""
    lines[#lines + 1] = "EXAMPLES"
    for _, ex in ipairs(man.examples) do
        lines[#lines + 1] = "  " .. ex
    end
    rootSay(peer_id, table.concat(lines, "\n"))
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- COMMAND CHAINING
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- The engine hands the whole typed line to onCustomCommand as `full_message`, so "?c && ?tp 4"
-- arrives intact and can be split back into "?c" and "?tp 4" here, each part then fed through the
-- normal dispatcher one at a time. Nothing about the individual commands changes: every part still
-- runs its own rank/auth checks, so chaining can never reach a command the caller couldn't type on
-- a line of its own.
--
-- The separator is spelled like the shell's "&&", but these commands have no exit status to test,
-- so it means "then" rather than "and-only-if-that-worked". A part that merely refuses (bad
-- argument, missing permission) still lets the rest run; a part that raises a Lua error stops the
-- chain, so a crashed command can't have the next one pile on top of its half-finished work.

-- Commands whose last argument is free-form text a player could legitimately type "&&" inside.
-- A line starting with one of these is never split, so "?announce raid at 5 && bring flares" still
-- broadcasts the "&&" instead of trying to run "?bring".
local CHAIN_FREETEXT_CMDS = {
    ["?announce"] = true,
    ["?msg"] = true,
    ["?warn"] = true,
    ["?ban"] = true,
}

-- Splits on a literal separator (plain find, no pattern matching) so CONFIG.CMD_CHAIN_SEPARATOR can
-- be set to any string without needing Lua pattern escapes.
local function splitOnSeparator(s, sep)
    local parts, pos = {}, 1
    while true do
        local a, b = string.find(s, sep, pos, true)
        if not a then
            parts[#parts + 1] = s:sub(pos)
            return parts
        end
        parts[#parts + 1] = s:sub(pos, a - 1)
        pos = b + 1
    end
end

local function trimEnds(s) return (s:gsub("^%s+", ""):gsub("%s+$", "")) end

local function isChainable(cmd) return KNOWN_CMDS[cmd] == true or cmd == "?root" end

-- Resolves one chain part's leading token into a real command name. Adds the "?" when it was left
-- off ("tp 4"), and peels a glued-on argument off the end ("?tp4" -> "?tp", "4") by taking the
-- longest known command the token starts with, so a whole chain can be typed with no spaces at all.
-- Returns the command plus that glued argument, or nil when there wasn't one.
local function resolveChainToken(token)
    if token:sub(1, 1) ~= "?" then token = "?" .. token end
    local lower = token:lower()
    if isChainable(lower) then return lower, nil end
    for i = #lower - 1, 2, -1 do
        local head = lower:sub(1, i)
        if isChainable(head) then return head, token:sub(i + 1) end
    end
    return lower, nil
end

-- Turns a raw chat line into a list of { full = , command = , args = } parts, or nil when the line
-- isn't a chain at all and should reach the dispatcher untouched.
local function parseCommandChain(full_message)
    if not CONFIG.CMD_CHAIN_ENABLED then return nil end
    if type(full_message) ~= "string" then return nil end

    local sep = CONFIG.CMD_CHAIN_SEPARATOR
    if type(sep) ~= "string" or sep == "" then return nil end
    if not string.find(full_message, sep, 1, true) then return nil end

    local firstToken = full_message:match("^%s*(%S+)")
    if not firstToken then return nil end
    local firstCmd = resolveChainToken(firstToken)
    if CHAIN_FREETEXT_CMDS[firstCmd] then return nil end
    if firstCmd == "?root" then
        -- ?root announce takes free text too, it just reaches it one token further along.
        local sub = full_message:match("^%s*%S+%s+(%S+)")
        if sub and CHAIN_FREETEXT_CMDS["?" .. sub:lower()] then return nil end
    end

    local parts = {}
    local raws = splitOnSeparator(full_message, sep)
    for i = 1, #raws do
        local seg = trimEnds(raws[i])
        if seg ~= "" then
            local tokens = {}
            for tok in seg:gmatch("%S+") do tokens[#tokens + 1] = tok end
            local cmd, glued = resolveChainToken(tokens[1])
            local args = {}
            if glued and glued ~= "" then args[1] = glued end
            for j = 2, #tokens do args[#args + 1] = tokens[j] end
            -- Rebuilt rather than reused verbatim: the part has to look like a normal line to any
            -- command that re-reads its own arguments out of full_message, such as ?root.
            local rebuilt = cmd
            for j = 1, #args do rebuilt = rebuilt .. " " .. args[j] end
            parts[#parts + 1] = { full = rebuilt, command = cmd, args = args }
        end
    end
    if #parts == 0 then return nil end
    return parts
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- COMMANDS
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- Dispatches every "?" chat command to its handler, gating each by rank/auth tier before it runs.
-- Deliberately one long if/elseif chain rather than a lookup table: every branch here is a battery-
-- tested command with its own argument shape and side effects, and this file's ROOT command table
-- shows the alternative -- a data-driven dispatch works well for root's uniform (caller, a[]) shape,
-- but would force every one of these into that same signature, which is a rewrite of every command
-- body, not a refactor of the dispatcher around them. That's real risk on a script already verified
-- working through live testing, for a maintainability gain with no behavior change. Not worth it
-- here; the index below exists instead, purely for navigation, in the order commands appear:
--
--   ?root                                  (owner-only bypass, dispatches into any command below)
--   ?help ?h  ?man                         (help/documentation)
--   ?noworkshop ?auth  ?ui                 (onboarding / auth gate / stats toggle)
--   ?die ?heal                             (self character control)
--   ?admins ?rules ?tp                     (info / teleport list)
--   ?c ?cleanup  ?r ?repair  ?f ?flip  ?vtp  ?goto   (vehicle lifecycle: despawn/repair/flip/move/board)
--   ?as ?antisteal  ?pvp  ?hide            (per-player vehicle/visibility toggles)
--   ?balance ?pay ?requestpay ?accept ?decline ?cargo ?deliver ?tool   (economy)
--   ?warn ?kill ?ban ?unban ?msg           (moderator tier)
--   ?tpp ?bring ?freeze ?hold ?unfreeze ?crash ?revoke ?dsp ?despawn ?setlimit   (admin tier)
--   ?nuke ?hypernuke ?meganuke ?flares ?announce   (admin: weapons / broadcast)
--   ?dbg ?perf ?antilag                    (admin: diagnostics / antilag tuning)
local function onCustomCommand_impl(full_message, peer_id, is_admin, is_auth, command, arg1, arg2, arg3)
    command = (command or ""):lower()
    local p = getP(peer_id)
    if not p then
        dbgLog(2, "CMD", "command " .. command .. " from peer " .. tostring(peer_id) ..
            " ignored, no player record yet")
        return
    end
    p.is_admin = (is_admin == true)
    -- Only the command word, never its arguments (they can hold codes or passwords).
    HTTP.event("command", p.steam_id, p.name, command)

    -- A chained line is dispatched here and nowhere else: every part re-enters this same function,
    -- and since the parts no longer contain the separator none of them can chain again.
    local chain = parseCommandChain(full_message)
    if chain then
        local maxParts = CONFIG.CMD_CHAIN_MAX or 6
        if #chain > maxParts then
            say(peer_id, "That's " .. #chain .. " commands in a row, you can chain up to " .. maxParts ..
                ". Nothing was run.")
            dbgLog(3, "CMD", p.name .. " chain rejected, " .. #chain .. " parts over the limit")
            return
        end

        -- Validated in full before anything runs, so a typo in the last part can't leave the chain
        -- half-applied.
        local labels = {}
        for i = 1, #chain do
            labels[#labels + 1] = chain[i].full
            if not isChainable(chain[i].command) then
                sayUnknownCommand(peer_id, chain[i].command, p)
                say(peer_id, "One of those isn't a real command, so none of them were run.")
                dbgLog(3, "CMD", p.name .. " chain rejected, unknown part " .. chain[i].command)
                return
            end
        end

        dbgLog(3, "CMD", p.name .. " [" .. rankOf(p) .. "] ran chain " ..
            table.concat(labels, " " .. CONFIG.CMD_CHAIN_SEPARATOR .. " "))

        for i = 1, #chain do
            local part = chain[i]
            -- protectedCall returns false only when pcall caught an error, and nil on a build with
            -- no pcall at all, so the chain is cut short on a real crash and nothing else.
            local ok = protectedCall("onCustomCommand", onCustomCommand_impl, part.full, peer_id,
                is_admin, is_auth, part.command, part.args[1], part.args[2], part.args[3])
            if ok == false then
                say(peer_id, part.command .. " went wrong, so the rest were skipped.")
                return
            end
        end
        return
    end

    if command ~= "?root" then
        local argStr = ""
        if arg1 ~= nil then argStr = argStr .. " " .. tostring(arg1) end
        if arg2 ~= nil then argStr = argStr .. " " .. tostring(arg2) end
        if arg3 ~= nil then argStr = argStr .. " " .. tostring(arg3) end
        dbgLog(3, "CMD", p.name .. " [" .. rankOf(p) .. "] ran " .. command .. argStr)
    end

    if command == "?root" then
        if isOwner(p) then
            local sub = arg1 and tostring(arg1):lower() or nil

            if not sub then
                rootSay(peer_id, "Usage: ?root <command> [args]. Type ?root help for the root command list. " ..
                    "Any normal command also works here and skips every permission check, e.g. ?root tp 3.")
            elseif sub == "help" then
                rootHelp(peer_id, arg2 and tostring(arg2) or nil)
            elseif rootCommands[sub] then
                local rargs = {}
                if arg2 ~= nil then rargs[#rargs + 1] = tostring(arg2) end
                if arg3 ~= nil then rargs[#rargs + 1] = tostring(arg3) end
                local extra = rootExtraArgs(full_message, arg3)
                for i = 1, #extra do rargs[#rargs + 1] = extra[i] end
                local minArgs = ROOT_MIN_ARGS[sub] or 0
                local badArg = nil
                for _, i in ipairs(ROOT_NUMERIC[sub] or {}) do
                    local n = tonumber(rargs[i])
                    if rargs[i] ~= nil and (not n or n ~= n or n == math.huge or n == -math.huge) then
                        badArg = i
                        break
                    end
                end
                if #rargs < minArgs then
                    rootSay(peer_id, "?root " .. sub .. " needs " .. minArgs ..
                        " argument(s). Type ?root help " .. sub .. " for the exact syntax.")
                elseif badArg then
                    rootSay(peer_id, "?root " .. sub .. ": argument " .. badArg .. " (\"" .. rargs[badArg] ..
                        "\") must be a number. Type ?root help " .. sub .. " for the exact syntax.")
                else
                    rootCommands[sub](peer_id, rargs)
                end
            else
                runAsRoot(peer_id, p, full_message, sub)
            end
            return
        end
    end

    if command == "?help" or command == "?h" then
        if arg1 then
            showCommandHelp(peer_id, arg1)
        else
            sendHelp(peer_id)
        end
        return
    end

    if command == "?man" then
        if arg1 then
            showManPage(peer_id, arg1)
        else
            say(peer_id, "Type ?man and a command, like ?man pay, for the full rundown. ?help lists every command.")
        end
        return
    end

    if command == "?noworkshop" then
        if p.authed then
            say(peer_id, "You're already good to go.")
            return
        end
        if p.revoked then
            say(peer_id, "You were warned before, so use ?auth instead.")
            dbgLog(3, "AUTH", p.name .. " tried ?noworkshop after being revoked")
            return
        end
        p.authed = true
        server.addAuth(peer_id)
        say(peer_id, "You're all set, happy building! Remember: only vehicles you built yourself.")
        refreshUI(peer_id, lastPlayerCount)
        dbgLog(2, "AUTH", p.name .. " authorized via ?noworkshop")
        return
    end

    if command == "?auth" then
        if p.authed then
            say(peer_id, "You're already good to go.")
            return
        end
        if not p.revoked then
            say(peer_id, "First time here? Type ?noworkshop instead.")
            dbgLog(3, "AUTH", p.name .. " tried ?auth without ever being revoked")
            return
        end
        p.authed = true
        server.addAuth(peer_id)
        say(peer_id, "You're unlocked again. Play nice this time!")
        refreshUI(peer_id, lastPlayerCount)
        dbgLog(2, "AUTH", p.name .. " re-authorized via ?auth")
        return
    end

    if command == "?ui" then
        p.ui = not p.ui
        notify(peer_id, "?ui", p.ui and "Stats panel is on." or "Stats panel is off.", "GREEN")
        refreshUI(peer_id, lastPlayerCount)
        dbgLog(3, "PLAYER", p.name .. " toggled stats UI -> " .. onOff(p.ui))
        return
    end

    if command == "?die" then
        local charId, ok = server.getPlayerCharacterID(peer_id)
        if not ok or not charId then
            say(peer_id, "I can't find your character right now, try again in a second.")
            return
        end
        allowDeath(peer_id, charId)
        if not safeServer("killCharacter", charId) then
            p.deathChar = nil
            say(peer_id, "Something went wrong there, give it another try in a second.")
            return
        end
        dbgLog(3, "PLAYER", p.name .. " ran ?die")
        return
    end

    if command == "?heal" then
        local fighting, left = inCombat(peer_id)
        if fighting then
            say(peer_id, "You're in the middle of a fight, ?heal opens up again in " .. left .. "s.")
            return
        end
        local charId, ok = server.getPlayerCharacterID(peer_id)
        if not ok or not charId then
            say(peer_id, "I can't find your character right now, try again in a second.")
            return
        end
        p.deathChar = nil
        safeServer("reviveCharacter", charId)
        if not safeServer("setCharacterData", charId, 100, true, false) then
            say(peer_id, "Something went wrong there, give it another try in a second.")
            return
        end
        say(peer_id, "All patched up.")
        dbgLog(3, "PLAYER", p.name .. " ran ?heal")
        return
    end

    if command == "?link" or command == "?unlink" then
        if not CONFIG.HTTP_ENABLED or CONFIG.HTTP_TOKEN == "" then
            say(peer_id, "Linking to Discord isn't set up on this server.")
            return
        end
        if command == "?link" then
            queueHttpEvent("link", { "steam_id", p.steam_id, "name", HTTP.name(p.name) })
            say(peer_id, "Getting your link code, it shows up in a few seconds.")
        else
            queueHttpEvent("unlink", { "steam_id", p.steam_id })
            verifiedSet[p.steam_id] = nil
            applyAccess(peer_id)
            say(peer_id, "Your Steam account is unlinked from Discord.")
        end
        dbgLog(3, "LINK", p.name .. " ran " .. command)
        return
    end

    if command == "?admins" then
        local lines = {}
        for _, pl in pairs(players) do
            if staffLevel(pl) > 0 then
                lines[#lines + 1] = pl.name .. " [" .. rankOf(pl) .. "]"
            end
        end
        table.sort(lines)
        if #lines == 0 then
            say(peer_id, "No staff are online right now.")
        else
            announceTo("[Admins]", table.concat(lines, "\n"), peer_id)
        end
        return
    end

    if command == "?rules" then
        announceTo("[Rules]", CONFIG.SERVER_NAME .. " rules:", peer_id)
        announceTo("1", "Leave anyone with PvP off alone, don't shoot, ram, or otherwise hurt them.", peer_id)
        announceTo("2", "Keep fights away from spawn points, take it elsewhere.", peer_id)
        announceTo("3", "EMP and radiation weapons are banned outright, no exceptions.", peer_id)
        announceTo("4", "Builds that lag the server can be removed on sight, by antilag or by staff.", peer_id)
        announceTo("5", "Keep mic volume reasonable, no blasting music or screaming into voice chat.", peer_id)
        announceTo("6", "Don't harass, stalk, or repeatedly wind other people up.", peer_id)
        announceTo("7", "Staff calls are final, take disputes to them, not to chat.", peer_id)
        announceTo("8", "Politics, religion, and culture-war arguments stay out of this server.", peer_id)
        announceTo("9", "Don't spam chat, don't flood the server with repeated messages.", peer_id)
        announceTo("10", "Don't exploit bugs or use cheats, mods, or external tools to gain an advantage.", peer_id)
        announceTo("11", "Don't impersonate staff or other players, and don't lie about your own rank.", peer_id)
        announceTo("12",
            "Don't build anything that is offensive, NSFW, or otherwise inappropriate for a public server.", peer_id)
        announceTo("13", g_savedata.workshopAll and "Workshop vehicles are allowed right now." or
            "Build your own vehicles, workshop vehicles aren't allowed unless an admin says so.", peer_id)
        return
    end

    if command == "?tp" then
        local names = CONFIG.TELEPORT_ARID_DLC and TELEPORT_NAMES_DLC or TELEPORT_NAMES
        if not arg1 then
            local lines = { "Where to? Type ?tp and a number:" }
            for i, nm in ipairs(names) do lines[#lines + 1] = i .. " - " .. nm end
            say(peer_id, table.concat(lines, "\n"))
            return
        end
        local fighting, left = inCombat(peer_id)
        if fighting then
            say(peer_id, "You're in the middle of a fight, ?tp opens up again in " .. left .. "s.")
            return
        end
        if frozen[peer_id] then
            say(peer_id, "An admin has you frozen, so you can't teleport right now.")
            return
        end
        local id = tonumber(arg1)
        if not id or id < 1 or id > #names or id ~= math.floor(id) then
            say(peer_id, "There's no place number \"" .. tostring(arg1) .. "\". Pick 1 to " .. #names .. ", or type ?tp to see them.")
            return
        end
        loadTeleports()
        local pos = teleportCache[tostring(id)]
        if not pos then
            say(peer_id,
                names[id] .. " doesn't exist on this map, sorry.")
            return
        end
        if not safeServer("setPlayerPos", peer_id, matrix.translation(pos[1], pos[2], pos[3])) then
            say(peer_id, "Teleporting isn't working on this server right now.")
            return
        end
        pendingTpVerify[peer_id] = {
            watcher   = peer_id,
            target    = { pos[1], pos[2], pos[3] },
            verify_ms = server.getTimeMillisec() + CONFIG.TP_VERIFY_DELAY_MS,
            kind      = "tp",
            label     = names[id],
            steam_id  = p.steam_id,
        }
        dbgLog(4, "TELEPORT", p.name .. " ?tp to " .. names[id] .. " issued, awaiting confirmation")
        return
    end

    local authedCmds = {
        ["?c"] = true,
        ["?cleanup"] = true,
        ["?r"] = true,
        ["?repair"] = true,
        ["?f"] = true,
        ["?flip"] = true,
        ["?vtp"] = true,
        ["?goto"] = true,
        ["?as"] = true,
        ["?antisteal"] = true,
        ["?pvp"] = true,
        ["?hide"] = true,
        ["?tool"] = true,
        ["?balance"] = true,
        ["?pay"] = true,
        ["?requestpay"] = true,
        ["?accept"] = true,
        ["?decline"] = true,
        ["?cargo"] = true,
        ["?deliver"] = true,
    }
    if authedCmds[command] and not (p.authed or canAdmin(p)) then
        say(peer_id, p.revoked and "You'll need to type ?auth first to use that." or "You'll need to type ?noworkshop first to use that.")
        dbgLog(3, "PERM", p.name .. " [" .. rankOf(p) .. "] denied " .. command .. ", not authed")
        return
    end

    if command == "?c" or command == "?cleanup" then
        local sub = arg1 and tostring(arg1):lower() or nil
        if sub == "a" or sub == "all" then
            local n = destroyAllGroupsOf(p.steam_id)
            say(peer_id, n == 0 and "You don't have anything spawned." or ("Put away " .. n .. " vehicle" .. (n == 1 and "" or "s") .. "."))
            dbgLog(2, "GROUP", p.name .. " ran ?c all, despawned " .. n .. " of their own creation(s)")
            return
        end
        if arg1 then
            local list, err = resolveOwnedGroups(peer_id, arg1)
            if not list then
                say(peer_id, err)
                return
            end
            destroyGroup(list[1])
            say(peer_id, "Put away vehicle #" .. list[1] .. ".")
            dbgLog(2, "GROUP", p.name .. " ran ?c " .. tostring(arg1) .. ", despawned group " .. list[1])
            return
        end
        local oldest = oldestGroupOf(p.steam_id)
        if not oldest then
            say(peer_id, "You don't have anything spawned right now.")
            return
        end
        destroyGroup(oldest)
        say(peer_id, "Put away vehicle #" .. oldest .. ".")
        dbgLog(2, "GROUP", p.name .. " ran ?c, despawned their oldest creation (group " .. oldest .. ")")
        return
    end

    if command == "?r" or command == "?repair" then
        local fighting, left = inCombat(peer_id, true)
        if fighting then
            say(peer_id, "You or your vehicles are under fire, ?r opens up again in " .. left .. "s.")
            return
        end
        local list, err = resolveOwnedGroups(peer_id, arg1)
        if not list then
            say(peer_id, err)
            return
        end
        local total = 0
        for i = 1, #list do total = total + repairGroup(list[i]) end
        notify(peer_id, "?r",
            arg1 and ("Vehicle #" .. tostring(arg1) .. " is good as new.") or "All your vehicles are good as new.", "GREEN")
        dbgLog(3, "VEHICLE", p.name .. " ran ?r, repaired " .. total .. " vehicle(s)")
        return
    end

    if command == "?f" or command == "?flip" then
        local list, err = resolveOwnedGroups(peer_id, arg1)
        if not list then
            say(peer_id, err)
            return
        end
        local total = 0
        for i = 1, #list do total = total + flipGroup(list[i]) end
        notify(peer_id, "?f",
            arg1 and ("Vehicle #" .. tostring(arg1) .. " is back on its feet.") or "All your vehicles are back on their feet.", "GREEN")
        dbgLog(3, "VEHICLE", p.name .. " ran ?f, flipped " .. total .. " vehicle(s)")
        return
    end

    if command == "?vtp" then
        local fighting, left = inCombat(peer_id, true)
        if fighting then
            say(peer_id, "You or your vehicles are under fire, ?vtp opens up again in " .. left .. "s.")
            return
        end
        local owned = groupsOwnedBy(p.steam_id)
        if #owned == 0 then
            say(peer_id, "You don't have anything spawned right now.")
            return
        end
        local target
        if arg1 then
            local gid = tonumber(arg1)
            if not gid or not groups[gid] or groups[gid].owner_steam ~= p.steam_id then
                say(peer_id, "Vehicle #" .. tostring(arg1) .. " isn't one of yours.")
                return
            end
            target = gid
        elseif #owned == 1 then
            target = owned[1]
        else
            say(peer_id, "You have a few vehicles out, which one? Type ?vtp and its number. Yours: " .. table.concat(owned, ", "))
            return
        end
        requestVtpTeleport(target, peer_id)
        return
    end

    if command == "?goto" then
        local fighting, left = inCombat(peer_id)
        if fighting then
            say(peer_id, "You're in the middle of a fight, ?goto opens up again in " .. left .. "s.")
            return
        end
        if frozen[peer_id] then
            say(peer_id, "An admin has you frozen, so you can't go anywhere right now.")
            return
        end
        local owned = groupsOwnedBy(p.steam_id)
        if #owned == 0 then
            say(peer_id, "You don't have anything spawned right now.")
            return
        end
        local target
        if arg1 then
            local gid = tonumber(arg1)
            if not gid or not groups[gid] or groups[gid].owner_steam ~= p.steam_id then
                say(peer_id, "Vehicle #" .. tostring(arg1) .. " isn't one of yours.")
                return
            end
            target = gid
        elseif #owned == 1 then
            target = owned[1]
        else
            say(peer_id, "You have a few vehicles out, which one? Type ?goto and its number. Yours: " .. table.concat(owned, ", "))
            return
        end
        local label = "Vehicle #" .. target
        -- Loaded vehicle: seat directly, setSeated moves the character across any distance.
        if seatInGroup(peer_id, target) then
            notify(peer_id, "?goto", "You're in your seat in " .. label .. ".", "GREEN")
            dbgLog(3, "TELEPORT", p.name .. " ?goto group " .. target .. " seated directly")
            return
        end
        -- Not loaded (or no free seat yet): teleport next to it so it loads in, then retry the seat
        -- from the pendingTpVerify sweep once it has had time to simulate.
        local repVid = next(groups[target].vehicles)
        local posQueried, vm, posOk = safeServerQuery("getVehiclePos", repVid)
        if not posQueried or not posOk or not vm then
            say(peer_id, "I can't find that vehicle right now, try again in a second.")
            return
        end
        local vx, vy, vz = matrix.position(vm)
        local dest = matrix.translation(vx, vy + CONFIG.HOLD_HEIGHT, vz)
        if not safeServer("setPlayerPos", peer_id, dest) then
            say(peer_id, "Teleporting isn't working on this server right now.")
            return
        end
        pendingTpVerify[peer_id] = {
            watcher   = peer_id,
            target    = { vx, vy + CONFIG.HOLD_HEIGHT, vz },
            verify_ms = server.getTimeMillisec() + CONFIG.GOTO_SEAT_DELAY_MS,
            kind      = "goto",
            label     = label,
            steam_id  = p.steam_id,
            group_id  = target,
        }
        dbgLog(4, "TELEPORT", p.name .. " ?goto group " .. target .. " issued, awaiting load + seat")
        return
    end

    if command == "?as" or command == "?antisteal" then
        p.antisteal = not p.antisteal
        g_savedata.antisteal[p.steam_id] = p.antisteal
        queueApplyAllOf(p.steam_id)
        if p.antisteal then
            notify(peer_id, "Antisteal on", "Nobody else can take or delete your vehicles now.",
                "GREEN")
        else
            notify(peer_id, "Antisteal off", "Heads up: anyone can take or delete your vehicles now.", "RED")
        end
        dbgLog(3, "PLAYER", p.name .. " toggled antisteal -> " .. onOff(p.antisteal))
        return
    end

    if command == "?pvp" then
        local fighting, left = inCombat(peer_id, true)
        if p.pvp and fighting then
            say(peer_id, "You're in the middle of a fight. You can turn PvP off again in " .. left .. "s.")
            return
        end
        p.pvp = not p.pvp
        g_savedata.pvp[p.steam_id] = p.pvp
        queueApplyAllOf(p.steam_id)
        if p.pvp then
            notify(peer_id, "PvP on", "You and your vehicles can take damage now. Good luck out there!", "RED")
        else
            notify(peer_id, "PvP off", "You and your vehicles are safe from damage.", "GREEN")
        end
        dbgLog(3, "PLAYER", p.name .. " toggled pvp -> " .. onOff(p.pvp))
        return
    end

    if command == "?hide" then
        p.hidden = not p.hidden
        updatePlayerMarker(peer_id)
        local owned = groupsOwnedBy(p.steam_id)
        for i = 1, #owned do updateGroupMarker(owned[i]) end
        if p.hidden then
            notify(peer_id, "Hidden on",
                "You and your vehicles are off the map for everyone else.", "GREEN")
        else
            notify(peer_id, "Hidden off", "You and your vehicles show up on the map again.", "RED")
        end
        dbgLog(3, "PLAYER", p.name .. " toggled hidden -> " .. onOff(p.hidden))
        return
    end

    if command == "?balance" then
        if not CONFIG.ECONOMY_ENABLED then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            return
        end
        say(peer_id, "You have $" .. fmtMoney(getBalance(p.steam_id)) .. ".")
        return
    end

    if command == "?pay" then
        if not CONFIG.ECONOMY_ENABLED then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            return
        end
        local target = resolveTarget(arg1)
        local amount = parseAmount(arg2)
        if arg1 ~= nil and not target then
            say(peer_id, "I can't find anyone by that name. Check the spelling, or use their number from the player list.")
            return
        end
        if not target or not amount or (amount == 0) or (not canAdmin(p) and amount < 0) then
            showCommandHelp(peer_id, "?pay")
            return
        end
        if target == peer_id then
            say(peer_id, "Paying yourself doesn't get you anywhere.")
            return
        end
        local targetSteam = players[target].steam_id

        if canAdmin(p) then
            local newBal = addBalance(targetSteam, amount)
            say(peer_id, (amount >= 0 and "Gave " or "Took ") .. "$" .. fmtMoney(math.abs(amount)) ..
                (amount >= 0 and " to " or " from ") .. players[target].name .. ". They now have $" .. fmtMoney(newBal) .. ".")
            say(target, "An admin " .. (amount >= 0 and "gave you $" or "took $") .. fmtMoney(math.abs(amount)) ..
                (amount >= 0 and "" or " from you") .. ". You now have $" .. fmtMoney(newBal) .. ".")
            dbgLog(3, "ADMIN", p.name .. " ran ?pay -> " .. players[target].name .. " (" .. fmtMoney(amount) .. ")")
            return
        end

        if not deductBalance(p.steam_id, amount) then
            say(peer_id, "You only have $" .. fmtMoney(getBalance(p.steam_id)) .. ", not enough to pay $" ..
                fmtMoney(amount) .. ".")
            return
        end
        addBalance(targetSteam, amount)
        say(peer_id, "Sent $" .. fmtMoney(amount) .. " to " .. players[target].name .. ". You have $" ..
            fmtMoney(getBalance(p.steam_id)) .. " left.")
        notify(target, "Payment Received",
            p.name .. " sent you $" .. fmtMoney(amount) .. ". You now have $" .. fmtMoney(getBalance(targetSteam)) .. ".",
            "GREEN")
        dbgLog(4, "ECONOMY", p.name .. " paid " .. players[target].name .. " $" .. fmtMoney(amount))
        return
    end

    if command == "?requestpay" then
        if not CONFIG.ECONOMY_ENABLED then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            return
        end
        local target = resolveTarget(arg1)
        local amount = parseAmount(arg2)
        if arg1 ~= nil and not target then
            say(peer_id, "I can't find anyone by that name. Check the spelling, or use their number from the player list.")
            return
        end
        if not target or not amount or amount <= 0 then
            showCommandHelp(peer_id, "?requestpay")
            return
        end
        if target == peer_id then
            say(peer_id, "You can't ask yourself for money.")
            return
        end
        -- Never echo the target's balance: that let anyone read everyone's wallet.
        if not hasBalance(players[target].steam_id, amount) then
            say(peer_id, players[target].name .. " can't afford $" .. fmtMoney(amount) .. " right now, so I didn't send it.")
            return
        end
        -- One open request per target, so a second requester can't silently replace the first.
        local open = players[target].payRequest
        local nowMs = server.getTimeMillisec()
        if open and open.from_steam ~= p.steam_id and nowMs - open.ts_ms <= CONFIG.PAYREQUEST_TTL_SEC * 1000
            and steamToPeer[open.from_steam] then
            say(peer_id, players[target].name .. " already has a pending request from someone else, try again in a bit.")
            return
        end
        players[target].payRequest = {
            from_peer_id = peer_id,
            from_steam = p.steam_id,
            from_name = p.name,
            amount = amount,
            ts_ms = nowMs,
        }
        say(peer_id, "Asked " .. players[target].name .. " for $" .. fmtMoney(amount) .. ". They'll get a message to accept or decline.")
        notify(target, "Payment Requested",
            p.name .. " is asking you for $" .. fmtMoney(amount) .. ". Type ?accept to pay or ?decline to say no. " ..
            "The request runs out in " .. math.floor(CONFIG.PAYREQUEST_TTL_SEC / 60) .. " minutes.", "YELLOW")
        dbgLog(4, "ECONOMY", p.name .. " requested $" .. fmtMoney(amount) .. " from " .. players[target].name)
        return
    end

    if command == "?accept" then
        if not CONFIG.ECONOMY_ENABLED then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            return
        end
        local req = p.payRequest
        if not req then
            say(peer_id, "Nobody has asked you for money.")
            return
        end
        if server.getTimeMillisec() - req.ts_ms > CONFIG.PAYREQUEST_TTL_SEC * 1000 then
            p.payRequest = nil
            say(peer_id, "That request ran out. " .. req.from_name .. " can send a new one with ?requestpay.")
            return
        end
        local fromPeer = steamToPeer[req.from_steam]
        local fromP = fromPeer and players[fromPeer]
        if not fromP then
            p.payRequest = nil
            say(peer_id, req.from_name .. " has left, so their request was dropped.")
            return
        end
        if not deductBalance(p.steam_id, req.amount) then
            say(peer_id, "You only have $" .. fmtMoney(getBalance(p.steam_id)) .. ", not enough for the $" ..
                fmtMoney(req.amount) .. " they asked for.")
            return
        end
        addBalance(fromP.steam_id, req.amount)
        p.payRequest = nil
        say(peer_id, "Sent $" .. fmtMoney(req.amount) .. " to " .. req.from_name .. ". You have $" ..
            fmtMoney(getBalance(p.steam_id)) .. " left.")
        notify(fromPeer, "Payment Received",
            p.name .. " paid the $" .. fmtMoney(req.amount) .. " you asked for.", "GREEN")
        dbgLog(4, "ECONOMY", p.name .. " accepted a $" .. fmtMoney(req.amount) .. " request from " .. req.from_name)
        return
    end

    if command == "?decline" then
        if not CONFIG.ECONOMY_ENABLED then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            return
        end
        local req = p.payRequest
        if not req then
            say(peer_id, "Nobody has asked you for money.")
            return
        end
        p.payRequest = nil
        say(peer_id, "Said no to " .. req.from_name .. "'s request for $" .. fmtMoney(req.amount) .. ".")
        local fromPeer = steamToPeer[req.from_steam]
        if fromPeer and players[fromPeer] then
            notify(fromPeer, "Payment Declined",
                p.name .. " said no to your request for $" .. fmtMoney(req.amount) .. ".", "YELLOW")
        end
        dbgLog(3, "ECONOMY", p.name .. " declined a $" .. fmtMoney(req.amount) .. " request from " .. req.from_name)
        return
    end

    if command == "?cargo" then
        if not CONFIG.ECONOMY_ENABLED then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            return
        end
        local job = g_savedata.cargo[p.steam_id]
        -- Every word after "?cargo", from the whole line: the engine only hands over three arguments and
        -- "?cargo triple truck 40 20 10" has five.
        local words = {}
        for w in tostring(full_message or ""):gmatch("%S+") do words[#words + 1] = w:lower() end
        table.remove(words, 1)
        local word = words[1]

        if word == "cancel" then
            if not job then
                say(peer_id, "You don't have a cargo job to cancel.")
                return
            end
            local n = CARGO.count(job)
            CARGO.finish(p.steam_id)
            say(peer_id, "Job cancelled, and your " .. (n == 1 and "container's" or (n .. " containers are")) ..
                " gone. You can take a new one once the cooldown is up.")
            return
        end
        if word == "status" or word == "info" then
            if not job then
                say(peer_id, "You don't have a cargo job. Go to a cargo place and type ?cargo (?cargo places lists them).")
                return
            end
            local dist = CARGO.nearest(job)
            CARGO.drawMarkers(peer_id, job)
            say(peer_id, CARGO.count(job) .. " container(s) going to " .. job.dest_name .. " by " .. CARGO.MODES[job.mode].name ..
                (job.legs and (", leg " .. job.leg .. " of " .. #job.legs) or "") ..
                (dist and (", the closest is " .. string.format("%.1f", dist / 1000) .. " km away") or "") ..
                ". They're on your map. ?cargo cancel drops the whole job.")
            return
        end

        local pos, posOk = server.getPlayerPos(peer_id)
        if not posOk or not pos then
            say(peer_id, "I can't tell where you are right now, try again in a second.")
            return
        end
        local px, _, pz = matrix.position(pos)

        if word == "places" or word == "where" then
            local list = {}
            for i, pl in ipairs(CARGO.PLACES) do list[#list + 1] = { i, math.sqrt((pl.x - px) ^ 2 + (pl.z - pz) ^ 2) } end
            table.sort(list, function(a, b) return a[2] < b[2] end)
            local lines = {}
            for k = 1, math.min(6, #list) do
                local pl = CARGO.PLACES[list[k][1]]
                local can = {}
                for _, m in ipairs({ "base", "truck", "ship", "train", "plane" }) do
                    if CARGO.serves(pl, m) then can[#can + 1] = m end
                end
                lines[#lines + 1] = pl.name .. " (" .. string.format("%.1f", list[k][2] / 1000) .. " km): " ..
                    (#can > 0 and table.concat(can, ", ") or "nothing")
            end
            say(peer_id, "Closest cargo places: " .. table.concat(lines, "; ") .. ".")
            return
        end

        -- what's being asked for
        local count, mode, route, bad = nil, nil, false, nil
        local sizes = {}
        for _, w in ipairs(words) do
            if CARGO.COUNT_WORDS[w] then
                count = CARGO.COUNT_WORDS[w]
            elseif CARGO.ROUTE_WORDS[w] then
                route = true
            elseif CARGO.MODE_WORDS[w] then
                mode = CARGO.MODE_WORDS[w]
            elseif CARGO.ALIASES[w] then
                sizes[#sizes + 1] = CARGO.ALIASES[w]
            else
                bad = bad or w
            end
        end
        if bad then
            say(peer_id, "I don't know \"" .. bad .. "\". Try ?cargo [double|triple] [base|truck|ship|plane|train] " ..
                "[short|standard|extended|hc ...], or ?cargo route ship|plane. ?man cargo explains it all.")
            return
        end
        if route then
            mode = mode or "ship"
            if mode ~= "ship" and mode ~= "plane" then
                say(peer_id, "A route goes truck, then ship or plane, then truck again: ?cargo route ship or ?cargo route plane.")
                return
            end
        end
        mode = mode or "base"
        count = count or math.max(1, #sizes)
        if #sizes > count then
            say(peer_id, "That's " .. #sizes .. " sizes for " .. count .. " container" .. (count > 1 and "s" or "") ..
                ". Name one size per container, e.g. ?cargo double truck extended standard.")
            return
        end
        while #sizes < count do sizes[#sizes + 1] = CARGO.randomSize() end

        if job then
            -- only plain containers on a platform can be added to a job that's already out
            if route or job.legs or job.mode ~= mode or (mode ~= "base" and mode ~= "plane") then
                say(peer_id, "You're already on a job (" .. CARGO.MODES[job.mode].name .. " to " .. job.dest_name ..
                    "). Finish it, or ?cargo cancel first.")
                return
            end
            if CARGO.count(job) + #sizes > CONFIG.CARGO_MAX_PER_PLAYER then
                say(peer_id, "You've already got " .. CARGO.count(job) .. " containers out (the most is " ..
                    CONFIG.CARGO_MAX_PER_PLAYER .. "). Deliver some first, or ?cargo cancel to drop the job.")
                return
            end
        end

        local nowMs = server.getTimeMillisec()
        -- The cooldown is between jobs, not between the containers of one job.
        if not job then
            local waitMs = CONFIG.CARGO_COOLDOWN_SEC * 1000 - (nowMs - (p.lastCargoMs or -math.huge))
            if waitMs > 0 then
                say(peer_id, "Take a breather, you can pick up another job in " .. math.ceil(waitMs / 1000) .. "s.")
                return
            end
        end

        local placeId = CARGO.placeAt(px, pz)
        if not placeId then
            say(peer_id, "Cargo starts at a cargo place: every named place on Sawyer and Arid, and the ?tp places. " ..
                "?cargo places shows the closest ones.")
            return
        end
        local origin = CARGO.PLACES[placeId]
        local startMode = route and "truck" or mode
        if not CARGO.serves(origin, startMode) then
            say(peer_id, origin.name .. " doesn't do " .. CARGO.MODES[startMode].name .. " cargo" ..
                (startMode == "plane" and " (planes need an airfield)" or "") .. ". ?cargo places shows what each place can do.")
            return
        end

        -- where it's going
        local destId, legs
        if job then
            destId = job.dest
            if destId == placeId then
                say(peer_id, "This is where your containers are going! Pick up more somewhere else.")
                return
            end
        elseif route then
            for _ = 1, 30 do
                local hubs = {}
                for i, pl in ipairs(CARGO.PLACES) do
                    if pl.island == origin.island and i ~= placeId and CARGO.serves(pl, mode) then hubs[#hubs + 1] = i end
                end
                if #hubs == 0 then break end
                local hubA = hubs[math.random(1, #hubs)]
                local hubB = CARGO.pickDest(CARGO.PLACES[hubA], mode, CONFIG.CARGO_MIN_DISTANCE_KM, true)
                local final = hubB and CARGO.pickDest(CARGO.PLACES[hubB], "truck", CONFIG.CARGO_MIN_DISTANCE_KM)
                if final then
                    legs = { { mode = "truck", dest = hubA }, { mode = mode, dest = hubB }, { mode = "truck", dest = final } }
                    destId = hubA
                    break
                end
            end
        else
            destId = CARGO.pickDest(origin, mode)
        end
        if not destId then
            say(peer_id, "There's nowhere for " .. CARGO.MODES[mode].name .. " cargo to go from here" ..
                (route and " (a route needs a " .. (mode == "ship" and "port" or "airfield") .. " on this island and another island to go to)" or "") .. ".")
            return
        end
        if CARGO.activeCount() + #sizes > CONFIG.CARGO_MAX_ACTIVE then
            say(peer_id, "There's already a lot of cargo out on the map. Give it a few minutes and try again.")
            return
        end

        local plan, why = CARGO.plan(startMode, origin, sizes, mode == "plane" and not route)
        if not plan then
            say(peer_id, why)
            return
        end
        local carrier
        if plan.carrier then
            local cvid, cgid = CARGO.spawn(plan.carrier.comp, plan.carrier.m)
            if not cvid then
                dbgLog(1, "ERROR", "?cargo: " .. plan.carrier.kind .. " (component " .. tostring(plan.carrier.comp) ..
                    ") wouldn't spawn for " .. p.name)
                say(peer_id, "The " .. plan.carrier.kind .. " wouldn't spawn, so nothing changed. Try again in a moment.")
                return
            end
            carrier = { vid = cvid, gid = cgid, kind = plan.carrier.kind, fp = plan.carrier.fp }
        end
        local vids = {}
        for i, c in ipairs(plan.containers) do
            local vid = CARGO.spawn(c.comp, c.m)
            if not vid then
                for _, v in ipairs(vids) do safeServer("despawnVehicle", v, true) end
                if carrier then CARGO.dropCarriers({ carriers = { carrier } }) end
                dbgLog(1, "ERROR", "?cargo: spawnAddonVehicle failed for " .. p.name .. " (" .. c.size .. ", component " ..
                    tostring(c.comp) .. ")")
                say(peer_id, "The container wouldn't spawn, so nothing changed. Try again in a moment.")
                return
            end
            safeServer("setVehicleInvulnerable", vid, true)
            vids[i] = vid
        end

        local km = CARGO.km(origin, CARGO.PLACES[destId])
        if legs then
            km = 0
            local prev = origin
            for _, leg in ipairs(legs) do
                km = km + CARGO.km(prev, CARGO.PLACES[leg.dest])
                prev = CARGO.PLACES[leg.dest]
            end
        end
        local mult = CARGO.MODES[mode].mult * (legs and CARGO.ROUTE_BONUS or 1)
        local cap = CONFIG.CARGO_PAYOUT_CAP * (legs and 2 or 1)
        if not job then
            job = { mode = startMode, origin = placeId, dest = destId, dest_name = CARGO.PLACES[destId].name,
                owner_name = p.name, containers = {}, carriers = {}, legs = legs, leg = legs and 1 or nil }
            g_savedata.cargo[p.steam_id] = job
            p.lastCargoMs = nowMs
        end
        if carrier then job.carriers[#job.carriers + 1] = carrier end
        local used, total = {}, 0
        for _, c in pairs(job.containers) do used[c.mark] = true end
        for i, vid in ipairs(vids) do
            local size = plan.containers[i].size
            local mark = 1
            while used[mark] do mark = mark + 1 end
            used[mark] = true
            local payout = math.min(cap, math.floor((CONFIG.CARGO_PAYOUT_BASE + km * CONFIG.CARGO_PAYOUT_PER_KM) *
                CARGO.TYPES[size].mult * mult))
            total = total + payout
            job.containers[vid] = { size = size, payout = payout, origin = placeId, mark = mark }
            CARGO.byVid[vid] = p.steam_id
        end
        CARGO.drawMarkers(peer_id, job)

        local what = {}
        for _, c in ipairs(plan.containers) do what[#what + 1] = CARGO.TYPES[c.size].name end
        what = table.concat(what, " + ")
        local dest = CARGO.PLACES[destId]
        local msg
        if legs then
            msg = "Route job: " .. what .. ". Leg 1: truck them from here to " .. dest.name .. ". Leg 2: " ..
                CARGO.MODES[mode].name .. " to " .. CARGO.PLACES[legs[2].dest].name .. ". Leg 3: truck to " ..
                CARGO.PLACES[legs[3].dest].name .. ". The next carrier waits at each stop. $" .. fmtMoney(total) ..
                " for the whole trip (" .. string.format("%.1f", km) .. " km)."
        elseif startMode == "truck" then
            msg = what .. (#vids > 1 and " are" or " is") .. " locked onto SIBTaT trailers in the truck lanes here" ..
                (#vids > 1 and ", already coupled" or "") .. ". Back your SIBTaT tractor under the front trailer and drive to " ..
                dest.name .. " (" .. string.format("%.1f", km) .. " km) for $" .. fmtMoney(total) .. "."
        elseif startMode == "ship" then
            msg = what .. (#vids > 1 and " are" or " is") .. " locked onto a barge at the quay here. Tow it to " ..
                dest.name .. " (" .. string.format("%.1f", km) .. " km) for $" .. fmtMoney(total) .. "."
        elseif startMode == "train" then
            msg = what .. (#vids > 1 and " are" or " is") .. " on flatcars on the track here" ..
                (#vids > 1 and ", already coupled" or "") .. ". Couple your locomotive to the front car and take it to " ..
                dest.name .. " (" .. string.format("%.1f", km) .. " km) for $" .. fmtMoney(total) .. "."
        elseif startMode == "plane" then
            msg = "Air freight: " .. what .. " (light, no ballast) on the platform here. Fly it to " .. dest.name ..
                " (" .. string.format("%.1f", km) .. " km) for $" .. fmtMoney(total) .. "."
        else
            msg = what .. (#vids > 1 and " are" or " is") .. " waiting on the cargo platform here. Take " ..
                (#vids > 1 and "them" or "it") .. " to " .. dest.name .. " (#" .. destId .. ", " .. string.format("%.1f", km) ..
                " km) for $" .. fmtMoney(total) .. "."
        end
        notify(peer_id, "Cargo Job", msg .. " It's all on your map and pays the moment it's inside the circle.", "GREEN")
        dbgLog(4, "ECONOMY", p.name .. " took " .. what .. " (" .. (legs and "route " or "") .. mode .. ") from " ..
            origin.name .. " to " .. dest.name .. " for $" .. fmtMoney(total))
        return
    end

    if command == "?deliver" then
        if not CONFIG.ECONOMY_ENABLED then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            return
        end
        local job = g_savedata.cargo[p.steam_id]
        if not job then
            say(peer_id, "You don't have a cargo job. Go to a ?tp place and type ?cargo.")
            return
        end
        local nowMs, paid = server.getTimeMillisec(), 0
        local vids = {}
        for vid in pairs(job.containers) do vids[#vids + 1] = vid end
        for i = 1, #vids do
            if CARGO.check(p.steam_id, job, vids[i], nowMs) then paid = paid + 1 end
        end
        job = g_savedata.cargo[p.steam_id]
        if paid > 0 or not job then return end
        local teleported = 0
        for _, c in pairs(job.containers) do if c.teleported then teleported = teleported + 1 end end
        if teleported == CARGO.count(job) then
            say(peer_id, "Your cargo was teleported, and that doesn't count. It has to be driven, flown or sailed there.")
            return
        end
        local dist = CARGO.nearest(job)
        say(peer_id, "Not there yet: your closest container is " ..
            (dist and (string.format("%.1f", dist / 1000) .. " km") or "somewhere") .. " from " .. job.dest_name ..
            ". It has to be within " .. math.floor(CONFIG.CARGO_DELIVERY_RADIUS) .. " m. Check your map.")
        return
    end

    if command == "?tool" then
        if not arg1 then
            sendToolList(peer_id)
            return
        end
        local eqId = (arg2 == nil) and tonumber(arg1) or nil
        if not eqId then
            local parts = { tostring(arg1) }
            if arg2 then parts[#parts + 1] = tostring(arg2) end
            if arg3 then parts[#parts + 1] = tostring(arg3) end
            local query = table.concat(parts, " "):lower():gsub("_", " ")
            eqId = EQUIP.EQUIPMENT_BY_NAME[query]
        end
        if not eqId or not EQUIP.EQUIPMENT_NAMES[eqId] then
            say(peer_id, "I don't have anything called \"" .. tostring(arg1) .. "\". Type ?tool to see the list.")
            return
        end

        local fighting, left = inCombat(peer_id)
        if fighting then
            say(peer_id, "You're in the middle of a fight, ?tool opens up again in " .. left .. "s.")
            return
        end

        local price = CONFIG.ECONOMY_ENABLED and toolPrice(eqId) or 0
        if price > 0 and not hasBalance(p.steam_id, price) then
            say(peer_id, "The " .. toolLabel(eqId) .. " costs $" .. price .. " and you have $" ..
                fmtMoney(getBalance(p.steam_id)) .. ". Cargo jobs (?cargo) are a good way to earn more.")
            return
        end

        local charId, ok = server.getPlayerCharacterID(peer_id)
        if not ok or not charId then
            say(peer_id, "I can't find your character right now, try again in a second.")
            return
        end

        local slot, ok2
        if EQUIP.OUTFIT_IDS[eqId] then
            local wq, wearing = safeServerQuery("getCharacterItem", charId, 10)
            if wq and wearing == eqId then
                say(peer_id, "You're already wearing the " .. toolLabel(eqId) .. ", so I didn't charge you.")
                return
            end
            local queried, success = safeServerQuery("setCharacterItem", charId, 10, eqId, true, 100, 100)
            if queried and success then slot, ok2 = 10, true end
        else
            for candidate = 1, 9 do
                local queried, current = safeServerQuery("getCharacterItem", charId, candidate)
                if (not queried) or current == 0 or current == nil then
                    local setQueried, success = safeServerQuery("setCharacterItem", charId, candidate, eqId,
                        true, 100, 100)
                    if setQueried and success then
                        slot, ok2 = candidate, true
                        break
                    end
                end
            end
        end

        if ok2 then
            if price > 0 then deductBalance(p.steam_id, price) end
            say(peer_id, "Here's your " .. toolLabel(eqId) .. "!" ..
                (price > 0 and (" That was $" .. price .. ", you have $" .. fmtMoney(getBalance(p.steam_id)) .. " left.") or ""))
            dbgLog(4, "ECONOMY",
                p.name .. " got " .. EQUIP.EQUIPMENT_NAMES[eqId] .. " (" .. eqId .. ") in slot " .. slot ..
                (price > 0 and (" for $" .. price) or " (free)"))
        else
            say(peer_id, "Your hands are full, so I couldn't give you the " .. toolLabel(eqId) .. ". Nothing was charged.")
        end
        return
    end

    if command == "?warn" then
        if not canModerate(p) then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            dbgLog(3, "PERM", p.name .. " [" .. rankOf(p) .. "] denied ?warn, not admin/moderator")
            return
        end
        local target = resolveTarget(arg1)
        if not target then
            showCommandHelp(peer_id, "?warn")
            return
        end
        if not outranks(p, players[target]) then
            say(peer_id, "You can't do that to " .. players[target].name .. ", they're staff at your level or above.")
            return
        end
        warnPlayer(target, restOfLine(full_message, 2, nil), p.name)
        return
    end

    if command == "?kill" then
        if not canModerate(p) then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            dbgLog(3, "PERM", p.name .. " [" .. rankOf(p) .. "] denied ?kill, not admin/moderator")
            return
        end
        local target = resolveTarget(arg1)
        if not target then
            showCommandHelp(peer_id, "?kill")
            return
        end
        if not outranks(p, players[target]) then
            say(peer_id, "You can't do that to " .. players[target].name .. ", they're staff at your level or above.")
            return
        end
        local charId, ok = server.getPlayerCharacterID(target)
        if not ok or not charId then
            say(peer_id, "I can't find their character right now, try again in a second.")
            return
        end
        allowDeath(target, charId)
        if not safeServer("killCharacter", charId) then
            players[target].deathChar = nil
            say(peer_id, "Something went wrong there, give it another try in a second.")
            return
        end
        say(peer_id, players[target].name .. " has been killed.")
        notify(target, "Killed", "A moderator killed your character.", "RED")
        dbgLog(3, "MODERATION", p.name .. " ran ?kill -> " .. players[target].name)
        return
    end

    if command == "?ban" then
        if not canModerate(p) then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            dbgLog(3, "PERM", p.name .. " [" .. rankOf(p) .. "] denied ?ban, not admin/moderator")
            return
        end
        if not arg1 then
            showCommandHelp(peer_id, "?ban")
            return
        end

        local raw = tostring(arg1)
        local targetSteam, targetName, targetPeer
        if raw:match("^%d%d%d%d%d%d%d%d%d%d%d%d%d%d%d%d%d+$") then
            targetSteam, targetName = raw, raw
            targetPeer = steamToPeer[raw]
            if targetPeer and players[targetPeer] then targetName = players[targetPeer].name end
        else
            targetPeer = resolveTarget(arg1)
            if not targetPeer or not players[targetPeer] then
                say(peer_id, "Nobody here by that name. If they already left, use their 17-digit Steam ID instead.")
                return
            end
            targetSteam, targetName = players[targetPeer].steam_id, players[targetPeer].name
        end

        local targetRecord = targetPeer and players[targetPeer] or
            { steam_id = targetSteam, is_admin = adminSet[targetSteam] or CONFIG.ADMINS[targetSteam] }
        if not outranks(p, targetRecord) then
            say(peer_id, "You can't ban " .. targetName .. ", they're staff at your level or above.")
            return
        end

        local reason = restOfLine(full_message, 2, "No reason given")

        bannedSet[targetSteam] = true
        local removed = destroyAllGroupsOf(targetSteam)
        if targetPeer then safeServer("kickPlayer", targetPeer) end
        HTTP.moderation("ban", targetSteam, reason, p.name)
        broadcast("[MODERATION]", targetName .. " was banned by " .. p.name .. ". Reason: " .. reason)
        say(peer_id, targetName .. " is banned" .. (removed > 0 and (" and their " .. removed .. " vehicle" .. (removed == 1 and " was" or "s were") .. " removed.") or "."))
        dbgLog(2, "MODERATION", p.name .. " banned " .. targetName .. " (" .. targetSteam .. "): " .. reason)
        return
    end

    if command == "?unban" then
        if not canModerate(p) then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            dbgLog(3, "PERM", p.name .. " [" .. rankOf(p) .. "] denied ?unban, not admin/moderator")
            return
        end
        local raw = arg1 and tostring(arg1) or ""
        if not raw:match("^%d%d%d%d%d%d%d%d%d%d%d%d%d%d%d%d%d+$") then
            showCommandHelp(peer_id, "?unban")
            return
        end
        local wasBanned = bannedSet[raw] ~= nil or HTTP.tempbanned(raw)
        bannedSet[raw] = nil
        HTTP.tempbans[raw] = nil
        -- Lifted everywhere: PolarManager would otherwise ban them again when they join.
        HTTP.moderation("unban", raw, "unbanned in-game", p.name)
        say(peer_id, wasBanned and (raw .. " is unbanned and can join again.") or (raw .. " wasn't banned."))
        dbgLog(2, "MODERATION", p.name .. " unbanned " .. raw)
        return
    end

    if command == "?msg" then
        if not canModerate(p) then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            dbgLog(3, "PERM", p.name .. " [" .. rankOf(p) .. "] denied ?msg, not admin/moderator")
            return
        end
        local target = resolveTarget(arg1)
        local text = restOfLine(full_message, 2, nil)
        if not target or not text then
            showCommandHelp(peer_id, "?msg")
            return
        end
        announceTo("[PM from " .. p.name .. "]", "> " .. text, target)
        say(peer_id, "Sent to " .. players[target].name .. ": " .. text)
        dbgLog(3, "ADMIN", p.name .. " privately messaged " .. players[target].name .. ": " .. text)
        return
    end

    if not canAdmin(p) then
        if ADMIN_CMDS[command] then
            notify(peer_id, "Unknown Command", command .. " isn't a command. Type ?help to see what you can do.", "YELLOW")
            dbgLog(3, "PERM", p.name .. " [" .. rankOf(p) .. "] denied " .. command .. ", not admin")
            return
        end
    end

    if canAdmin(p) then
        if command == "?tpp" then
            local target = resolveTarget(arg1)
            if not target then
                showCommandHelp(peer_id, "?tpp")
                return
            end
            local m, ok = server.getPlayerPos(target)
            if not ok or not m then
                say(peer_id, "I can't tell where they are right now, try again in a second.")
                return
            end
            local tx, ty, tz = matrix.position(m)
            if not safeServer("setPlayerPos", peer_id, m) then
                say(peer_id, "Teleporting isn't working on this server right now.")
                return
            end
            pendingTpVerify[peer_id] = {
                watcher   = peer_id,
                target    = { tx, ty, tz },
                verify_ms = server.getTimeMillisec() + CONFIG.TP_VERIFY_DELAY_MS,
                kind      = "tpp",
                label     = players[target].name,
            }
            dbgLog(4, "ADMIN", p.name .. " ?tpp -> " .. players[target].name .. " issued, awaiting confirmation")
            return
        end

        if command == "?bring" then
            local target = resolveTarget(arg1)
            if not target then
                showCommandHelp(peer_id, "?bring")
                return
            end
            local m, ok = server.getPlayerPos(peer_id)
            if not ok or not m then
                say(peer_id, "I can't tell where you are right now, try again in a second.")
                return
            end
            local tx, ty, tz = matrix.position(m)
            if not safeServer("setPlayerPos", target, m) then
                say(peer_id, "Teleporting isn't working on this server right now.")
                return
            end
            -- A frozen player stays frozen, just at the new spot, instead of snapping straight back.
            if frozen[target] and frozen[target].mode == "spot" then frozen[target].pos = m end
            pendingTpVerify[target] = {
                watcher   = peer_id,
                target    = { tx, ty, tz },
                verify_ms = server.getTimeMillisec() + CONFIG.TP_VERIFY_DELAY_MS,
                kind      = "bring",
                label     = players[target].name,
            }
            dbgLog(4, "ADMIN", p.name .. " ?bring -> " .. players[target].name .. " issued, awaiting confirmation")
            return
        end

        if command == "?freeze" then
            local target = resolveTarget(arg1)
            if not target then
                showCommandHelp(peer_id, "?freeze")
                return
            end
            if not outranks(p, players[target]) then
                say(peer_id, "You can't do that to " .. players[target].name .. ", they're staff at your level or above.")
                return
            end
            local m, ok = server.getPlayerPos(target)
            if not ok then
                say(peer_id, "I can't tell where they are right now, try again in a second.")
                return
            end
            frozen[target] = { mode = "spot", pos = m }
            say(peer_id, players[target].name .. " is frozen in place. Use ?unfreeze to let them go.")
            notify(target, "Frozen", "An admin froze you in place. Hang tight.", "RED")
            dbgLog(3, "ADMIN", p.name .. " ran ?freeze -> " .. players[target].name)
            return
        end

        if command == "?hold" then
            local target = resolveTarget(arg1)
            if not target then
                showCommandHelp(peer_id, "?hold")
                return
            end
            if not outranks(p, players[target]) then
                say(peer_id, "You can't do that to " .. players[target].name .. ", they're staff at your level or above.")
                return
            end
            frozen[target] = { mode = "front", anchor = peer_id }
            say(peer_id, "Now holding " .. players[target].name .. " in front of you. Use ?unfreeze to let them go.")
            notify(target, "Held", "An admin is keeping you in front of them. Hang tight.", "RED")
            dbgLog(3, "ADMIN", p.name .. " ran ?hold -> " .. players[target].name)
            return
        end

        if command == "?unfreeze" then
            local target = resolveTarget(arg1)
            if not target then
                showCommandHelp(peer_id, "?unfreeze")
                return
            end
            if frozen[target] then
                frozen[target] = nil
                say(peer_id, players[target].name .. " is free to go.")
                notify(target, "Released", "You're free to go.", "YELLOW")
                dbgLog(3, "ADMIN", p.name .. " ran ?unfreeze -> " .. players[target].name)
            else
                say(peer_id, "They aren't frozen or held.")
            end
            return
        end

        if command == "?crash" then
            local target = resolveTarget(arg1)
            if not target then
                showCommandHelp(peer_id, "?crash")
                return
            end
            if not outranks(p, players[target]) then
                say(peer_id, "You can't do that to " .. players[target].name .. ", they're staff at your level or above.")
                return
            end
            local nan = 0 / 0
            if not safeServer("setPlayerPos", target, matrix.translation(nan, nan, nan)) then
                say(peer_id, "That didn't work, teleporting isn't available on this server.")
                return
            end
            broadcast("[Server]", p.name .. " removed " .. players[target].name .. " from the world.")
            dbgLog(3, "ADMIN", p.name .. " ran ?crash -> " .. players[target].name)
            return
        end

        if command == "?revoke" then
            local target = resolveTarget(arg1)
            if not target then
                showCommandHelp(peer_id, "?revoke")
                return
            end
            if not outranks(p, players[target]) then
                say(peer_id, "You can't do that to " .. players[target].name .. ", they're staff at your level or above.")
                return
            end
            local tp = players[target]
            tp.authed = false
            tp.revoked = true
            g_savedata.revoked[tp.steam_id] = true
            server.removeAuth(target)
            local removed = destroyAllGroupsOf(tp.steam_id)
            say(peer_id, tp.name .. " can't build until they type ?auth" .. (removed > 0 and (", and their " .. removed .. " vehicle" .. (removed == 1 and " was" or "s were") .. " removed.") or "."))
            notify(target, "Building Locked", "An admin locked your building and removed your vehicles. Type ?auth to unlock it again.", "RED")
            refreshUI(target, lastPlayerCount)
            dbgLog(3, "ADMIN", p.name .. " ran ?revoke -> " .. tp.name .. " (removed " .. removed .. ")")
            return
        end

        if command == "?dsp" or command == "?despawn" then
            local sub = arg1 and tostring(arg1):lower() or nil
            if sub == "a" or sub == "all" then
                -- Engine-level wipe: clears every player-spawned vehicle on the server, including any
                -- this script never tracked (orphans from a crash, a reload, or another addon).
                if not safeServer("cleanVehicles") then
                    say(peer_id, "That didn't work, clearing all vehicles isn't available on this server.")
                    return
                end
                for gid in pairs(groups) do removeGroupMarker(gid) end
                groups, vehicleToGroup, vehicleCost, vehicleVoxels = {}, {}, {}, {}
                spawnAnalysis, pendingVtpVerify = {}, {}
                blockedGroups, pendingApply, pendingDestroy = {}, {}, {}
                LAG.critQueue, LAG.verify = nil, nil
                g_savedata.groups = {}
                broadcast("[Server]", p.name .. " cleared every vehicle on the server.")
                dbgLog(2, "ADMIN", p.name .. " ran " .. command .. " all, server-wide vehicle wipe")
                return
            end
            local target = resolveTarget(arg1)
            if not target then
                showCommandHelp(peer_id, "?despawn")
                return
            end
            if not outranks(p, players[target]) then
                say(peer_id, "You can't do that to " .. players[target].name .. ", they're staff at your level or above.")
                return
            end
            local tp = players[target]
            local removed = destroyAllGroupsOf(tp.steam_id)
            say(peer_id, removed == 0 and (tp.name .. " doesn't have anything spawned.") or ("Removed " .. tp.name .. "'s " .. (removed == 1 and "vehicle." or (removed .. " vehicles."))))
            if removed > 0 then
                notify(target, "Vehicles Removed", "An admin removed your vehicles.", "YELLOW")
            end
            dbgLog(3, "ADMIN", p.name .. " ran " .. command .. " -> " .. tp.name .. " (removed " .. removed .. ")")
            return
        end

        if command == "?setlimit" then
            if arg2 == nil then
                local n = tonumber(arg1)
                if not n or n < 1 then
                    showCommandHelp(peer_id, "?setlimit")
                    return
                end
                if n > CONFIG.MAX_LIMIT then
                    say(peer_id, "The most you can set is " .. CONFIG.MAX_LIMIT .. ", so I used that.")
                    n = CONFIG.MAX_LIMIT
                end
                globalLimit = math.floor(n)
                g_savedata.globalLimit = globalLimit
                say(-1, "Everyone can now have " .. globalLimit .. " vehicle" .. (globalLimit == 1 and "" or "s") .. " out at once.")
                dbgLog(3, "ADMIN", p.name .. " ran ?setlimit -> global " .. globalLimit)
                for _, pl in pairs(players) do enforceLimit(pl.steam_id) end
                return
            end

            local target = resolveTarget(arg1)
            local n = tonumber(arg2)
            if not target or not n then
                showCommandHelp(peer_id, "?setlimit")
                return
            end
            if n < 1 then
                say(peer_id, "The limit has to be at least 1.")
                return
            end
            if n > CONFIG.MAX_LIMIT then
                say(peer_id, "The most you can set is " .. CONFIG.MAX_LIMIT .. ", so I used that.")
                n = CONFIG.MAX_LIMIT
            end
            players[target].limit = math.floor(n)
            g_savedata.limits[players[target].steam_id] = players[target].limit
            say(peer_id, players[target].name .. " can now have " .. players[target].limit .. " vehicles out.")
            say(target, "An admin changed your limit: you can have " .. players[target].limit .. " vehicles out at once.")
            dbgLog(3, "ADMIN", p.name .. " ran ?setlimit -> " .. players[target].name .. " = " .. players[target].limit)
            enforceLimit(players[target].steam_id)
            return
        end

        if command == "?nuke" or command == "?hypernuke" or command == "?meganuke" then
            if not server.dlcWeapons() then
                say(peer_id, "Nukes need the Search and Destroy DLC, and it isn't enabled here.")
                return
            end
            local m, err, victim = resolveNukeTarget(arg1, arg2)
            if not m then
                say(peer_id, err)
                showCommandHelp(peer_id, command)
                return
            end
            if victim and victim.steam_id ~= p.steam_id and not outranks(p, victim) then
                say(peer_id, "You can't nuke staff at your level or above, or their vehicles.")
                return
            end
            local tier = command:sub(2)
            queueNuke(tier, m)
            broadcast("[Server]", p.name .. " launched a " .. tier .. ". Take cover!")
            dbgLog(3, "ADMIN", p.name .. " ran ?" .. tier .. " at " .. tostring(arg1) .. " " .. tostring(arg2))
            return
        end

        if command == "?flares" then
            local count = 0
            for object_id in pairs(looseEquipment) do
                if safeServer("despawnObject", object_id, true) then
                    looseEquipment[object_id] = nil
                    count = count + 1
                end
            end
            say(peer_id, count == 0 and "There was nothing lying around to clean up." or ("Cleaned up " .. count .. " dropped item" .. (count == 1 and "" or "s") .. "."))
            dbgLog(3, "ADMIN", p.name .. " ran ?flares, despawned " .. count)
            return
        end

        if command == "?announce" then
            local msg = restOfLine(full_message, 1, nil)
            if not msg then
                showCommandHelp(peer_id, "?announce")
                return
            end
            broadcast("[" .. CONFIG.SERVER_NAME .. "]", msg)
            for pid in pairs(players) do
                notify(pid, "Announcement", msg, "GREEN")
            end
            dbgLog(3, "ADMIN", p.name .. " ran ?announce -> " .. msg)
            return
        end

        if command == "?dbg" then
            local raw = arg1 and tostring(arg1):lower() or "0"
            local n = (raw == "off") and 0 or tonumber(raw)
            if not n or n < 0 or n > 5 then
                showCommandHelp(peer_id, "?dbg")
                return
            end
            p.dbgLevel = math.floor(n)
            if p.dbgLevel == 0 then
                say(peer_id, "Debug messages are off.")
            else
                say(peer_id, "Showing debug messages up to level " .. p.dbgLevel .. " (1 is only the important stuff, 5 is everything).")
            end
            dbgLog(3, "ADMIN", p.name .. " ran ?dbg -> level " .. p.dbgLevel)
            return
        end

        if command == "?perf" then
            local applyQ = 0
            for _ in pairs(pendingApply) do applyQ = applyQ + 1 end
            local curveText
            if TIMER.tpsNow < CONFIG.ANTILAG_CRITICAL_TPS then
                local sustainedSec = TIMER.criticalWasHealthy and 0 or
                    (server.getTimeMillisec() - TIMER.criticalSinceMs) / 1000
                curveText = "antilag CRITICAL | sustained " .. string.format("%.1f", sustainedSec) .. "/" ..
                    CONFIG.ANTILAG_CRITICAL_SUSTAIN_SEC .. "s"
            elseif TIMER.tpsNow < normalTpsThreshold() then
                curveText = "antilag NORMAL | slow windows " .. LAG.slowWindows .. "/" ..
                    CONFIG.ANTILAG_CONFIRM_WINDOWS .. " (threshold " .. normalTpsThreshold() .. ")"
            else
                curveText = "antilag idle (tps healthy, threshold " .. normalTpsThreshold() .. ")"
            end
            local nowMs = server.getTimeMillisec()
            if nowMs < LAG.backoffUntilMs then
                curveText = curveText .. " | paused " .. math.ceil((LAG.backoffUntilMs - nowMs) / 1000) ..
                    "s after " .. LAG.ineffective .. " cull(s) that didn't help"
            end
            if LAG.verify then curveText = curveText .. " | judging last cull" end
            if LAG.uselessTps then
                curveText = curveText .. " | known non-vehicle lag at " .. string.format("%.1f", LAG.uselessTps) ..
                    " TPS, culling only if it gets worse"
            end
            if LAG.forcedTps then curveText = curveText .. " | TPS FORCED by root" end
            announceTo("[PERF]",
                "TPS " ..
                string.format("%.1f", TIMER.tpsNow) .. " (avg " .. string.format("%.1f", TIMER.tpsAvg) .. ") | " ..
                "script " .. math.floor(LAG.scriptShare * 100 + 0.5) .. "% of time | " ..
                (LAG.lastWindowHitch and "last window was a hitch | " or "") ..
                "applyQueue " ..
                applyQ .. " | nukeQueue " .. #nukeQueue .. " | players " .. lastPlayerCount .. " | " .. curveText,
                peer_id)
            return
        end

        if command == "?workshop" then
            local a1 = arg1 and tostring(arg1):lower() or nil
            if not a1 then
                local names = {}
                for sid in pairs(g_savedata.workshopAllowed) do
                    local peer = steamToPeer[sid]
                    names[#names + 1] = (peer and players[peer] and players[peer].name) or sid
                end
                table.sort(names)
                say(peer_id, (g_savedata.workshopAll and "Workshop vehicles are allowed for everyone." or
                    "Workshop vehicles are off for everyone.") ..
                    (#names > 0 and (" Exceptions: " .. table.concat(names, ", ") .. ".") or ""))
                return
            end
            if a1 == "on" or a1 == "off" then
                g_savedata.workshopAll = (a1 == "on")
                broadcast("[Server]", a1 == "on" and "Workshop vehicles are allowed for everyone now. Have fun!" or
                    "Workshop vehicles are off again. Back to building your own!")
                for pid in pairs(players) do refreshUI(pid, lastPlayerCount) end
                dbgLog(2, "ADMIN", p.name .. " set workshop for everyone -> " .. a1)
                return
            end
            local raw = tostring(arg1)
            local steam, name, target
            if raw:match("^%d%d%d%d%d%d%d%d%d%d%d%d%d%d%d%d%d+$") then
                steam, target = raw, steamToPeer[raw]
                name = (target and players[target] and players[target].name) or raw
            else
                target = resolveTarget(arg1)
                if not target then
                    say(peer_id, "I can't find anyone by that name. For someone offline, use their 17-digit Steam ID.")
                    return
                end
                steam, name = players[target].steam_id, players[target].name
            end
            local mode = arg2 and tostring(arg2):lower() or nil
            local allow
            if mode == "on" then
                allow = true
            elseif mode == "off" then
                allow = false
            elseif mode == nil then
                allow = not g_savedata.workshopAllowed[steam]
            else
                showCommandHelp(peer_id, "?workshop")
                return
            end
            g_savedata.workshopAllowed[steam] = allow or nil
            say(peer_id, name .. (allow and " can spawn workshop vehicles now." or " can't spawn workshop vehicles anymore."))
            if target and players[target] then
                notify(target, "Workshop", allow and "An admin is letting you spawn workshop vehicles. Enjoy!" or
                    "Workshop vehicles are off for you again.", allow and "GREEN" or "YELLOW")
                refreshUI(target, lastPlayerCount)
            end
            dbgLog(2, "ADMIN", p.name .. " set workshop for " .. name .. " (" .. steam .. ") -> " .. tostring(allow))
            return
        end

        if command == "?antilag" then
            if arg1 == nil then
                CONFIG.ANTILAG_ENABLED = not CONFIG.ANTILAG_ENABLED
                g_savedata.antilagEnabled = CONFIG.ANTILAG_ENABLED
                say(peer_id, "Antilag is now " .. onOff(CONFIG.ANTILAG_ENABLED) .. ".")
                dbgLog(2, "ADMIN", p.name .. " toggled antilag -> " .. onOff(CONFIG.ANTILAG_ENABLED))
                return
            end

            if tostring(arg1):lower() == "trigger" then
                local top = cullCandidates(false)[1]
                if not top then
                    say(peer_id, "There's nothing to remove right now: no active vehicle has been out long enough.")
                    return
                end
                local worst, worstCost = top.gid, top.ec
                if pendingDestroy[worst] then
                    say(peer_id, ownerName(groups[worst]) .. "'s vehicle is already counting down.")
                    return
                end
                local worstOwnerPeer = steamToPeer[groups[worst].owner_steam]
                say(peer_id, "Removing " .. ownerName(groups[worst]) .. "'s vehicle #" .. worst .. " (lag cost " ..
                    fmtCost(worstCost) .. ") in " .. CONFIG.ANTILAG_COUNTDOWN_SEC .. "s.")
                if worstOwnerPeer then
                    notify(worstOwnerPeer, "Vehicle Removed",
                        "An admin is clearing some lag, and your vehicle is the heaviest thing running. It'll be " ..
                        "removed in " .. CONFIG.ANTILAG_COUNTDOWN_SEC .. "s.", "ORANGE")
                end
                scheduleGroupDestroy(worst, worstOwnerPeer, "manually triggered by admin",
                    "manual trigger", false)
                dbgLog(3, "ADMIN", p.name .. " manually triggered antilag on group " .. worst ..
                    " (" .. ownerName(groups[worst]) .. ", cost " .. fmtCost(worstCost) .. ")")
                return
            end

            local n = tonumber(arg1)
            if not n then
                showCommandHelp(peer_id, "?antilag")
                return
            end
            n = math.floor(math.max(10, math.min(50, n)))
            TIMER.antilagNormalTps = n
            g_savedata.antilagNormalTps = n
            say(peer_id, "Antilag now steps in when the server drops below " .. n .. " TPS.")
            dbgLog(3, "ADMIN", p.name .. " set antilag normal threshold to " .. n)
            return
        end
    end

    if not KNOWN_CMDS[command] then
        sayUnknownCommand(peer_id, command, p)
        dbgLog(3, "CMD", p.name .. " [" .. rankOf(p) .. "] used unknown command " .. command)
    end
end

--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- ENGINE ENTRY POINTS
--━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
-- Every callback the engine can invoke is one of these thin wrappers, never the real logic
-- directly, so a single bad tick or bad command can't take the rest of the session down with it.

function onCreate(is_world_create) protectedCall("onCreate", onCreate_impl, is_world_create) end

function onPlayerJoin(steam_id, name, peer_id, is_admin, is_auth)
    protectedCall("onPlayerJoin", onPlayerJoin_impl, steam_id, name, peer_id, is_admin, is_auth)
end

function onPlayerLeave(steam_id, name, peer_id, is_admin, is_auth)
    protectedCall("onPlayerLeave", onPlayerLeave_impl, steam_id, name, peer_id, is_admin, is_auth)
end

function onPlayerDie(steam_id, name, peer_id, is_admin, is_auth)
    protectedCall("onPlayerDie", onPlayerDie_impl, steam_id, name, peer_id, is_admin, is_auth)
end

function onEquipmentDrop(character_object_id, equipment_object_id, equipment_id)
    protectedCall("onEquipmentDrop", onEquipmentDrop_impl,
        character_object_id, equipment_object_id, equipment_id)
end

function onObjectLoad(object_id) protectedCall("onObjectLoad", onObjectLoad_impl, object_id) end

function httpReply(port, request, reply)
    protectedCall("httpReply", httpReply_impl, port, request, reply)
end

function onTick(game_ticks) protectedCall("onTick", onTick_impl, game_ticks) end

function onGroupSpawn(group_id, peer_id, x, y, z, group_cost)
    protectedCall("onGroupSpawn", onGroupSpawn_impl, group_id, peer_id, x, y, z, group_cost)
end

function onVehicleSpawn(vehicle_id, peer_id, x, y, z, group_cost, group_id)
    protectedCall("onVehicleSpawn", onVehicleSpawn_impl,
        vehicle_id, peer_id, x, y, z, group_cost, group_id)
end

function onVehicleDespawn(vehicle_id, peer_id)
    protectedCall("onVehicleDespawn", onVehicleDespawn_impl, vehicle_id, peer_id)
end

function onVehicleLoad(vehicle_id) protectedCall("onVehicleLoad", onVehicleLoad_impl, vehicle_id) end

-- A cargo container the game itself teleports (map vehicle teleport, workbench) voids its job's pay.
function onVehicleTeleport(vehicle_id, peer_id, x, y, z)
    local cargoOwner = CARGO.byVid[vehicle_id]
    local job = cargoOwner and g_savedata.cargo[cargoOwner]
    if job and job.containers[vehicle_id] then job.containers[vehicle_id].teleported = true end
end

function onVehicleDamaged(vehicle_id, damage_amount, voxel_x, voxel_y, voxel_z, body_index)
    protectedCall("onVehicleDamaged", onVehicleDamaged_impl, vehicle_id, damage_amount)
end

function onChatMessage(peer_id, sender_name, message)
    protectedCall("onChatMessage", onChatMessage_impl, peer_id, sender_name, message)
end

function onCustomCommand(full_message, peer_id, is_admin, is_auth, command, arg1, arg2, arg3)
    protectedCall("onCustomCommand", onCustomCommand_impl,
        full_message, peer_id, is_admin, is_auth, command, arg1, arg2, arg3)
end
