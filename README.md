# KZT Converter

## What it does

A small HTTP service that converts amounts between Kazakhstani tenge (KZT)
and a few other currencies (USD, EUR, RUB). Rates are hard-coded — there is
no database and no external API.

| Endpoint | Example | Answer |
|---|---|---|
| `GET /` | `/` | short greeting |
| `GET /healthz` | `/healthz` | `ok` (200) |
| `GET /rates` | `/rates` | tenge per 1 unit of each currency |
| `GET /convert` | `/convert?from=USD&to=KZT&amount=10` | `5000.00` |

Unknown currency or a missing / non-numeric `amount` returns `400`.

## How to run it

Needs JDK 17+ (no Maven or Gradle).

```bash
./scripts/run.sh                 # listens on port 8080
PORT=9000 ./scripts/run.sh       # or any port you choose
curl "localhost:8080/convert?from=EUR&to=KZT&amount=3"
```

The service reads the port from the `PORT` environment variable, defaults to
**8080**, and binds to `0.0.0.0`.

## How to test it

```bash
./scripts/test.sh
```

Starts the real server on a free port, calls it over HTTP, prints one line per
check and a final `TESTS: n/n`. Exits `0` only when every test passes.

## Layout

```
src/Server.java        HTTP endpoints
src/Converter.java     conversion logic and rates
tests/ServerTests.java tests (plain Java, no JUnit)
scripts/run.sh         start the service
scripts/test.sh        run the tests
```

## From a commit to production

```
git push (main) -> CI: tests -> build, smoke test /healthz, Trivy scan
  -> image ghcr.io/nurdsaga16/kzt-converter:<commit SHA>
  -> "Deploy <SHA>" commit changes ONE line: image: in k8s/deployment.yaml
  -> Argo CD (Application kzt-converter) pulls main, path k8s/
  -> 2 Pods of Deployment kzt-converter, readiness /healthz, Service kzt-converter
  -> Prometheus scrapes /metrics on each Pod -> Grafana dashboard "kzt-red"
```

The same 40-character commit SHA is the image tag, the `image:` line in Git,
the image running in the Pods. CI never touches the cluster: Argo CD pulls.

## How to deploy it

1. Merge to `main`. CI (`.github/workflows/ci.yml`) tests, builds, scans and
   pushes `ghcr.io/nurdsaga16/kzt-converter:<full commit SHA>`.
2. Put that SHA in `k8s/deployment.yaml` (`image:`), commit and push to `main`.
3. Argo CD (`argocd/application.yaml`, automated sync with prune and self-heal)
   applies `k8s/` to the cluster. Check it:

```bash
kubectl apply -f argocd/application.yaml       # once, to create the Application
kubectl -n argocd get application kzt-converter
kubectl get pods -l app=kzt-converter
```

Settings (`PORT`, `GREETING`) come from the ConfigMap `kzt-config`
(`k8s/configmap.yaml`). The secret `app-secret` is created by hand on the
cluster and is never in Git.

## Observability

The service exposes `GET /metrics` (Prometheus format): the counter
`http_requests_total{method,route,code}` and the histogram
`http_request_duration_seconds`. The `route` label is the route template, not
the URL, so random paths cannot create endless series.

```bash
docker compose -f monitoring/compose.yaml up -d --build   # app + Prometheus + Grafana on the laptop
```

Grafana: http://localhost:3000, the dashboard `dashboards/notes.json`
(rate, errors, p95/p99 latency). In the cluster, the Pod annotations
`prometheus.io/*` in `k8s/deployment.yaml` tell Prometheus what to scrape.

## Infrastructure as code

`infra/` describes the service for Docker with Terraform (provider pinned,
`.terraform.lock.hcl` committed, state never committed):

```bash
cd infra && terraform init && terraform plan && terraform apply
terraform destroy
```

## Rollback

Argo CD deploys what is on the `main` branch, from the `k8s` folder.
To roll back, undo the commit that deployed the bad version, with a new commit:

    git log --oneline -- k8s
    git revert <commit>
    git push

Argo CD deploys the previous version within three minutes. Do not use
`kubectl rollout undo`: self-heal would put the bad version back.

## What I would change for production

- `app-secret` is made by hand on the cluster; in production a vault with
  External Secrets, and rotation.
- Rates are hard-coded; a real service would read them from an API or a
  database, with its own health checks.
- One cluster, one namespace, no staging: I would add a staging environment
  and promote the same image SHA to production.
- Prometheus and Grafana run on the laptop; production needs alerts (error
  rate, p99 latency, `up == 0`) and an on-call route.
- Terraform state is local; a remote, locked backend would be needed for a team.
