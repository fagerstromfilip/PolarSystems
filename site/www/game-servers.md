# Game servers

PolarSystems has three parts for game servers. They are for Minecraft and Stormworks.

## PolarManager

PolarManager runs on the game server machine. It is in production on Linux today. It runs game servers as systemd
units and connects PolarBot, Minecraft and Stormworks. Its documentation is not written yet; see
[PolarManager](https://docs.polarsystems.net/coming/polarmanager.html) in the docs.

## PolarScript

PolarScript is a Stormworks server addon: vehicle limits, anti-lag, economy and moderation. It is imported into the
repository and is being connected to PolarManager.

## PolarCraft

PolarCraft is a Minecraft (Paper) plugin: account linking, chat relay, moderation and ranks. It is in design.

## What is planned

Guides for installing the game servers themselves are planned, with PolarInstall setting them up for you. Third-party
downloads will be pinned by version and SHA-256. Installing a Minecraft server means accepting the Minecraft EULA,
which only you can do.

Controlling game servers from a dashboard is coming. It is not live yet. See the
[game servers page in the docs](https://docs.polarsystems.net/coming/game-servers.html).
