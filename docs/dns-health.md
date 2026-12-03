# DNS health alert

PolarBot can watch the server's local DNS resolver and tell the owner when it breaks. It is
off by default (`[dns_health] enabled = false`).

## What is checked

Every `interval_secs` (default 60) the bot sends UDP queries to `resolver`
(default `127.0.0.1:5335`, unbound) with a `timeout_secs` (default 3) timeout:

1. **Canary names** (`canary_names`): the check fails only if *none* resolves, so one site
   being down is not a DNS fault. No reply at all = "resolver down or timing out"; replies
   without an answer (SERVFAIL) = "no canary resolves".
2. **Signed name** (`dnssec_good_name`, default `sigok.verteiltesysteme.net`) must resolve
   with the AD flag, proving DNSSEC validation works.
3. **Mis-signed name** (`dnssec_bad_name`, default `sigfail.verteiltesysteme.net`) must give
   SERVFAIL, proving validation is enforced.

4. **systemd-resolved's current server** must be `resolver` (see below).

Set the two DNSSEC names to `""` to skip 2 and 3. They are skipped while the canaries fail.

## Alerts

- After `failures_before_alert` (default 3) failed checks in a row: **one** message listing
  the problems. No repeats while the fault lasts.
- After `successes_before_recovery` (default 2) good checks in a row: one "working again"
  message with the outage length. A failure in between restarts the streak, so a flapping
  resolver does not spam.
- Delivery: a DM to `notify_user_id` (default: the owner of the bot application, or the
  team owner), or a message in `notify_channel_id` if set. A message that cannot be sent is
  retried every interval.

The settings are plain numbers and IDs; no secrets belong in the config.

## The fallback lives in systemd-resolved

The Quad9 fallback is `DNS=127.0.0.1:5335 9.9.9.9#dns.quad9.net` in systemd-resolved, not in
unbound. After repeated failures resolved switches to Quad9 and **stays there** until it is
restarted. Answers from the fallback look identical to normal ones, so the check reads which
server resolved actually uses: `resolvectl status` (no root needed), the `Current DNS Server:`
line of the `Global` section (`check_resolved`, default on). Anything other than `resolver`
(an `#sni` suffix is ignored) raises "systemd-resolved is using ... (fallback active)"; so does
a missing line or an unreadable `resolvectl`, which means resolved is not configured as expected.

To restore after unbound works again:

```bash
sudo systemctl restart systemd-resolved
```

The alert text says so, and the recovery message arrives once resolved is back on the local
resolver.

## systemd sandbox

No change to `deploy/polarbot-jvm.service` is needed. The `resolvectl` call (run as a child
process, `@system-service` allows `execve`) reads resolved over its system D-Bus socket
(`AF_UNIX`, world-accessible; the status query needs no privilege). `RestrictAddressFamilies=AF_INET AF_INET6
AF_UNIX` already allows UDP to `127.0.0.1`, and there is no `IPAddressDeny=` or
`PrivateNetwork=`. (If an `IPAddressAllow=` list is ever added, it must include `127.0.0.1`.)

## Enable on the server

1. Deploy a build that contains this feature.
2. In `/etc/polarbot/config.toml` set

   ```toml
   [dns_health]
   enabled = true
   # notify_user_id = <your Discord user ID>   # only if the application owner is not you
   ```

3. `sudo systemctl restart polarbot`; the log shows `DNS health check started`.
4. Test: `sudo systemctl stop unbound` and wait about 3 minutes for the alert, then start it
   again and wait for the recovery message.
