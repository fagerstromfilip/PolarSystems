## scan-links.ftl: owned by its phase 3 task (see the phase 3 plan, "Task 0 output: ownership").

## Scanner reasons from polar-scan/src/links.rs. `domain` is the registrable domain in
## ASCII (punycode) form, so a lookalike never renders as the brand it imitates.
scan-reason-lookalike = { $domain } imitates { $brand }
scan-reason-punycode = { $domain } mixes alphabets in its name (punycode)
scan-reason-ip-url = Link to a raw IP address ({ $domain })
scan-reason-shortener = Link shortener { $domain } hides the real destination
scan-reason-suspicious-tld = { $domain } uses a throwaway domain ending with bait words
scan-reason-masked-link = Masked link shows { $shown } but goes to { $domain }
scan-reason-allowlisted = { $domain } is on this server's allow list
scan-reason-guild-blocked = { $domain } is on this server's block list
