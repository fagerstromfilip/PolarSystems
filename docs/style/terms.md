# Terms

One word per concept. Code identifiers, URLs and `code spans` are not checked.

| Say | Never say |
| --- | --- |
| account | |
| sign in, sign out | log in, login, log out, logout (as a verb) |
| passkey | |
| authenticator app | |
| recovery code | |
| two-step sign-in | 2FA, MFA |
| Discord server | guild |
| game server | |
| dashboard | |
| link, unlink | |

## Banned terms

The build reads these lines. Format: `banned: <regex> -> use: <term>`, matched case-insensitively.

```
banned: \b(log ?in|login)\b -> use: sign in
```

```
banned: \b(log ?out|logout)\b -> use: sign out
```

```
banned: \b2FA\b|\bMFA\b -> use: two-step sign-in
```

```
banned: \bguild\b -> use: Discord server
```
