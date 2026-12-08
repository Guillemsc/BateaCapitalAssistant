[![Test](https://github.com/Guillemsc/BateaCapitalAssistant/actions/workflows/test.yml/badge.svg)](https://github.com/Guillemsc/BateaCapitalAssistant/actions/workflows/test.yml)

# BateaCapitalAssistant

Private Telegram bot with Java integrations for Sonarr, Radarr, qBittorrent, NAS metrics, and OpenCode. Built with Java 21 and Maven, following Likearr's executable JAR and two-stage Docker build.

Build and test with `mvn clean verify`. The executable is `target/bateacapitalassistant-1.0.0.jar`.

For Docker Compose, set `BATEA_SECRETS_HOST` and `BATEA_STATE_HOST` to the existing host directories and run `docker compose up --build -d`. The Java bot connects directly to the NAS services. Set `BATEA_VOLUME_HOST` to a path on the NAS volume to report its free space. The integrations use the existing NAS address and ports in the source.

The published image starts both the Java bot and OpenCode. It embeds the repo's `opencode.json`. Both processes use loopback inside the container and the image generates their internal credentials at startup. The Telegram credentials, Home Assistant credentials, and OpenCode provider login remain on persistent mounts.

The NAS uses project `batea-opencode` under `/volume1/docker/opencode/app`. For the one-time migration from separate containers, publish the new image, stop the old OpenCode service, and give the bundled OpenCode user ownership of its existing data and workspace. This preserves the provider login:

```bash
cd /volume1/docker/opencode/app
sudo /usr/local/bin/docker compose -p batea-opencode -f compose.opencode.yaml stop opencode
sudo chown -R 4196:4196 opencode-data opencode-workspace
```

Then run `./scripts/deploy-nas.sh` from the PC checkout to install the single-service Compose file and pull the image. For future releases, use this on the NAS after publishing:

```bash
cd /volume1/docker/opencode/app
sudo /usr/local/bin/docker compose -p batea-opencode -f compose.opencode.yaml up -d --pull always
```

Mount these existing files under `/secrets`:

| File | Contents |
| --- | --- |
| `telegram-bot-token` | Bot token |
| `telegram-access.json` | JSON object with an `allowed_user_ids` array of numeric Telegram IDs |
| `homeassistant-token`, `tdarr-api-key`, `seerr-api-key`, `downtify-device-token` | Credentials for the respective integrations |
| `sonarr-api-key`, `radarr-api-key` | The respective API keys |
| `qbittorrent.json` | JSON object with `url`, `username`, and `password` |

Reuse the writable `/state` directory to carry over the Telegram update offset and Decluttarr cursor. For Decluttarr notifications, bind mount the log directory at `/decluttarr-logs` (containing `logs.txt`) and optionally mount the config file at `/decluttarr-config.yaml`. Both mounts can be read-only.

`/disk` reports disk rates and the busiest readable processes over a shared two-second sampling window using of `/proc/<pid>/io`. Mount the NAS host's `/proc` read-only at `/host-proc` and grant `SYS_PTRACE`, as in `compose.yaml`. This capability gives the container broad access to process information. NAS security settings may still restrict some counters; the response indicates when the sample is incomplete. Rates are totals across devices and may omit cached I/O or kernel activity.

The disk watchdog checks physical-disk busy time every 10 seconds. It notifies allowed Telegram users when a disk remains above 80% busy for three consecutive minutes and sends a recovery notice after it remains below 60% for one minute. It starts sampling process I/O only after 160 seconds of high activity. Process rates cover all disks and do not establish which disk a process used. Active incidents and pending notifications are stored in `/state/disk-watchdog.json`, and failed sends are retried. An interruption after Telegram accepts a message but before its state is saved may result in a duplicate notification.

Disk reports include a script or JAR filename for recognized runtimes when available. If the Docker socket is available, the bot resolves process container IDs to Docker names once per report; otherwise it shows the short ID. Reports do not include complete command lines. The Docker socket gives the container control of the Docker daemon and therefore broad access to the host, even when the socket is mounted read-only. Remove the socket mount from `compose.yaml` to retain ID-only reports.

`/space` reports volume capacity and free space on demand. Disk capacity does not generate alerts. `/services` lists the live Docker container states, including stopped and unhealthy containers. `/queue` fetches show, film, and music queues concurrently and reports partial results if a service is unavailable. OpenCode can use these commands for natural-language questions after the updated image is deployed. Ask OpenCode to search for missing episodes in a show (or a specific season), or for a missing film already in Radarr. These searches can start downloads and include only monitored items; episode searches include aired episodes in monitored regular seasons. For a library-wide search, ask OpenCode to search all missing shows and films, or run `/shows search-all` and `/films search-all`. These actions can start many downloads; they search for files rather than refreshing metadata. Direct commands for individual titles are `/shows search "Show Title" all seasons`, `/shows search "Show Title" season 2`, and `/films search "Film Title" 2020` (year optional).

Use `/seerr search "Title"` to find a film or TV show. To request a particular TV season, use `/seerr request "Exact Show Title" season 2`. To request all regular seasons currently listed in Seerr, use `/seerr request "Exact Show Title" all seasons`. Add the show's first-air year after the title if needed to distinguish matching titles. The bot skips seasons that are already requested or available.

OpenCode replies in English and discovers lights with `/home light.` and radiator timers with `/home heat_now`. It can turn lights on or off and start or cancel `timer.*_heat_now` entities using their configured duration or a requested duration up to one hour. Home Assistant automations manage heating. For other supported entities, use the optional `BATEA_HOME_CONTROL_ENTITIES` list.

OpenCode uses Exa for web searches, selected explicitly so a headless Telegram session does not have to choose a search provider interactively. Search requires outbound access to Exa and can still fail if the provider is unavailable or rate-limited.

`/backups` reads the existing NAS collector's sanitized snapshot from `/secrets/backup-status.json`. The backup watchdog checks it every five minutes, sends one notification when a job fails or its result cannot be interpreted, and sends an update when the issue clears. Snapshots more than two hours old are reported as stale. Notification state is persisted in `/state/backup-alerts.json`; failed deliveries are retried. As with disk alerts, a crash after sending but before saving can duplicate a notification. Backup monitoring starts when a snapshot is first available.

The host's existing Hyper Backup collector requires root access. In DSM Task Scheduler, run the following as root every five minutes to refresh the snapshot in the credentials directory already mounted by the bot:

```bash
/usr/bin/python3 /var/services/homes/BateaCapital-admin/.config/nas-assistant/collect-backup-status.py /var/services/homes/BateaCapital-admin/.config/nas-assistant/backup-status.json
```

The snapshot contains `collected_at` (UTC ISO timestamp) and a `tasks` array with `task_id`, `name`, `state`, and `last_bkp_result`. Boolean results and the textual results `success`, `successful`, `succeeded`, `failed`, `failure`, and `error` are recognized. Other result formats are reported as unknown so they cannot silently appear healthy. This collector reads backup status and does not start backup jobs.

## Publish for Synology URL import

The manual **Publish image** workflow publishes to Docker Hub. To set up publishing:

1. Create the `bateacapitalassistant` repository on Docker Hub. Use public visibility if you want Synology to import without credentials.
2. In the GitHub repository's **Settings → Secrets and variables → Actions**, add the repository secrets `DOCKERHUB_USERNAME` with your Docker Hub username and `DOCKERHUB_TOKEN` with a Docker Hub access token that can write to the repository.
3. In **Actions → Publish image → Run workflow**, start the workflow. It publishes `latest` and the selected version tag to Docker Hub.
4. In Synology **Container Manager → Image → Action → Import → Add From URL**, enter `https://hub.docker.com/r/<docker-hub-username>/bateacapitalassistant`.
