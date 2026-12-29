# Nitrosonic — Privacy Policy

**Last updated: 29 December 2026**

Nitrosonic is a free, open-source music and audiobook player for Android. It plays from a
[Navidrome](https://www.navidrome.org/) or Subsonic-compatible server **that you run and that you
name**. It is published under the MIT licence; the complete source is at
`github.com/helios57/nitrosonic`, and every statement below can be checked against it.

## The short version

**Nitrosonic collects nothing, sends nothing to us, and has no servers of its own.** There is no
account, no telemetry, no analytics, no advertising, and no crash reporting. The only computers
Nitrosonic talks to are ones whose addresses you typed in yourself.

## What Nitrosonic stores on your device

| What | Where | Leaves the device? |
|---|---|---|
| Your server address and password | Encrypted with a key held in the Android Keystore | Only as authentication to *your* server |
| A mirror of your library's metadata (album, artist and track names) | App-private database | Your music only to *your* server, and only if it runs the companion service described below |
| A copy of your playlists (their names and which tracks are in them) | App-private database; removed when you sign out | Your playlists are on your server; the companion service is told as described below |
| **Audiobook positions, per book** | App-private database | Only to *your* server, and only if it runs the companion service described below |
| **Your audiobook bookmarks and the notes you type on them** | App-private database | As your audiobook positions |
| Speed and silence skipping of each book | App-private database | As your audiobook positions |
| Playback settings (default speed, silence skipping, volume levelling, skip button lengths, bookshelf order) | App-private storage | No |
| Cached audio | App-private cache | No |
| Your play queue and the place in it, so that it is there after a restart | App-private storage; removed when you sign out | No |
| Covers shown on the lock screen, in the notification and in the car | App-private cache; removed when you sign out | No |
| Playlists you chose to keep on the phone (their audio) | App-private storage; removed when you remove the playlist or sign out | No |
| How often you played each song, and when last | App-private database; removed when you clear your often played songs in the settings or sign out | No |
| **Which songs you played or skipped, and when**, until your server has it | App-private database; removed once it is sent, after 12 months, when you switch it or "Suggest similar songs" off, or sign out | Only to *your* server, and only if it runs the companion service described below and you let it |
| Songs you play often (their audio, up to 1 GB) | App-private storage; removed the same way, or when other songs take their place | No |
| Waves profiles, your edits to them and the tone volume | App-private file `binaural-profiles.json` | No |
| Credentials for optional integrations (Lidarr, Bindery) | Encrypted, one Keystore key per service | Only as authentication to *your* service |
| Your thumbs up and down | **On your server**, as its own star rating | **Yes — to your server, on purpose** |

Signing out keeps your audiobook positions, your bookmarks with their notes and your playback settings
on the phone, so that they are still there when you sign in again. You can delete a bookmark at any
time.

If the app MuPlay, which Nitrosonic replaces, is on the same phone, Nitrosonic copies your audiobook
positions, bookmarks and per-book speeds from it, once. That happens between the two apps on your
phone, and only because both are signed with the same key.

All of it is removed when you uninstall the app. `android:allowBackup` is `false`, so none of it is
copied into a cloud backup.

## What Nitrosonic sends, and to whom

**To your media server, and only when you have configured one:** requests to list your libraries and
albums, to search, to stream audio and cover art, and to ask whether it runs the companion service
described below. These carry your credentials because your server requires them.

**Nitrosonic never reports what you played through the Subsonic protocol.** Its `scrobble`,
`nowPlaying`, `savePlayQueue` and `createBookmark` endpoints exist for exactly that, and Nitrosonic does
not call any of them. The one place that can learn what you played is the companion service described
next, if your own server runs one, and you can switch that off.

**To the companion service, only if your own server runs one:** a small service that whoever runs your
server can put at the same address. It has two uses: a book goes on where you stopped on another device,
and songs are suggested that go well together. If your server has no such service, none of what follows
is sent.

*For your books,* Nitrosonic sends your place in each file of a book together with what that file is called
(album, artist, title, its number and its length), your bookmarks with their notes, and each book's speed
and silence skipping, each with the time it was set. Under Settings, "Books on all your devices", you can
switch this off.

*To suggest songs,* it sends the list of your music (title, artist, album and length), so that you are only
ever offered songs you have. When it asks for suggestions, it sends which songs they should go with, for
example those of the playlist you are looking at, and the songs you gave a thumb down. When you add or
refuse a suggested song, it sends that answer. Under Settings, "Suggest similar songs", you can switch
this off. What the service already has stays there until you delete it with the button described below.

*What you played,* so that the suggestions fit you better: for each song of your music, its title and
artist, when it began, and whether you played or skipped it. Audiobooks are not included. The service
keeps this for you alone, for 12 months, and then deletes it. Under Settings, "Remember what you play",
you can switch it off; "Show what is kept" shows you how much is there and the latest of it, and deletes
all of it.

It signs in with the account you already use, without sending the password itself. While any of the three
is switched on, it also sends the name of your phone (as set in Android, or its model) with a random number
for this installation, so that you can tell your devices apart. Whoever runs your
server can read what is stored on it. "Books on all your devices" also has a button that deletes
everything the service holds about you, and switches all of this off. The copies the service makes every
night as a safeguard are deleted two weeks later, so what you delete is gone from those after two weeks.

**Two things do go to your server, and only because you asked for them by tapping: your thumbs and your
playlists.** When you thumb a track up or down, Nitrosonic saves that as a star rating on your server
(`setRating`), and adds a thumbed-up track to a playlist called `promoted-<your username>`, creating it
the first time. When you make, change or delete a playlist in the app, that happens to the playlist on
your server (`createPlaylist`, `updatePlaylist`, `deletePlaylist`). That is the whole list of what it
writes through the Subsonic protocol. A rating and a playlist belong to the account you signed in as,
which is what makes your thumbs yours and not your household's — and it means your other Subsonic apps
can see them too, which is the point of keeping them on the server rather than on this phone. None of
the four sends a position, a timestamp, or what you are playing right now.

What this says about the Subsonic protocol is **checked by the build**, not just written down here:
`core/network/src/test/kotlin/io/github/helios57/nitrosonic/network/LocalOnlyProgressTest.kt` asserts the exact set of
operations the Subsonic client declares and the exact set of endpoints it can reach, split into
reads and writes, so a fifth write — or any way at all to send a listening position — fails `check`
with a message naming this document.

**To your local network, only while you are casting:** to play on a Sonos or DLNA speaker, Nitrosonic
finds speakers by sending a standard discovery message on your local network, and serves the audio
to the speaker from a small server inside the app. That server accepts connections only from your
local network, and each item is reachable only through a random single-use address that is
discarded when you stop casting.

**To an integration you configured, if you configured one:** Nitrosonic can ask a Lidarr or Bindery
instance you run to fetch music or books you do not have. Nothing is sent unless you set it up and
ask for something.

**To us: nothing.** There is no "us" to send anything to.

## Permissions

- **Internet** and **network state** — to reach the server you named, and to tell Wi-Fi from mobile
  data before downloading a song you play often.
- **Foreground service (media playback)** — to keep playing when the screen is off. Android
  requires it to be declared.
- **Notifications** — to show the playback controls you already expect on the lock screen.

Nitrosonic asks for no location, contacts, microphone, camera, or storage permissions.

## Children

Nitrosonic is not directed at children and collects nothing from anyone.

## Changes

If this policy changes, the updated version appears here with a new date, and in the repository's
history alongside the code change that prompted it.

## Contact

Open an issue at `github.com/helios57/nitrosonic`.
