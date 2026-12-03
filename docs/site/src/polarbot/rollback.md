# Roll back PolarBot

Go back to the version you ran before an [update](update.md), for example when the new version
misbehaves.

## Why the database matters

A release may add database migrations. The bot runs them at startup, and an **older version
refuses to start on a database that a newer one has migrated** (the log then says that a
migration was applied that it does not know). So a rollback restores two things together:

- the previous jar, `/opt/polarbot/polarbot.jar.prev` (kept by every update), and
- the database backup made just before that update, `/var/backups/polarbot/polarbot-<STAMP>.db`.

Everything written to the database since that backup (new settings, punishments recorded,
authorizations) is lost. If the update added no migrations (the changelog and
`git diff --stat <old commit> <new commit> -- kt/polarbot/migrations` tell you), you can
skip the database steps and keep that data.

## Steps

Find the backup taken by the update you are undoing (the newest one, usually):

```sh
sudo ls -1t /var/backups/polarbot/
```

Then, with its time stamp in place of `<STAMP>`:

```sh
sudo systemctl stop polarbot
sudo cp -a /opt/polarbot/polarbot.jar.prev /opt/polarbot/polarbot.jar
sudo cp -a /var/backups/polarbot/polarbot-<STAMP>.db /var/lib/private/polarbot/polarbot.db
sudo rm -f /var/lib/private/polarbot/polarbot.db-wal /var/lib/private/polarbot/polarbot.db-shm
sudo cp -a /var/backups/polarbot/polarbot-<STAMP>.db-wal /var/lib/private/polarbot/polarbot.db-wal 2>/dev/null || true
sudo systemctl start polarbot
sudo journalctl -u polarbot -n 30 --no-pager
```

- The first `cp` puts the old jar back; `polarbot.jar.prev` stays, so you can roll forward again
  by installing the new jar again.
- The database copy, the removal of the newer write-ahead files and the copy of the backup's
  own write-ahead file (if it has one) restore the database exactly as it was before the
  update.
- The log shows the old version in its first line; `/about` shows it in Discord.

A rollback posts no update notice. If you restored the database, it no longer remembers that
the newer version was announced, so updating to it again posts its notice once more.

## Going back from 0.5.0 to 0.4.0

PolarBot 0.5.0 adds the migration `0009_v050.sql` (raid and lock state, moderator notes, custom
phrases and new server settings). **0.4.0 refuses to start on a database that 0.5.0 has migrated**,
so going back to 0.4.0 means restoring the database backup that `install.sh` made just before
the 0.5.0 install, together with `polarbot.jar.prev`, exactly as in [Steps](#steps) above.
Everything written since that backup is lost: moderator notes, custom phrases, raid and lock
state, the new settings, and any punishments or authorizations recorded after it. (A channel
that `/lock` or raid mode locked stays locked in Discord, because the record of what to restore
is in the newer database: unlock such channels by hand in Discord, or run `/unlock` before you
roll back.) `install.sh` keeps only the 10 newest backups, so copy the one made by the 0.5.0
install somewhere safe before you update again.

## Back to the Rust version (0.3.x)

Before you need this: `install.sh` keeps only the 10 newest database backups. After the install
that moved you to the jar, copy the backup it made (the newest file in `/var/backups/polarbot/`
then) somewhere safe, for example `sudo cp -a /var/backups/polarbot/polarbot-<STAMP>.db* /root/`, so
a later update does not rotate away your last backup from the Rust version.

PolarBot 0.4.0 replaced the Rust binary with a jar. The first `install.sh` over a 0.3.x install
leaves `/opt/polarbot/polarbot` (and `polarbot.prev`) alone and keeps the old unit as
`/etc/systemd/system/polarbot.service.rust`, so going back to 0.3.x is:

```sh
sudo systemctl stop polarbot
sudo cp -a /etc/systemd/system/polarbot.service.rust /etc/systemd/system/polarbot.service
sudo systemctl daemon-reload
sudo systemctl start polarbot
sudo journalctl -u polarbot -n 30 --no-pager
```

0.4.0 adds no database migrations, so 0.3.2 starts on the database as it is and keeps everything
written meanwhile. Only if a later version (after 0.4.0) migrated the database, restore the backup
as in the steps above before starting. The install never removes the old binary; if
`/opt/polarbot/polarbot` is gone anyway, the tag `v0.3.2` has the source and the unit to build it
again.

## Rolling back further

`polarbot.jar.prev` is only the version before the last update. For anything older, check out that
tag in your clone, build the jar ([Update, step 1](update.md#1-get-and-build-the-new-version-on-your-computer)
with `git checkout <tag>`), install it, and restore a database backup from that time.

## If you also changed the unit

If the update installed a new `deploy/polarbot-jvm.service`, install the old one from your clone
(`git show <old commit>:deploy/polarbot-jvm.service | sudo tee /etc/systemd/system/polarbot.service`)
and run `sudo systemctl daemon-reload` before starting.
