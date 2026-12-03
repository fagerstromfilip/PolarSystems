# Build and host the docs

These docs are Markdown in `docs/site/src/`, built into a static site by `polar-site`, the
PolarSystems site generator (a Kotlin program in this repository). The navigation comes from
`docs/site/src/SUMMARY.md`. Anyone can build and host a copy, for example on an internal network.

## What is generated

The PolarBot [Reference](polarbot/reference/index.md) pages are generated from the source code
by a test in `kt/polarbot` and checked in. The test fails when a page and the code
differ, so after changing commands, config keys, migrations, credentials, the unit file or the
log levels, regenerate them and commit the result:

```sh
POLAR_UPDATE_DOCS=1 ./gradlew :polarbot:test --tests '*DocsReference*'
```

Everything else is written by hand. The [Changelog](changelog.md) is the repository's
`CHANGELOG.md`, copied in when the site is built.

## Build

Java 21 or newer is needed. Stage the sources with the repository's changelog, then build with `polar-site`:

```sh
./gradlew :polarbot:test --tests 'net.polarsystems.polarbot.DocsReferenceTest'   # the reference pages match the code
./gradlew :polar-site:installDist
mkdir -p build/sites-src && rm -rf build/sites-src/docs && cp -a docs/site/src build/sites-src/docs
cp CHANGELOG.md build/sites-src/docs/changelog.md
kt/polar-site/build/install/polar-site/bin/polar-site build --site docs --src build/sites-src/docs \
  --out build/sites/docs --base-url https://docs.example.org --account-url https://account.example.org
```

The build writes `build/sites/docs/` (not committed) and fails on any warning, such as a broken link or a missing
page.

Pages use only the site's own CSS. The site loads **nothing** from other hosts: no web fonts, no CDN, no analytics.
Search is a form that sends a `GET` request to `/search` on the docs host. nginx proxies that path to `polarweb`,
which answers from the index `search-index.json` that the build writes. Search does not work until `polarweb` is
deployed.

## Host it with nginx

The steps mirror the [OAuth callback site](polarbot/install-web.md), with
`deploy/nginx/sites/docs.example.org.bootstrap.conf` and `deploy/nginx/sites/docs.example.org.conf`.
The templates use `docs.example.org`; replace it with your host name in the copy (Fedora: use
`/etc/nginx/conf.d/docs.example.org.conf` as `SITE` and skip the `ln` lines).

```sh
SITE=/etc/nginx/sites-available/docs.example.org
sudo mkdir -p /var/www/letsencrypt /var/www/docs.example.org
sudo cp deploy/nginx/sites/docs.example.org.bootstrap.conf "$SITE"
sudo ln -sf "$SITE" /etc/nginx/sites-enabled/docs.example.org
sudo nginx -t && sudo systemctl reload nginx
sudo certbot certonly --webroot -w /var/www/letsencrypt -d docs.example.org --deploy-hook "systemctl reload nginx"
sudo cp deploy/nginx/sites/docs.example.org.conf "$SITE"
sudo nginx -t && sudo systemctl reload nginx
```

Then publish a build (again after every change):

```sh
sudo rsync -a --delete build/sites/docs/ /var/www/docs.example.org/
```

or from a workstation, `rsync -a --delete build/sites/docs/ <server>:/var/www/docs.example.org/`
with a user that may write there.

The site:

- serves only `GET` and `HEAD`, never hidden files, and keeps **no access log**;
- sends HSTS, `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy: same-origin` and
  a Content-Security-Policy of `default-src 'none'; style-src 'self'; img-src 'self' data:; form-action 'self'; frame-ancestors 'none'; base-uri 'none'`,
  so no scripts and no fonts;
- lets browsers cache scripts, styles and fonts for a week (their file names change with their
  content) and revalidate pages on every visit.
