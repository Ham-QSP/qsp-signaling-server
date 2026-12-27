# Developers

This document gathers information useful for maintaining, building, and releasing the QSP Signaling Server. It complements the main README with contributor-oriented details.

## CI/CD pipeline

The GitHub Actions workflow is defined in `.github/workflows/ci.yaml`.

### Continuous integration

On pull requests targeting `main`, and on pushes to `main` or `ciTest`, the pipeline:

- checks out the sources;
- initializes CodeQL analysis for Java;
- installs Temurin JDK 25;
- runs Maven verification with `mvn --batch-mode --update-snapshots verify`;
- runs the CodeQL analysis;
- uploads the generated JAR as a workflow artifact.

On pushes to `main`, after the Maven build succeeds, the pipeline also builds and pushes the Docker image:

```text
f4fez/qsp-signaling-server:latest
```

### Release pipeline

Releases are started manually from GitHub Actions with the `Signaling server CI` workflow and the `Run workflow` button on the `main` branch.

The release job:

- configures Git for the GitHub Actions bot;
- runs the Maven Release Plugin with `release:prepare release:perform`;
- updates the project version for the release, commits the next `-SNAPSHOT` version, and creates a Git tag named `v<version>`;
- creates a GitHub Release from the generated tag;
- attaches the generated JAR to the GitHub Release;
- builds and pushes Docker images tagged with the released version and `latest`;
- publishes `documentation/docker-hub-overview.md` as the Docker Hub repository overview.

The Docker images pushed during a release are:

```text
f4fez/qsp-signaling-server:<version>
f4fez/qsp-signaling-server:latest
```

### How to create a release

1. Go to the repository on GitHub.
2. Open `Actions`.
3. Select `Signaling server CI`.
4. Click `Run workflow`.
5. Select the `main` branch.
6. Optionally set:
   - `release_version`, for example `1.0.0`;
   - `development_version`, for example `1.0.1-SNAPSHOT`.
7. Start the workflow.

If no version is provided, the Maven Release Plugin uses the current project version without `-SNAPSHOT` as the release version and computes the next development version.

The pipeline requires the following repository secrets to push the Docker image:

```text
DOCKER_HUB_USERNAME
DOCKER_HUB_TOKEN
```

The same Docker Hub secrets are used to publish the Docker Hub overview.

The repository must also allow `GITHUB_TOKEN` to push the release commits and Git tag, and to create the GitHub Release.

## Roles and station provisioning

Roles are read from the `roles` claim of the access token (prefix `ROLE_` is added).

- `ADMIN`: can create stations and grants.
- `SYS_AUTH`: used by the authentication server only, with a short-lived internal token, to provision the station of a newly registered user.

`POST /station` is open to `ADMIN` and `SYS_AUTH`. When a station with the same `mainQRZ` already exists it answers `409` with the station id:

```json
{ "message": "Station F4FEZ already exists", "stationId": "3f1c…" }
```

`POST /station/{stationId}/grant` is open to the station OWNER, `ADMIN` and `SYS_AUTH`. It is idempotent: when the subject already has a grant on the station, that grant gets the sent role, whatever it is (it can raise or lower), instead of a duplicate being created.

### Station roles

A grant has one of three roles, from the lowest: `MEMBER` < `TRANSMITTER` < `OWNER`.

- `MEMBER`: listens and reads the station, cannot transmit.
- `TRANSMITTER`: same, and may transmit. It has no owner operation (grants, invitations, agents).
- `OWNER`: may transmit and manages the station.

`POST /client/signal` reads the grant of the caller and sends `canTransmit` (`true` for `TRANSMITTER` and `OWNER`) to the agent in `CLIENT_INIT`: `{"sdp":"…","canTransmit":true}`. It is read at each connection only: a role changed meanwhile applies at the next connection.

Accepting an invitation never lowers a role: the grant gets the highest of its current role and the invited one. Only the grant API (`POST`/`PUT`) sets a role as given.
