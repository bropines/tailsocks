# TailShare on Android

[Русский](TAILSHARE_RU.md)

## Choosing a transfer method

Open **Files → TailShare**. Taildrop is still available for sending regular files to your own Tailscale devices. Tap or swipe between the TailDrive, Taildrop and TailShare tabs. Under **Open Files on** in TailShare settings, choose TailDrive, Taildrop or TailShare. Incoming notifications still open their respective inboxes.

When sending a file from a peer or Android’s share menu, choose Taildrop or TailShare. To reuse that choice, tick **Remember for file sharing**. Change it in **Settings → Sharing & access → Send files via**. Text and links without files always open in TailShare. If a file comes with a caption, Taildrop sends only the file.

Choose a device and content type on **Send**. Approve a request or open received files in **Inbox**. Use **History** to retry interrupted transfers. To choose a destination after receiving a file or folder, enable the save prompt under **After accepting**. Stay in the inbox for the prompt. Cancelling leaves the original in the app.

## Home screen and widgets

The home screen notice and the **Files** counter show new arrivals from Taildrop and TailShare. Opening an inbox clears its own unread count. Pending TailShare requests remain visible until answered or expired.

Add **Received items** or **Quick send** in the home screen editor or the Android widget picker. Tap a receipt to open the corresponding inbox. Quick send opens the Taildrop file picker or the TailShare composer. You still choose the recipient and confirm the transfer.

Each profile keeps a summary of the last 12 arrivals starting with this version. It stores the time, transfer method, content type, size and item count. It omits filenames, message bodies and URLs. Deleting a file leaves its receipt in the summary.

## Pairing

1. Start the selected profile in SOCKS mode with TUN and root mode off. Open **Settings → Sharing → TailShare** and enable it.
2. Choose **Add a device** or use the home screen scanner. You can select a QR screenshot from the gallery. Compare both fingerprints in full and approve them on both devices. A QR code fills the form without granting trust.
3. For tailnet transfers, allow TCP 28116 in the applicable access rules. In strict mode, allow it in TailSocks too.

## Transfer network

Open **Files → TailShare → Transfer network**. This setting is per profile. TailShare needs a running profile in SOCKS mode.

- **Auto** is the default. An enabled TailShare instance is discoverable locally. For linked devices, the app checks LAN using the pinned certificate before sending. If the check fails, the transfer starts over Tailscale.
- **Tailscale** disables the LAN listener and local discovery. Use it on untrusted networks.
- **LAN** disables transfers and reception over Tailscale. If no local network is available the app waits for one.

Auto and LAN select a single eligible private IPv4 address on Wi-Fi or Ethernet. If multiple addresses are available, choose one in **Add device → Local network**. The exit node kill switch blocks LAN. Discovery uses UDP 28117 and transfers use TCP 28116. The app searches when you open the send or pairing screen and every 30 seconds while that screen is active. The listener can answer requests in the background while LAN is enabled.

To use both routes for one recipient, verify both fingerprints on both devices. Expand the trusted Tailscale device in TailShare settings and select **Same device on LAN**. Link addresses only after confirming they belong to the same recipient. Matching names never establish trust. If the recipient changes IP, review the LAN pairing again. Transfers already started and their resumes keep their original route.

A share from another Android app supplies only the draft. Select the recipient and confirm sending in TailShare. Tap the clipboard icon in a text, link or caption field to insert text at the cursor or replace the selection. You can paste an image if there are no attachments. The app reads the clipboard only when you tap. Use **Audio** to select one or more audio files in the system picker.

## Transfers

Choose up to 32 files at once, or one directory tree. One selection asks for one approval. A folder includes its top directory, empty subdirectories and files, up to 4,096 entries and 32 path components.

A single file without a caption normally goes straight from the source. Keep it unchanged until delivery. With **Fast transfer**, compatible versions of TailShare request approval before reading the file and calculate SHA-256 as it is sent. Integrity verification is still required. Older versions require the checksum up front.

Tap **Fast transfer** to enable prehashing or keep a temporary copy for retry after restarting the app. Folders, groups, files with captions and some Android content providers require a temporary copy. Allow enough space for it.

To send a caption with files or a folder, select Text or Link, review the draft and check **Include text with files** or **Include link with files**. This starts unchecked even when Android supplies both files and text through Share. You can also send them separately.

One approval covers the entire batch. The caption arrives as `001-text.txt` or `001-link.txt`. A link inside the batch never opens automatically. The caption occupies one of 4,096 entries. Text can use up to 64 KiB and a link up to 16 KiB. Manual retries from the queue send files only. Create a new transfer to include the caption again. Avoid passwords because the offer exposes a hash of the short string.

The maximum file or batch size is 1 TiB. The inbox defaults to 8 GiB including partial files. Change **Storage and speed limits** while idle to set a quota of 1–1,024 GiB and an upload cap of 64–1,048,576 KiB/s per network. Zero disables throttling. Changing these limits restarts the listeners.

The queue has two slots for jobs up to 1 MiB, two for larger jobs, and a separate slot for text and links. Progress reflects acknowledged data. A 100% reading can precede the final integrity check.

Short transport interruptions retry within the approved session. After process termination, revocation, or a network change that replaces the listener, select the original file again or use **Retry and resume** for a saved snapshot, then confirm again. A single file can reuse the verified prefix. A new batch starts from the beginning. Removing a queue item deletes its private snapshot.

Incoming files stay private until you choose **Save a copy**. For a batch, choose a parent directory to create a new TailShare folder. Deleting the received copy frees its quota and leaves previously exported copies intact.

## Opening links

Under **After accepting**, set actions by content type. By default, accepting a web link while TailShare is in the foreground opens the default browser. Accepting text replaces the clipboard contents. A URL sent as plain text stays text. Image previews and app links are opt-in. To review a URL before opening, disable both link switches. The content arrives only after approval.

Tap **Open link** to open manually. A saved per-protocol app selection on this node takes priority over the default browser. Choose **System default** to reset it. Supported schemes are HTTP(S), tg, discord, spotify, steam and zoommtg with a host. App links can trigger actions. Leaving the screen cancels automatic actions. Tap the notification to return to the received item.

## Power and concurrency

Under **Devices and limits → Storage and speed limits**, choose 1–32 streams. The default is 4 per direction, per network. If Battery Saver or Android thermal status MODERATE or higher is detected during service configuration, a new engine uses at most two streams. A configured limit of one is respected. Power changes do not restart an active transfer. Try 1–2 streams and an upload cap if the device heats up. These limits do not guarantee a particular temperature.

## Viewing and saving

Wait for the recipient to confirm verification. Opening a single file grants the chosen viewer read access without making a second copy. The URI allows new opens for up to 15 minutes. To keep a separate copy, save through the Android system picker.

## Local build

The published SDK is pinned in `appctr/go.mod`. To develop against a sibling `../tailshare` checkout, enter `appctr` and copy `go.work.example` to `go.work` if you have no existing workspace. Move the local `go.work` outside the project to return to the published SDK. Run `bash build.sh` inside `appctr` after switching, then follow [Building TailSocks](BUILDING.md).

Run `go test -ldflags=-checklinkname=0 -run Share .` inside `appctr` and `./gradlew :app:testDebugUnitTest` from the repository root.
