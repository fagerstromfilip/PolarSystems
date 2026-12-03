# Get PolarSystems

PolarInstall installs PolarBot, and on Linux PolarManager, with one line. It works on Windows 10 and 11 (64-bit),
macOS and Linux with systemd 250 or newer. Before you start, create a Discord application and copy its bot token. The
[PolarInstall guide](https://docs.polarsystems.net/polarinstall/install.html) shows how.

## macOS and Linux

Open a terminal and run this as your normal user:

```sh
curl -fsSL https://get.polarsystems.net/install.sh | sh
```

## Windows

Open PowerShell as Administrator and run:

```powershell
[Net.ServicePointManager]::SecurityProtocol='Tls12'; irm https://get.polarsystems.net/install.ps1 | iex
```

## What the commands do

1. They check your system.
2. They download a pinned Java runtime and check its SHA-256.
3. They download `polarinstall.jar` and check its SHA-256.
4. They run it. PolarInstall asks what to install and for your bot token in a hidden prompt.

Every file is checked against a SHA-256 value before anything runs. Nothing runs that does not match.

## Read it first

You can download the script, read it, then run it:

```sh
curl -fsSLO https://get.polarsystems.net/install.sh
less install.sh
sh install.sh
```

To see the exact commands without changing anything, add `--plan`. The
[PolarInstall guide](https://docs.polarsystems.net/polarinstall/install.html) covers options, updating and
troubleshooting.

## Verify

To check a release by hand, compare each file with `SHA256SUMS`. See
[Verify a release](https://docs.polarsystems.net/security/verify-release.html) for the steps and for what the
checksums do not prove.

The source code is at <https://github.com/fagerstromfilip/PolarSystems>.
