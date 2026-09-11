# Alodra Backend — Deployment Checklist

## Required before production

- Set `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` to the production PostgreSQL database.
- Set `JWT_SECRET` to a random 256-bit-or-longer secret.
- Set `CORS_ALLOWED_ORIGINS` to the exact HTTPS frontend origin(s).
- Keep `COOKIE_SECURE=true` when serving through HTTPS.
- Set `REDIS_HOST`, `REDIS_PORT`, and `REDIS_PASSWORD` for the production Redis instance.
- Set `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, and `RAZORPAY_WEBHOOK_SECRET` before enabling payments.
- Configure the Razorpay webhook URL and verify the webhook secret matches the environment variable.
- Configure `R2_ACCOUNT_ID`, `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY`, `R2_BUCKET`, and `R2_PUBLIC_BASE_URL` before using admin image uploads.
- Configure SMTP (`MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_FROM`) if email login/verification, password reset, or order emails are enabled.
- Set `GOOGLE_CLIENT_ID` if Google Sign-In is enabled. The backend now starts with Google disabled when this is blank.
- Set `ADMIN_EMAIL` and `ADMIN_PASSWORD` only if the startup admin seeder is desired; use a unique production password.
- Keep `MAIL_DEV_LOG_SECRETS=false` and `SMS_DEV_LOG_OTP=false` in production.
- Put a TLS-terminating reverse proxy/load balancer in front of the backend when using the Docker Compose topology.
- If the reverse proxy overwrites `X-Forwarded-For` and is trusted, set `TRUST_FORWARDED_HEADERS=true`; otherwise leave it false.

## Verification

Build and run the backend with a network-enabled Maven/JDK environment before the final deployment:

```bash
mvn clean verify
```

For the containerized deployment:

```bash
docker compose build --no-cache backend
docker compose up -d
```

Then verify:

```bash
curl http://127.0.0.1:8080/actuator/health
```

The health endpoint should return an `UP` status without exposing database or Redis details.

## Important

This source tree was statically checked after the package reorganization. Full Maven compilation/test execution could not be performed in the current execution environment because Maven and Docker are not installed and external package downloads are unavailable. Run `mvn clean verify` in your deployment/CI environment before accepting the build.
