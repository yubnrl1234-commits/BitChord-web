# Setup guide

This guide shows how to run `extractor.jar` on an Android phone, a PC or a server. You do not need to know Java. Follow the steps in order.

## 1. Choose where to host it

| Option | Good points | Bad points |
| --- | --- | --- |
| Android phone with Termux | Always with you, works on mobile data | Battery use, Android can stop it |
| PC or laptop | Easy to set up | Must stay on while you listen |
| Home server or VPS | Runs all the time | A VPS may be blocked by YouTube |

A home connection usually works best. Free cloud servers are often blocked.

## 2. Set up Termux on Android

1. Install Termux from F-Droid. Do not use the Play Store build.
2. Open Termux and run:

```sh
termux-change-repo
```

Pick a single mirror from the list. Do not select "all mirrors".

3. Update the packages:

```sh
pkg update && pkg upgrade -y
```

4. Install Java and curl:

```sh
pkg install -y openjdk-17 curl
```

Check Java:

```sh
java -version
```

You should see a line that starts with `openjdk version "17`.

## 3. Get the jar

1. Open the Releases page of this repository in a browser: `https://github.com/<owner>/<repo>/releases`.
2. Open the release tagged `extractor-latest` and download `extractor.jar`.
3. Give Termux access to shared storage:

```sh
termux-setup-storage
```

Accept the Android prompt.

4. Copy the jar to your home directory with a full path. The file is usually in `Download`:

```sh
cp ~/storage/downloads/extractor.jar ~/extractor.jar
```

Or download it directly:

```sh
curl -L -o ~/extractor.jar https://github.com/<owner>/<repo>/releases/download/extractor-latest/extractor.jar
```

This works for public repositories. For a private one, download the file in a browser instead.

If the file is only 9 bytes, the download failed. A 9-byte file is a "404 Not Found" page, not a jar. Check the repository name, the tag and the file name. The release must exist and the repository must be public for `curl` to work.

Check the size:

```sh
ls -l ~/extractor.jar
```

A real jar is a few megabytes.

## 4. Run it

```sh
java -jar ~/extractor.jar
```

Leave it running. The service listens on port 8788. Open a second Termux session (swipe from the left edge and press "New session") and test it:

```sh
curl localhost:8788/health
```

You should see `ok`.

Search:

```sh
curl "localhost:8788/search?q=lofi"
```

You get a JSON array. Copy one `videoId` from it.

Stream information:

```sh
curl "localhost:8788/stream?id=VIDEOID"
```

Replace `VIDEOID` with the value you copied.

Audio test with a Range header:

```sh
curl -r 0-1023 -o part.bin "localhost:8788/audio?id=VIDEOID"
ls -l part.bin
```

`part.bin` should be 1024 bytes.

## 5. Keep it alive on Android

- Stop Android from sleeping Termux:

```sh
termux-wake-lock
```

- Optional: run the service inside tmux, so it keeps running when you close the session:

```sh
pkg install -y tmux
tmux new -s extractor
java -jar ~/extractor.jar
```

Press `Ctrl-B`, then `D` to leave the session. Go back with `tmux attach -t extractor`.

- Open Android Settings, find Termux, and turn off battery optimization for it. On some phones the menu is called "Battery usage" or "Unrestricted".

## 6. Reach it from other devices

**Same Wi-Fi:** find the LAN IP of the device:

```sh
ip addr | grep inet
```

Use an address like `http://192.168.1.20:8788` from the other device.

**Public HTTPS address:** use a Cloudflare Tunnel quick tunnel:

```sh
cloudflared tunnel --url http://localhost:8788
```

The tool prints an address like `https://random-words-1234.trycloudflare.com`. First check that `cloudflared` is installed:

```sh
command -v cloudflared
```

If nothing is printed, the tool is missing. Check the package list of Termux (`pkg search cloudflared`) and the Cloudflare Tunnel download page for a build for your platform.

Notes:

- A quick tunnel address changes each time you restart the tunnel.
- A named tunnel keeps one address, but it needs a Cloudflare account and a domain.

**Mixed content:** an HTTPS page cannot call a plain `http://` LAN address. Most browsers block it. Use the HTTPS tunnel address in that case, or open the page over plain HTTP on your own network.

## 7. Run it on a PC, laptop or server

1. Install Java 17. On Debian or Ubuntu:

```sh
sudo apt install -y openjdk-17-jre-headless
```

On other systems, install a Java 17 runtime from your package manager or from a JDK vendor.

2. Run the jar:

```sh
java -jar extractor.jar
```

3. Optional: keep it running with systemd. Save this as `/etc/systemd/system/extractor.service`:

```ini
[Unit]
Description=YouTube audio extractor
After=network-online.target

[Service]
ExecStart=/usr/bin/java -jar /opt/extractor/extractor.jar
Environment=PORT=8788
Restart=on-failure
User=extractor

[Install]
WantedBy=multi-user.target
```

Then run:

```sh
sudo systemctl daemon-reload
sudo systemctl enable --now extractor
```

Check the log with `journalctl -u extractor -f`.

## 8. Update

1. Download the new `extractor.jar`.
2. Replace the old file.
3. Stop the service (`Ctrl-C`, or `tmux kill-session -t extractor` on Android) and start it again.

The new build is on the release `extractor-latest`.

## 9. Troubleshooting

| Problem | Cause | Fix |
| --- | --- | --- |
| `Invalid or corrupt jarfile` | The file is an error page, not a jar | Check the size (`ls -l`). A 9-byte file is a 404 page. Download again from the correct release. |
| `cannot locate symbol`, `libc++_shared.so` error | A Termux library is out of date after `pkg install` | Run `termux-change-repo`, pick one mirror, then `pkg upgrade -y` and `pkg reinstall openjdk-17` |
| `No such file or directory` for `~/storage` | The storage link was never created | Run `termux-setup-storage` and accept the prompt |
| "Video unavailable" for one track | That track is blocked, private or removed | Try another result. Not every video has an audio stream. |
| `Address already in use` | The port is taken | Start with another port: `PORT=9000 java -jar extractor.jar` |
| `429` with `{"error":"busy"}` | Five audio streams are already open | Wait, or stop the other players |
| `Sign in to confirm that you're not a bot` on a server | YouTube refuses datacenter and free cloud IPs | Move the service to a trusted IP: your phone, your home connection, or a VPS that is not flagged |
| `curl` fails on odd characters | The phone keyboard replaced `--` with a dash, or turned a quote into a smart quote | Type the command with the Termux keyboard, or paste it. Use `--` as two plain minus signs and `"` as a straight quote. |

If you use a slow connection, the first request can take a few seconds. Retry once before you debug.

## 10. Safety and etiquette

- Keep the address private. Anyone with the address can use your connection.
- Mobile data: about 100 to 150 MB for one hour of listening by one person.
- Do not share one instance with many people. The service allows 5 streams at a time, and YouTube can start refusing your IP.
- Turn the service and the tunnel off when you do not use them.
