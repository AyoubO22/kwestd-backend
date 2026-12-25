# Kwestd backend

[![CI](https://github.com/AyoubO22/kwestd-backend/actions/workflows/ci.yml/badge.svg)](https://github.com/AyoubO22/kwestd-backend/actions/workflows/ci.yml)

The backend of [Kwestd](https://github.com/AyoubO22/Gameboxd), a Letterboxd for video games: accounts, game libraries, an activity feed and recommendations.

`Java 21` `Spring Boot` `PostgreSQL + pgvector` `Kafka` `Redis` `Docker` `Prometheus + Grafana`

The iOS app runs on a small PocketBase server, which this one is meant to replace step by step. For now the two run side by side: PocketBase keeps the accounts and the social features, this backend provides the recommendations (see [Beside PocketBase](#beside-pocketbase) and [What's missing](#whats-missing)).

## How it works

```mermaid
flowchart LR
  app[iOS app] --> api[Spring Boot API]
  api -->|change + event, one transaction| pg[(PostgreSQL)]
  pg -->|outbox relay| kafka{{Kafka}}
  kafka --> feed[Feed projector] --> redis[(Redis)]
  kafka --> trend[Trending projector] --> pg
  redis -->|first page of the feed| api
  csv[Steam datasets] --> jobs[Import and training jobs] --> pg
```

One deployable, split by feature: `auth`, `library`, `social`, `feed`, `catalog`, `reco`, `events`.

- **No lost event, none counted twice.** An activity and its event are written in the same transaction ([outbox](src/main/java/be/ayoubo/kwestd/events/OutboxRelay.java)), then relayed to Kafka at least once. Consumers handle repeats: a feed insert is naturally idempotent, a counter records the events it has applied. Unreadable messages go to a dead-letter topic.
- **The cache can't leak.** Redis only holds activity ids. Follows, blocks and privacy are checked in SQL on every read, so a stale entry never shows something the reader lost access to. Without Redis, reads fall back to the database.
- **Sessions that notice theft.** Refresh tokens work once and are stored hashed. Replaying one signs out the whole session family.
- **Imports that survive a crash.** The [catalog import](src/main/java/be/ayoubo/kwestd/catalog/CatalogImporter.java) commits each chunk with its position and resumes from there. Rows wait in a staging table, and a file with too many bad rows, or suspiciously small, never reaches the catalog.

## Recommendations

Matrix factorization for implicit feedback ([Hu, Koren and Volinsky, 2008](https://doi.org/10.1109/ICDM.2008.22)), [written in plain Java](src/main/java/be/ayoubo/kwestd/reco/Als.java) without an ML library. A new player is placed among the games by solving one small linear system at request time, so recommendations follow the library without retraining. The same system gives each owned game's share of a score, which is where "because you played X" comes from.

Kwestd doesn't have enough players to learn from, so the model is trained on a public dataset of Steam play times: 10,549 players and 1,131 games once matched to the catalog. 20% of the games of 2,040 players were hidden, then ranked:

| Model | NDCG@10 | Recall@10 | Catalog shown |
| --- | --- | --- | --- |
| Popularity | 0.199 | 0.267 | 2.7% |
| Content (genres, tags, developer) | 0.082 | 0.113 | 74.7% |
| Item neighbours (cosine) | 0.222 | 0.296 | 40.7% |
| **ALS (served)** | **0.256** | **0.336** | 13.0% |

ALS beats popularity by 0.056 (95% interval: 0.045 to 0.067) and item neighbours by 0.033 (0.022 to 0.044).

What the numbers changed, and what they don't say:

- Content similarity was meant to serve new players. It lost to plain popularity, so it now only powers "similar games".
- On validation data, ALS catches up with popularity once two games are known. Below that, players get the popular ones.
- Hyperparameters were chosen on a validation split. The first grid had its best point on the edge, so I widened it after having seen one test result; the final choice still came from validation, and scored slightly lower on test than the first one (0.256 against 0.262).
- Hiding games at random measures how well owned games are found again, not whether players like what they discover. The dataset is also old, and 22% of its plays match no game in the catalog.

## Load test

[`load/mix.js`](load/mix.js): 50 simultaneous users with no pause, 40 s, after a warm-up. API, database, Kafka, Redis and k6 shared one 4-core machine.

**About 650 requests per second, no failure in 32,208 requests.**

| | median | p95 |
| --- | --- | --- |
| Feed | 63 ms | 120 ms |
| Recommendations | 55 ms | 121 ms |
| Trending | 32 ms | 79 ms |
| Publish an activity | 82 ms | 148 ms |

These figures come from a tiny database (hundreds of players, a few thousand activities). They say little about a large one.

The first run failed: the API froze after exactly 20 recommendations, the size of the connection pool. `JdbcClient`'s `stream()` holds its connection until closed, and I wasn't closing it. A [regression test](src/test/java/be/ayoubo/kwestd/reco/RecommendationTest.java) now covers it. The next bottleneck was a join that read the whole catalog for every recommendation; ranking the vectors first halved the p95.

## Run it

Needs Java 21 and Docker.

```bash
cp .env.example .env              # then fill in the two secrets
./mvnw package                    # runs the tests, with real Postgres, Kafka and Redis containers
docker compose build api

./scripts/fetch-data.sh
docker compose run --rm job import-catalog /data/steam.csv
docker compose run --rm job import-interactions /data/steam-200k.csv
docker compose run --rm job train

docker compose --profile monitoring up -d
```

- API documentation: http://localhost:8080/docs
- Dashboard: http://localhost:3000/d/kwestd
- Model comparison: `docker compose run --rm job evaluate`

Load test:

```bash
KWESTD_LIMIT_REGISTER=100000 KWESTD_LIMIT_ACTIVITIES=1000000 docker compose up -d
docker run --rm --network host -v ./load:/load:ro grafana/k6 run /load/mix.js
```

## Beside PocketBase

Set `KWESTD_POCKETBASE_URL` and the accounts belong to PocketBase: sign-up and passwords are closed here. The app sends its PocketBase token to `POST /api/v1/auth/pocketbase`; this server asks PocketBase whose it is, then opens a 15-minute session under the same id. Nobody signs up twice and no password travels.

Linked players are private to each other here, because blocks and the public/private switch stay in PocketBase. A player the app hasn't connected for 30 days is erased, which covers accounts deleted while this server was down.

## What's missing

Before the iOS app can switch over completely:

- moderation (offensive words, reports), which the current server has;
- comments, online backups, Steam sign-in and the IGDB proxy;
- password reset by e-mail;
- moving existing accounts.

Before exposing it to the internet: HTTPS in front of it, and forwarded-address handling set for that proxy, since registration and login limits count per IP address. Kafka runs as a single broker, so it isn't highly available.
