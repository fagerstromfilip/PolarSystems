# Email for polarweb

polarweb sends the mail an account needs (confirmation codes, password resets, security notices) with plain SMTP to Postfix on this machine. It never holds relay passwords. This guide is only **additions** to a Postfix that already works: nothing here replaces your `main.cf`.

The result:

- `noreply@polarsystems.net` and `security@polarsystems.net` (and other automated senders) go out through **Brevo** (`smtp-relay.brevo.com:587`).
- Your own addresses go out through **smtp2go** (`mail.smtp2go.com:587`).
- polarweb talks to a **loopback-only** Postfix listener that accepts only those two sender addresses.

**Who does what:** every step here is the owner's. Steps are marked **[sudo]**, **[DNS]** (Cloudflare) or **[credentials]**. Nothing is run by an agent.

## 1. Back up the Postfix configuration [sudo]

```sh
sudo cp -a /etc/postfix "/etc/postfix.bak-$(date +%F)"
```

This is also the rollback (see the end).

## 2. Relay credentials [sudo] [credentials]

Create the SMTP credentials at both providers (Brevo: *SMTP & API*, an SMTP key; smtp2go: *SMTP Users*). Type them into a root-only file; they never go on a command line or into the repository:

```sh
sudo install -m 0600 /dev/null /etc/postfix/sasl_passwd
sudoedit /etc/postfix/sasl_passwd
```

```
[smtp-relay.brevo.com]:587   BREVO_LOGIN:BREVO_SMTP_KEY
[mail.smtp2go.com]:587       SMTP2GO_USER:SMTP2GO_PASSWORD
```

```sh
sudo postmap /etc/postfix/sasl_passwd
sudo chmod 0600 /etc/postfix/sasl_passwd /etc/postfix/sasl_passwd.db
```

If `/etc/postfix/sasl_passwd` already exists for another relay, add the two lines to it instead.

## 3. Which sender uses which relay [sudo]

`/etc/postfix/sender_relay`:

```
noreply@polarsystems.net    [smtp-relay.brevo.com]:587
security@polarsystems.net   [smtp-relay.brevo.com]:587
@polarsystems.net           [mail.smtp2go.com]:587
```

A full address wins over `@polarsystems.net`, so every other address of the domain (your human ones) goes through smtp2go. Add one line per further automated sender, with Brevo.

`/etc/postfix/tls_policy` (TLS is required towards the relays only; direct delivery to other servers stays opportunistic):

```
[smtp-relay.brevo.com]:587   encrypt
[mail.smtp2go.com]:587       encrypt
```

```sh
sudo postmap /etc/postfix/sender_relay /etc/postfix/tls_policy
```

Add to `/etc/postfix/main.cf` (if a setting already exists, change it instead of adding a second line):

```
smtp_sasl_auth_enable = yes
smtp_sasl_security_options = noanonymous
smtp_sasl_password_maps = hash:/etc/postfix/sasl_passwd
smtp_sender_dependent_authentication = yes
sender_dependent_relayhost_maps = hash:/etc/postfix/sender_relay
smtp_tls_policy_maps = hash:/etc/postfix/tls_policy
```

SASL needs the Postfix SASL plugin (`sudo apt install libsasl2-modules`). Your existing `relayhost`, if any, is used for senders that match nothing above.

## 4. Intake for polarweb: a listener on 127.0.0.1 only [sudo]

A separate listener is the simplest way to accept only two senders: a rule on port 25 would also hit mail arriving from the internet. Add to `/etc/postfix/master.cf`:

```
127.0.0.1:2526 inet n - n - - smtpd
  -o syslog_name=postfix/polarweb
  -o smtpd_milters=
  -o smtpd_client_restrictions=permit
  -o smtpd_sender_restrictions=check_sender_access,hash:/etc/postfix/polarweb_senders,reject
  -o smtpd_relay_restrictions=permit_mynetworks,reject
```

The `n` in the fifth column turns the chroot off: a loopback-only service that reads files in `/etc/postfix` does not need it. `smtpd_milters=` (empty) skips the mail filters of port 25 (for example rspamd), which otherwise made the listener wait more than 30 seconds before its greeting; this is mail from an app on the same machine. Write every `-o` list on one line, joined with commas and without spaces: Postfix reads a space as the end of the setting. `smtpd_relay_restrictions=permit` alone is refused by Postfix, which wants a working restriction in the list; `permit_mynetworks,reject` accepts the machine itself (the listener is bound to 127.0.0.1) and nothing else.

`/etc/postfix/polarweb_senders`:

```
noreply@polarsystems.net    OK
security@polarsystems.net   OK
```

```sh
sudo postmap /etc/postfix/polarweb_senders
sudo postfix check && sudo systemctl reload postfix
ss -ltn | grep 2526      # only 127.0.0.1:2526
sudo postconf -Mf | grep -A6 2526   # the chroot column says n, the -o lines are in one piece
```

Any program on this machine can use that port, but only as one of the two senders, and only through Brevo. In `/etc/polarweb/config.toml` the mail section already says `smtp_port = 2526`; restart polarweb after changing it.

## 5. Test the relays [sudo]

```sh
printf 'Subject: relay test\n\nhello\n' | sendmail -f noreply@polarsystems.net you@example.org
sudo postqueue -p                         # empty when it was sent
sudo journalctl -t postfix/smtp -n 20     # relay=smtp-relay.brevo.com ... status=sent
```

Repeat with `-f contact@polarsystems.net` (the log must say `mail.smtp2go.com`). Test the intake:

```sh
swaks --to you@example.org --from noreply@polarsystems.net --server 127.0.0.1:2526        # accepted, and the greeting comes within a second
swaks --to you@example.org --from someone@polarsystems.net --server 127.0.0.1:2526        # rejected: 554
```

In the received mail, open the headers: `dkim=pass` and `dmarc=pass` for the sending domain. If the queue holds mail, `sudo postqueue -p` shows the reason; `sudo postqueue -f` retries.

## 6. DNS records at Cloudflare [DNS]

All mail records are **DNS only** (grey cloud). Change nothing else.

| Record | What to do |
|---|---|
| `brevo1._domainkey`, `brevo2._domainkey` (CNAME) | Already exist. Leave them. |
| smtp2go: the three CNAMEs under *Sender Domains* → *polarsystems.net* (a return-path `em…`, a DKIM `s…._domainkey` and, optionally, the tracking `link`) | **Add** each exactly as smtp2go shows it (name and target), then press *Verify* there. The return-path one makes SPF align with your domain. |
| SPF: the one `TXT` record at `polarsystems.net` starting `v=spf1` | Check it includes both relays and, only if this machine still sends directly, its address. Keep a single SPF record: `v=spf1 include:spf.brevo.com include:spf.smtp2go.com ip4:YOUR.SERVER.IP ~all`. Check with `dig +short TXT polarsystems.net`. |
| `mail._domainkey` (TXT, 1024-bit) | **Replace** with a 2048-bit key, but only if this machine also signs mail it sends directly (step 7). |
| `_dmarc` (TXT) | **Later**, see step 8. |

## 7. A 2048-bit DKIM key for direct mail [sudo] [DNS]

Only if mail leaves this machine directly and is signed with OpenDKIM. Use a new selector first so nothing breaks:

```sh
sudo opendkim-genkey -b 2048 -s mail2 -d polarsystems.net -D /etc/opendkim/keys/polarsystems.net
sudo chown opendkim: /etc/opendkim/keys/polarsystems.net/mail2.private
```

Publish the content of `mail2.txt` as a `TXT` record `mail2._domainkey` (Cloudflare joins long values itself), wait until `dig +short TXT mail2._domainkey.polarsystems.net` answers, point your OpenDKIM key table at `mail2`, reload OpenDKIM, send a test and see `dkim=pass`. Remove the old `mail._domainkey` record after a week. Adjust the paths to your OpenDKIM layout.

## 8. DMARC [DNS]

Leave `_dmarc` at `v=DMARC1; p=none; rua=mailto:contact@polarsystems.net` until the reports (sent to `rua`) show aligned SPF or DKIM for every source of your mail, usually a few weeks. Then:

1. `p=quarantine` (add `pct=25`, then raise it);
2. `p=reject`, with `adkim=s` where every source signs with your own domain.

Go back one step if a real sender shows up failing.

## 9. Direct delivery, rDNS and the Spamhaus PBL

Your address at Tele2 is a consumer broadband address. Its reverse DNS (PTR) is a generic name that Tele2 owns and does not change for consumer plans, and consumer ranges are on the Spamhaus Policy Block List (PBL), so many receivers refuse mail sent directly from it. The relays make this irrelevant: they deliver, from addresses with proper PTR records. Check with `dig -x YOUR.SERVER.IP +short`.

If you ever want direct delivery, ask Tele2 for a business plan with a **static address**, a **custom PTR** (for example `mail.polarsystems.net`, with a matching `A` record) and **removal of that address from the PBL** (Spamhaus lets the address's owner do this for static addresses). Until then keep sending through the relays.

## Roll back

```sh
sudo cp -a /etc/postfix/main.cf /etc/postfix/main.cf.new        # keep a copy of what you had
sudo cp -a /etc/postfix.bak-DATE/main.cf /etc/postfix/main.cf   # DATE from step 1
sudo cp -a /etc/postfix.bak-DATE/master.cf /etc/postfix/master.cf
sudo rm -f /etc/postfix/sasl_passwd* /etc/postfix/sender_relay* /etc/postfix/tls_policy* /etc/postfix/polarweb_senders*   # only if you did not have them before
sudo postfix check && sudo systemctl reload postfix
```

Then polarweb cannot send mail until the listener is back; sign-up and resets show an error but nothing else breaks. The DNS records you added are harmless to leave.
