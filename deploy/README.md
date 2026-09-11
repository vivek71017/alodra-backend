# Alodra — required deployment topology

This is documentation, not a specific proxy config — no Nginx/Caddy/ALB config file
is included in this repo because the actual production target (which cloud, which
proxy, which domain) wasn't specified. Do not run `docker-compose.yml` on a public
host without something in front of it that does what's described below; the backend
container now binds to `127.0.0.1:8080` specifically so that mistake fails loudly
(connection refused from outside) instead of silently exposing an unproxied backend.

## Required topology

```
Internet
   |
   v
Reverse proxy (Nginx / Caddy / your cloud load balancer)
   - terminates TLS (HTTPS)
   - overwrites/strips any client-supplied X-Forwarded-For before forwarding
   - forwards the real client IP as X-Forwarded-For
   - proxies to 127.0.0.1:8080 on the same host, or the backend's internal
     network address in a multi-host setup
   |
   v
Spring Boot backend (this repo) — 127.0.0.1:8080, never exposed directly
   |
   v
PostgreSQL (127.0.0.1:5432) / Redis (127.0.0.1:6379) — never exposed directly
```

## Why this matters specifically for this application

`RateLimitFilter` reads `X-Forwarded-For` to key IP-based limits (auth, OTP-by-IP,
product search, webhook) — but only when `app.security.trust-forwarded-headers=true`
(env var `TRUST_FORWARDED_HEADERS`). This defaults to `false`. If you deploy behind a
proxy, you must:

1. Confirm your proxy actually overwrites any inbound `X-Forwarded-For` header from
   the client (every major proxy does this correctly by default — Nginx's
   `proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;` appends rather than
   trusts the client's value verbatim, which is what you want).
2. Only then set `TRUST_FORWARDED_HEADERS=true`.

If you set `TRUST_FORWARDED_HEADERS=true` without actually being behind a proxy that
sanitizes the header, every IP-based rate limit in the app becomes bypassable by
sending a forged `X-Forwarded-For` header — this is worse than not trusting it at all,
so the flag is off by default and this is a deliberate, explicit opt-in rather than
something the app tries to auto-detect.

## What's still your decision, not something we inferred

- Which proxy/LB you actually use, and its config file — not included here.
- TLS certificate provisioning (Let's Encrypt via the proxy, a managed cert from your
  cloud provider, etc.) — not included here.
- Whether Postgres/Redis need to be reachable from a separate host (multi-host
  deployment) — the current `docker-compose.yml` assumes a single-host deployment
  where the proxy, backend, Postgres, and Redis are co-located.
