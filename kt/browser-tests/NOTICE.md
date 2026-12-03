# Third-party material in this module

- `src/test/resources/axe.min.js` is axe-core 4.13.0 (Deque Systems, Inc.), copied unchanged from its npm package.
  Licence: Mozilla Public License 2.0 (OSI-approved), <https://www.mozilla.org/MPL/2.0/>. The licence header at the top of the
  file must stay in it. It is a test resource only: it is injected by `A11yTest` and never served or shipped.
- Playwright for Java (`com.microsoft.playwright:playwright`), Apache-2.0. It downloads Chromium, Firefox and WebKit on first
  use into `~/.cache/ms-playwright`; nothing of that is committed.
- On hosts WebKit cannot run on (e.g. Fedora): `bash deploy/tests/browsers-container.sh` runs the whole suite in the official
  Playwright image (`mcr.microsoft.com/playwright/java`, Apache-2.0) with rootless podman; it brings the browsers and system libs.
