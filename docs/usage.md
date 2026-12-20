# Usage

## First admin

On the first start without users Kodic writes one setup link to its log, valid for 24 hours. Open it, choose
username, display name and optionally a mail address, name the passkey and tap the round button. Your browser or
phone creates the passkey, then you are signed in. A restart without users replaces the link with a new one.

## Signing in

An app sends you to Kodic, the page says which app ("Sign in to Dirl"). Tap the button, confirm with your
fingerprint, face or device PIN, and you are back in the app. While your Kodic session lasts (12 hours by default)
other apps sign you in without asking, except those the admin set to always ask for the passkey. A passkey works from the same device, from a synced password manager
(iCloud, Google, Bitwarden ...) or from a phone nearby.

## Passkeys

On **Account** you see your passkeys with where they come from and when they were last used. Keep at least two,
on different devices: with one passkey Kodic shows a warning. Rename one with the pencil, remove one with the bin.
Removing a passkey signs you out on every other device. The last passkey cannot be removed. Without any of your
passkeys at hand an admin gives you a passkey link.

Adding one with a name and the button takes two steps, each with its own dialog: first confirm with a passkey you
already have, then create the new one. A security key works too if it supports FIDO2 and has a PIN or a fingerprint
reader. Choose it only in the second dialog, in the first one it has no passkey for Kodic yet.

## Inviting people

On **Admin** fill in username, display name and optionally mail, mail status, groups and the admin role, then
"Create invite link". Kodic shows the link once, copy it and send it yourself, for example by message. It works once
within 24 hours. Open invites appear in the user list and can be revoked.

## Editing users

The pencil in the user list opens a user: display name, mail, "Email is verified" and groups. There you also create
a passkey link for a lost or new device, disable the account (ends all sessions at once, apps get no new tokens) or
delete it. You cannot disable or delete yourself, and the last active admin stays.

**Make admin** gives the user the same rights as you, **Remove admin role** takes them back. Both ask for your
passkey. You cannot change your own role, another admin can, and the last active admin keeps it.

## Groups

Groups are plain names like `family` or `dirl-admins`. In the user forms existing groups are ticked, a group that
does not exist yet is created with the field "New group". Apps get them as `groups` claim with the scope `groups`.
An app can be limited to groups, everybody else is sent back to the app with `access_denied`. A group exists as long
as a user, an open invite or an app has it, there is no separate list to clean up. The admin role is no group: a
group called `admin` only means something to the apps that read it.

## Apps

**Admin › Apps** lists every app with where it runs, who may sign in and the last sign-in. **Add app** asks four
questions:

1. The name, shown on the sign-in page ("Sign in to Dirl").
2. Where it runs. "On its own server" (Dirl and most self-hosted apps) gets a client secret. "Only in the browser
   or on a phone" gets none and always needs PKCE.
3. The redirect URI, which the app names in its OIDC settings, for Dirl `https://dirl.example.com/auth/callback`.
   Optionally the address after sign-out.
4. Who may sign in: everyone, or only members of groups ticked from the existing ones.

**Always ask for the passkey** is for sensitive apps. Being signed in to Kodic is then not enough, every sign-in to
this app asks for the passkey again, whatever the app itself asks for. Other apps are not affected. Kodic only guards
the sign-in: how long you then stay signed in is up to the app, so set a short session there too. Apps that renew
their sign-in silently in the background (`prompt=none`) get `login_required` and have to send you to Kodic.

Every change to an app (add, save, new secret, delete) asks for your passkey once more. A stolen session alone
cannot add an app or bend its redirect URI.

After adding, Kodic shows everything the app needs, each value with a copy button: client ID, the secret, issuer,
discovery URL, the single endpoints, scopes and claims. **The secret is shown only on this page**, Kodic keeps just a
fingerprint. "Done" works once you ticked that you stored it. A lost secret is replaced with **Create new secret**
on the page of the app, the old one stops working at once.

The page of an app changes name, redirect URIs and groups, shows the connection values again (without secret) and
deletes the app. Deleting ends its open codes and access tokens. Under "Advanced" PKCE can be switched off for an
old app with its own server that cannot do PKCE. Leave it on otherwise: if the app sends PKCE anyway, the page says
so.

## Activity

**Activity** shows what matters: sign-ins (with passkey and into apps), sign-outs, passkey changes, admin actions,
key changes and problems such as failed sign-ins, denied access or a replayed code. Filter by user, event, app and
period, the filter is part of the link. Entries are kept for 90 days.

The account page shows each user the latest entries about their own account since it was created. Admin actions
on it appear there without the admin's address.

## Signing out

The icon top right signs you out of Kodic. Apps keep their own session until you sign out there. Apps that
support RP-initiated logout send you to Kodic when you sign out in the app, Kodic asks once and sends you back.

## Locked out

A user who lost every passkey gets a passkey link from an admin. An admin who lost every passkey runs
`recover=<username>` on the server, see [Deployment](deployment.md#command-line-tools). A new passkey link ends the
older one of the same account.

## Switching from Pocket ID

There is no import. Invite every user again, each creates a new passkey, and add every app again. In the app's
settings replace issuer, client ID and secret with the values Kodic shows, the redirect URI stays the same.

Every user gets a new `sub` (the user's UUID, shown in the address of the user page `/admin/users/{id}`). Apps that
link accounts by `sub`, which most do, see a new user. Prepare that in the app before the switch. **Dirl**, for
example, lets only known `sub` values into an existing vault: put your new `sub` into `oidc.allowedSubjects`, sign
in, then allow the other users from their access requests and remove the old entries.

Kodic sends `sub`, `preferred_username`, `name`, `email`, `email_verified` and `groups`. Apps that need refresh tokens,
wildcard redirect URIs, `picture`, `given_name`, `family_name` or custom claims do not work with Kodic.
