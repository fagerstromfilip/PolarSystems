//! PolarScript (the Stormworks addon, `polarscript/`) under test, in a vendored Lua 5.4, so no
//! system Lua is needed. Runs PolarScript's own suite (`polarscript/tests/suite.lua`, the same
//! as `lua tests/suite.lua script.lua`). The flows against PolarManager are covered by the
//! Kotlin `ServerTest`.

use std::path::PathBuf;

use mlua::{Lua, Table};

fn polarscript_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../polarscript")
}

/// A Lua state prepared like the `lua` command line for a script in `polarscript/tests`:
/// `arg`, `print` collected into `OUTPUT`, a `debug.traceback` stand-in (mlua opens `debug`
/// only in unsafe mode) and an `os.exit` that only records `EXIT_CODE`.
fn lua_for(script: &str, args: &[&str]) -> mlua::Result<Lua> {
    let lua = Lua::new();
    lua.load(
        r##"
        OUTPUT = {}
        print = function(...)
            local t = {}
            for i = 1, select("#", ...) do t[#t + 1] = tostring((select(i, ...))) end
            OUTPUT[#OUTPUT + 1] = table.concat(t, "\t")
        end
        debug = debug or { traceback = function(m) return tostring(m) end }
        os.exit = function(code) EXIT_CODE = code end
        "##,
    )
    .set_name("prelude")
    .exec()?;
    let arg: Table = lua.create_table()?;
    arg.set(0, script)?;
    for (i, a) in args.iter().enumerate() {
        arg.set(i + 1, *a)?;
    }
    lua.globals().set("arg", arg)?;
    Ok(lua)
}

fn output(lua: &Lua) -> String {
    let lines: Vec<String> = lua
        .globals()
        .get::<Table>("OUTPUT")
        .and_then(|t| t.sequence_values::<String>().collect())
        .unwrap_or_default();
    lines.join("\n")
}

#[test]
fn polarscript_suite_passes() {
    let dir = polarscript_dir();
    let suite = dir.join("tests/suite.lua");
    let script = dir.join("script.lua");
    let suite_s = suite.to_str().unwrap();
    let lua = lua_for(suite_s, &[script.to_str().unwrap()]).unwrap();
    let source = std::fs::read_to_string(&suite).unwrap();
    let result = lua.load(source).set_name("@suite.lua").exec();
    let out = output(&lua);
    result.unwrap_or_else(|e| panic!("suite.lua failed to run: {e}\n{out}"));
    let code: Option<i64> = lua.globals().get("EXIT_CODE").unwrap();
    assert_eq!(code, Some(0), "PolarScript suite failed:\n{out}");
}
