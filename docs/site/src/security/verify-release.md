# Verify a release

A release is a set of files published at `https://get.polarsystems.net/<tag>/` (the installers download
only from there):

| File | What it is |
|---|---|
| `install.sh`, `install.ps1` | the bootstrap scripts of [PolarInstall](../polarinstall/install.md), with this release's version and every checksum below written into them |
| `polarinstall.jar`, `polarbot.jar`, `polarmanager.jar` | the programs |
| `polarsystems-deploy.tar.gz` | the repository's `deploy/` folder (install scripts, unit templates) |
| `SHA256SUMS` | the SHA-256 of every file above, in the format `sha256sum` writes (`<hash>  <name>`) |

The jars are built by the release workflow (`.github/workflows/release.yml`) from the tagged
commit, on GitHub's servers, not on anyone's computer.

## What PolarInstall checks

- The bootstrap script carries the SHA-256 of `polarinstall.jar` and the whole `SHA256SUMS`.
  It checks `polarinstall.jar` before running it, and PolarInstall checks `polarbot.jar`,
  `polarmanager.jar` and `polarsystems-deploy.tar.gz` against those sums before using them.
  A file that does not match is deleted and nothing is run.
- The Java runtime (Eclipse Temurin) is checked against a SHA-256 written into the bootstrap
  and kept in the repository (`install/jre.txt`), independent of the release.
- Because the script pins everything after it, the one thing you trust is **the script you
  fetched**: it comes over HTTPS from `get.polarsystems.net` (or from GitHub). That is why
  there is a [read-before-you-run form](../polarinstall/install.md#read-it-before-you-run-it), and
  why you can compare `install.sh` from both places.
- A download from the mirror that does not match falls back to GitHub; since the sums are
  the same, either source gives the same files or none.

**What this does not give you yet: a signature.** The checksums prove the files are the ones
the script was made for, not who made the script. A signed `SHA256SUMS` (minisign, with a key
kept offline on the maintainer's desktop and its public key compiled into PolarInstall and
published here) is planned, not built; until it exists, trust rests on GitHub and this
repository's CI.

## Checking by hand

Download the files you want and `SHA256SUMS` from the same release, in one folder, then:

macOS and Linux:

```sh
sha256sum -c --ignore-missing SHA256SUMS      # macOS: shasum -a 256 -c SHA256SUMS (all files must be present)
```

Expected: `OK` after every file you downloaded (`polarbot.jar: OK`). Any `FAILED` means do
not use that file. A single file:

```sh
sha256sum polarbot.jar
grep ' polarbot.jar$' SHA256SUMS
```

Both lines must show the same 64 characters.

Windows (PowerShell):

```powershell
(Get-FileHash -Algorithm SHA256 .\polarbot.jar).Hash.ToLower()
Select-String -Path .\SHA256SUMS -Pattern ' polarbot.jar$'
```

The sums baked into `install.sh` (the lines between `<<'POLARINSTALL_SUMS'` and
`POLARINSTALL_SUMS`) are the lines of `SHA256SUMS` for the four jars and the tarball; the
published `SHA256SUMS` also lists the two scripts, which cannot contain their own hash.

Third-party downloads are pinned too: the Java runtime by SHA-256 in `install/jre.txt`.

Anything that fails a check must not be run.
