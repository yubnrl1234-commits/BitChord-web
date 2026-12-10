# YouTube audio extractor

A small Kotlin/Ktor service that searches YouTube and resolves or streams audio. It uses NewPipeExtractor 0.26.3 to talk to YouTube, so the traffic stays on your own network and any player can use it. Setup steps for phones, PCs and servers are in [GUIDE.md](GUIDE.md).

## Features

- Search YouTube music, up to 20 results as JSON.
- Resolve the best direct audio stream for a video ID.
- Proxy the audio bytes to your player, with HTTP Range support for seeking.
- At most 5 audio streams at once; a 6th request gets a JSON error.
- Video IDs only (11 characters), never an arbitrary URL.
- One fat jar, `extractor.jar`. Needs Java 17.

## API

| Method | Path | Purpose | Success | Error |
| --- | --- | --- | --- | --- |
| GET | `/health` | Check that the service is up | `200` `ok` | – |
| GET | `/search?q=lofi` | Search, maximum 20 rows | `200` JSON array | `400`/`500` JSON `{error}` |
| GET | `/stream?id=VIDEOID` | Audio URL, MIME type, bitrate | `200` JSON object | `404`/`500` JSON `{error}` |
| GET | `/audio?id=VIDEOID` | Audio bytes, Range supported | `200`/`206` bytes | `429` JSON `{error:"busy"}` |

```sh
curl localhost:8788/health                    # ok
curl "localhost:8788/search?q=lofi"           # [{"title":"…","artist":"…","videoId":"dQw4w9WgXcQ","durationSeconds":213}, …]
curl "localhost:8788/stream?id=dQw4w9WgXcQ"   # {"url":"https://…","mimeType":"audio/mp4","bitrate":128000}
curl -r 0-1023 -o part.bin "localhost:8788/audio?id=dQw4w9WgXcQ"   # first 1024 bytes
```

## Quick start

Download `extractor.jar` from the release `extractor-latest`, then run:

```sh
java -jar extractor.jar
```

Open `http://localhost:8788/health`. You should see `ok`.

## Configuration

`PORT` sets the TCP port. The default is `8788`.

```sh
PORT=9000 java -jar extractor.jar
```

## Build from source

You need JDK 17. Use the Gradle wrapper in the repository:

```sh
cd extractor
./gradlew shadowJar --no-daemon
java -jar build/libs/extractor.jar
```

CI builds the same jar on each change under `extractor/` and attaches it to the release `extractor-latest`.

## Security notes

- CORS allows any origin. Any page you open can call the service, so do not publish a tunnel address you want to keep private.
- Do not expose the service on the open internet unless you understand the risk: there is no login, no key and no rate limit.
- The service accepts video IDs only. It never fetches a URL that a caller sends.

## Why run it on your own network

YouTube refuses requests from datacenter and free cloud IPs, and a stream URL is tied to the IP that resolved it. Run the service on a trusted IP: your phone, your PC, your home server, or a VPS that is not flagged.

## Legal and license

This project is for personal use. You are responsible for following YouTube's terms of service and the law in your country. This project is not affiliated with YouTube or Google.

The code is released under the GNU General Public License v3.0. See [LICENSE](LICENSE).
