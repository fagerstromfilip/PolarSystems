# Introduction

PolarSystems is a set of open-source tools for running game communities: **PolarBot**, a
Discord bot that catches scams and helps moderators; **PolarManager**, which runs and connects
game servers; and the in-game parts for Minecraft (**PolarCraft**) and Stormworks
(**PolarScript**). Everything is AGPL-3.0-or-later and self-hosted: you run it on your own
machine, and no message, player or server data is sent anywhere else.

These docs are for **anyone who runs it**, not only the PolarSystems community. Commands and
host names such as `bot.example.org` are examples: use your own.

> **Manual guides are Linux-only.** The step-by-step guides are written and tested for Linux
> with systemd (Debian, Ubuntu and Fedora; where commands differ, both are shown). To install on
> **Windows 10/11 or macOS**, use [PolarInstall](polarinstall/install.md): one line in a terminal
> (it also works on Linux).

## Pick your level

You choose how much you want to do yourself. Every level installs the same thing in the same
way; they differ only in who types the commands.

| Level | How | Who it is for | Pages you use | Available |
|---|---|---|---|---|
| **Ultra-manual** | You read what everything is and does and build the installation yourself. No steps. | Experienced admins who want the building blocks | *How it works* and *Reference* of each component | ✅ PolarBot |
| **Manual** | Every step as exact commands with an explanation and the expected output. No installer. | People who want to know and control everything | *Install (manual)*, *Configure*, *Update*, *Back up and restore*, *Roll back*, *Uninstall*, *Troubleshooting* | ✅ PolarBot |
| **Plan** | `--plan` asks its questions, then prints the exact commands it *would* run (the same as the manual pages) and changes nothing. | Reviewing before trusting a tool; copying into your own automation | [PolarInstall](polarinstall/install.md#plan-the-exact-commands-nothing-changed) | ✅ PolarBot, PolarManager (Linux) |
| **Guided** | One line in a terminal opens a menu that asks every choice, shows a sensible default and explains it. | Most owners | [PolarInstall](polarinstall/install.md#the-menu) | ✅ PolarBot, PolarManager (Linux) |
| **Express** | `--express` asks only what nobody can choose for you: the Discord bot token. | "Just make it work" | [PolarInstall](polarinstall/install.md#express-plan-and-unattended) | ✅ PolarBot |
| **Unattended** | `--components polarbot --token-file F --yes` | Scripts and reinstalls | [PolarInstall](polarinstall/install.md#unattended) | ✅ PolarBot, PolarManager (Linux) |

The levels build on each other: the *Reference* pages are generated from the source code (a
test fails when they and the code differ), the manual pages explain each step against them,
and the installer runs exactly the manual steps. Whatever level you start at, you can
always look one level down to see what is really happening.

## How the pages are organised

Every component has the same set of pages:

- **Overview**: what it is and what it needs.
- **How it works**: architecture, what talks to what and why, data flows, the security model.
- **Reference**: every command, option, config key, credential, file, database table and exit
  code. Generated from the code.
- **Install (manual)**, **Configure**, **Update**, **Back up and restore**, **Roll back**,
  **Uninstall** and **Troubleshooting**.

Pages that apply to everything: [Privacy and data](privacy.md), [Security](security.md) and the
[Changelog](changelog.md).

## Getting help

Open an issue at <https://github.com/fagerstromfilip/PolarSystems/issues>, or write to
**contact@polarsystems.net** (also for data-protection questions). Report security problems
privately as described in [Security](security.md).
