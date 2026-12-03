# Update PolarBot

An update is: get the new source, build the jar, back up the database, keep the old jar, install
the new one, start it. The database backup and the old jar are what make a
[rollback](rollback.md) possible: a new version may add database migrations, and an older
version refuses to start on a database a newer one has migrated.

Read the [Changelog](../changelog.md) first: it says what changed and whether anything needs
your attention. (0.5.0 adds a database migration, so keep the backup from the update: it is the
only way back to 0.4.0, see [Roll back](rollback.md#going-back-from-050-to-040). It also can read the
text in screenshots if `tesseract-ocr` is installed on the server, see
[Install, optional step](install.md#optional-reading-text-in-images).) (Updating from 0.3.x, the Rust version, to 0.4.0, the Kotlin one, also needs Java
on the server: [Install, step 3](install.md#3-install-java-on-the-server).)

## 1. Get and build the new version (on your computer)

In the clone you built from ([Install, step 4](install.md#4-get-the-source-and-build-the-jar-on-your-computer)):

```sh
cd ~/PolarSystems
OLD="$(git rev-parse HEAD)"
git fetch --tags origin
git checkout "$(git describe --tags --abbrev=0 --match 'v[0-9]*' origin/HEAD)"
git log -1 --oneline
./gradlew :polarbot:shadowJar -Ppolarbot.channel=stable \
  -Ppolarbot.gitRev="$(git rev-parse --short HEAD)" -Ppolarbot.buildDate="$(date -u +%Y-%m-%d)"
```

`OLD` remembers the commit you built last. The build ends with `BUILD SUCCESSFUL`; the jar is
`kt/polarbot/build/libs/polarbot.jar`. Copy it and the `deploy/` folder to the server as in
[Install, step 5](install.md#5-copy-the-jar-to-the-server).

To see whether this update changes the database:

```sh
git diff --stat "$OLD" HEAD -- kt/polarbot/migrations
```

Any output means new migrations: after the update, rolling back needs the database backup
from the next step.

## 2. Back up, keep the old jar, install

On the server:

```sh
sudo systemctl stop polarbot
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
sudo install -d -m 0700 /var/backups/polarbot
sudo cp -a /var/lib/private/polarbot/polarbot.db "/var/backups/polarbot/polarbot-$STAMP.db"
sudo cp -a /var/lib/private/polarbot/polarbot.db-wal "/var/backups/polarbot/polarbot-$STAMP.db-wal" 2>/dev/null || true
sudo cp -a /var/lib/private/polarbot/polarbot.db-shm "/var/backups/polarbot/polarbot-$STAMP.db-shm" 2>/dev/null || true
sudo cp -a /opt/polarbot/polarbot.jar /opt/polarbot/polarbot.jar.prev
sudo install -m 0644 ~/PolarSystems/polarbot.jar /opt/polarbot/polarbot.jar
```

- The bot is stopped first, so the database is not written while it is copied.
- The database lives in `/var/lib/private/polarbot` (systemd's private directory for
  `DynamicUser` services; `/var/lib/polarbot` points there). The `-wal` and `-shm` files are
  SQLite's write-ahead log; they exist only sometimes and are copied along when they do.
- `/opt/polarbot/polarbot.jar.prev` is the jar you are replacing.

If the unit file changed in this release (`git diff "$OLD" HEAD -- deploy/polarbot-jvm.service`
prints something), install it too:

```sh
sudo install -m 0644 ~/PolarSystems/deploy/polarbot-jvm.service /etc/systemd/system/polarbot.service
sudo systemctl daemon-reload
```

(If you removed the OAuth credential lines from your unit, remove them again.)

## 3. Start and check

```sh
sudo systemctl start polarbot
sudo journalctl -u polarbot -n 30 --no-pager
```

The first line shows the new version and commit (`starting polarbot version="…" rev="…"`),
then `connected` and `registered global commands`. `/about` in Discord shows the same version.
About 30 seconds after the start, each server gets one "PolarBot updated to vX.Y.Z" notice
with that version's changelog, in its staff announcements channel (once per version, never
again after a restart).

When you update from 0.3.x to 0.4.0, copy the backup made by that update to a safe place
(`sudo cp -a /var/backups/polarbot/polarbot-<STAMP>.db* /root/`): it is your last backup from the
Rust version, and `install.sh` keeps only the 10 newest.

Old backups are not deleted automatically by these steps; `install.sh` (below) keeps the 10
newest. To do the same by hand:

```sh
ls -1t /var/backups/polarbot/polarbot-*.db | tail -n +11
```

lists the ones beyond the 10 newest; delete them (with their `-wal`/`-shm` files) with
`sudo rm`.

## Shortcut: the install script

Steps 2 and 3 are exactly what `deploy/install.sh` does (and it keeps the 10 newest backups). On
the server, in the directory with `polarbot.jar` and `deploy/`:

```sh
sudo ./deploy/install.sh
```

It never touches an existing `/etc/polarbot/config.toml` and does not ask for credentials that
already exist. It always installs the unit from `deploy/`, so if you edited your unit, put your
changes in a drop-in instead (`sudo systemctl edit polarbot`).

The maintainers update from a checkout of the release tag with `deploy/deploy.sh <ssh-host> stable`,
which builds `polarbot.jar` and `polarmanager.jar` locally and copies them with the tree at that
tag to `~/deploy/polarbot/src` on the server (it refuses to run unless the tag is checked out with
no uncommitted changes); then `cd ~/deploy/polarbot/src && sudo ./deploy/install.sh` on the server.
