# Discord servers

The home page lists the Discord servers that have PolarBot and where you are an Admin or the Owner. Open one to see its settings in groups: Logging, Permissions, Scanner, Welcome message, Raid protection and Role menus.

- PolarBot builds the list of settings itself, from the same code as its commands, so the dashboard and `/config`, `/scanner`, `/welcome` and `/raid` always agree.
- Your level on the server is shown. A setting that needs a higher level than yours is shown but cannot be changed.
- *Save changes* applies every change or none. A wrong value is marked and nothing is saved.
- A saved change is posted in the server's log channel as "changed by @you via the dashboard", with the old and new value. Without a log channel nothing is posted; the change is still in PolarBot's log and the site's audit log.

## Limits in this version

- The scanner's lists (channel rules, exempt roles, allowed and blocked domains, custom phrases), the **role levels** of `/perms` and the welcome **auto-role** are read-only. Use PolarBot's commands for them.
- If PolarBot cannot be reached, the page says so and nothing is changed.
