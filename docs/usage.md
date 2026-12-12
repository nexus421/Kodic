# Usage

## First admin

On the first start without users Kodic writes one setup link to its log, valid for 24 hours. Open it, choose
username, display name and optionally a mail address, name the passkey and tap the round button. Your browser or
phone creates the passkey, then you are signed in. A restart without users replaces the link with a new one.

## Signing in

An app sends you to Kodic, the page says which app ("Sign in to Grafana"). Tap the button, confirm with your
fingerprint, face or device PIN, and you are back in the app. While your Kodic session lasts (12 hours by default)
other apps sign you in without asking. A passkey works from the same device, from a synced password manager
(iCloud, Google, Bitwarden ...) or from a phone nearby.

## Passkeys

On **Account** you see your passkeys with where they come from and when they were last used. Keep at least two,
on different devices: with one passkey Kodic shows a warning. Add one with a name and the button, rename one with
the pencil, remove one with the bin. The last passkey cannot be removed.

## Inviting people

On **Admin** fill in username, display name and optionally mail, mail status, groups and the admin role, then
"Create invite link". Kodic shows the link once, copy it and send it yourself, for example by message. It works once
within 24 hours. Open invites appear in the user list and can be revoked.

## Editing users

The pencil in the user list opens a user: display name, mail, "Email is verified" and groups. There you also create
a passkey link for a lost or new device, disable the account (ends all sessions at once, apps get no new tokens) or
delete it. You cannot disable or delete yourself, and the last active admin stays.

## Groups

Groups are plain names like `family` or `grafana-admins`, separated by commas or spaces. Apps get them as `groups`
claim with the scope `groups`. In the config a client can be limited to groups with `allowedGroups`, everybody else
is sent back to the app with `access_denied`.

## Apps

**Admin › Apps** lists the clients from the config with their type, PKCE setting, allowed groups and redirect URIs.
Apps are changed only in `config.json`, a restart applies them.

## Activity

**Activity** shows what matters: sign-ins (with passkey and into apps), sign-outs, passkey changes, admin actions,
key changes and problems such as failed sign-ins, denied access or a replayed code. Filter by user, event, app and
period, the filter is part of the link. Entries are kept for 90 days.

## Signing out

The icon top right signs you out of Kodic. Apps keep their own session until you sign out there. Apps that
support RP-initiated logout send you to Kodic when you sign out in the app, Kodic asks once and sends you back.

## Locked out

A user who lost every passkey gets a passkey link from an admin. An admin who lost every passkey runs
`recover=<username>` on the server, see [Deployment](deployment.md#command-line-tools).
