# Privacy

The short version: we don't want to know who you are, so we built it in a way that we can't.

## Without playing online

The launcher asks for one file: the signed list of updates, at most once an hour, and only while "Check automatically" is on. The request says `Paradox` and nothing else: no number, no cookie, nothing about your device. The place where the file lies sees your address, as every website does. If that is GitHub, [their rules](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement) hold for it.

While "Update games automatically" is on, small updates of the games you have are loaded too, on Wi-Fi. They come from the same place, and the request says just as little. Some games are made of your own copy. When a new version needs files that your copy doesn't have, the launcher gets them from the public page of whoever made them. That page sees your address and which file was asked for. Something as small as a picture comes this way even while the switch is off.

The list is also asked for before you play with others, whatever that switch says, because both sides need the same version. A graphics driver, when you choose to get one, comes from its maker's page.

There are no ads, no trackers and no analytics in the app.

## An account

It is an `@name` and a key that is made on your device. There is no e-mail, no password and no phone number. The ID file is your key: whoever has it is you, and nobody can send you a new one.

| Our server stores | It never stores |
|---|---|
| Your `@name` and public key | E-mail, password, real name, phone number |
| Your friends, blocks and open reports | Your ID file or private key |
| Achievements, as codes | Chat, because there is none. Location. Addresses in logs |
| Your saves, locked on your device: how big and when | The key to them, and which game or device they are from |

- **Other players never see your address.** What a game sends goes through our server.
- The server does see the address of whoever is connected at that moment, or it couldn't answer. It isn't written down.
- **We count, we don't watch.** For each day the server adds up: how many different accounts were here, how many at the same time, how many are new or deleted, how often each game was started, how many pairs played together. These are sums. Who it was, and who with whom, isn't in them.
- **What we see about one account,** when it was reported or asks for help: its name, the day it was last here, how many friends and achievements it has, and what it was reported for. Not who the friends are, and not what is played.
- **A ban** is kept with the name, the reason and the day it ends, for the key it belongs to. When it ends, it is gone.
- Games and achievements arrive there as codes. Be aware of the limit: somebody who knows the games already could work the codes out.

## Saves

A backup in the cloud is locked with a key that only your ID file can make. We can't open it, and we can't help when the ID file is lost. Copies on your device are ordinary files.

## Numbers about games

After a longer game the launcher asks once whether it may share how games run: chip, driver, memory, Android version, the game, frames in steps of five, how it ended. Nobody is named, it is added to a sum for the month at once, and no single report exists afterwards. It is off until you say yes, and **Settings › Advanced** shows exactly what went out last.

## Permissions

| Android asks for | Because |
|---|---|
| All files | Games lie in a folder you can see and fill yourself. Backups too, so that they are still there after uninstalling |
| Installing apps | The launcher updates itself |
| Internet | Updates, friends, playing together |
| Seeing what kind of network it is | Updates only load by themselves where that costs you nothing |
| Staying awake for a moment | A save should still reach the cloud when the screen goes off |

Contacts, location, camera, microphone and notifications are never asked for.

## What nobody can promise

No system is safe for all time. We keep little, so that little can be lost. If you find something, please [tell us in private](https://github.com/paradoxity-launcher/.github/blob/main/SECURITY.md).
