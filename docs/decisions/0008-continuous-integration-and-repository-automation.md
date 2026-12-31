---
status: accepted
date: 2026-10-20
decision-makers: Kanishk Gupta
---

# Continuous integration and repository automation

## Context and Problem Statement

Pre-commit hooks run only on machines that installed them, so pull requests need their own checks. The Java build needs jOOQ sources generated from a migrated database ([ADR 0007](0007-per-service-database-schemas.md)).

What runs on pull requests and on `main`, how are pull requests labeled, what keeps dependencies current, and what rules do workflows follow?

## Considered Options

* GitHub Actions workflows with Dependabot, CodeQL default setup and zizmor.
* Labels for the Conventional Commit type, instead of or next to path labels.
* One third-party labeler, such as `srvaroa/labeler`.
* Renovate instead of Dependabot.
* An advanced CodeQL workflow instead of default setup.
* A PostgreSQL service container instead of `compose.yaml`.
* The title check as a job in the CI workflow.
* `pull_request_target` instead of `pull_request` for labels, allowed by a GitHub Actions policy.

## Decision Outcome

Chosen option: "GitHub Actions workflows with Dependabot, CodeQL default setup and zizmor", because it uses GitHub's own services where they exist, and CI runs the same tools and commands as a local checkout.

* Type labels repeat the title, need a custom script because `actions/labeler` cannot read titles, and are hard to tell apart from path labels.
* A third-party labeler would run another publisher's code in a job with a write token.
* Renovate also updates mise tools, but it is a third-party app with write access.
* An advanced CodeQL workflow is one more file with pins to maintain.
* A service container repeats the image digest from `compose.yaml`, and the two copies could drift.
* A title check needs the `edited` event. In the CI workflow, a title edit would rerun the build, or show it as skipped and hide a failure.
* `pull_request_target` would also label pull requests from forks, but GitHub blocks it on public repositories by default. The policy that allows it is a repository setting, so it is not reviewed in pull requests.

### Rules for every workflow

* Pin each action to a full commit SHA, with its version in a comment.
* Set `permissions: {}` at the top of the workflow, and give each job only the permissions it needs.
* Use `pull_request`, not `pull_request_target`, which gives runs for pull requests from forks a write token and access to secrets.
* In a workflow whose jobs belong to different events, give every job an `if:` on `github.event_name`, so a job never runs on another job's event.
* Never put text that a pull request author controls, such as `${{ github.event.pull_request.title }}`, into a script. Read it from the event payload inside the script.
* Run jobs on a named runner image, such as `ubuntu-24.04`, not `ubuntu-latest`.
* `actionlint`, `yamlfmt` and zizmor check workflows in pre-commit.

### CI workflow

`ci.yml` runs on every pull request and on every push to `main`. A new push to a pull request cancels the run in progress. Each job installs only the tools it needs from `mise.lock`, and ignores local settings ([ADR 0010](0010-centralized-development-workflow.md)).

* The `lint` job runs every pre-commit hook on the whole repository.
* The `build` job runs Gradle on the pinned JDK and validates the wrapper. It starts PostgreSQL from `compose.yaml`, creates the catalog schema with its migration role and the guild schema with its roles, migrates both schemas and generates the jOOQ sources. It checks the guild constraints and grants, runs the guild seed twice to prove that it is repeatable, and fails if the committed ER diagrams differ from the migrated schema. Then it builds and tests the Java modules and the convention plugins.
* Database passwords are random, masked and exist only for the job. No credential is in a tracked file or on a command line.
* The `discord` job installs the locked npm dependencies, checks types, tests and builds. It needs no Discord credentials and never registers commands or connects to Discord.

### Pull request title

`pr-title.yml` fails a pull request whose title is not a Conventional Commit. It accepts the standard types, an optional scope and any subject.

### Labels

* Each path label names a part of the repository. A pull request has every label whose paths it changes, so it can have several or none. The labeler removes a path label when the pull request stops changing its paths.
* A new service gets its own label. Define every path label in both `.github/labels.yml` (name, color and description) and `.github/labeler.yml` (paths). `labels.yml` also defines labels for planning issues, which the labeler never applies.
* GitHub's default `documentation` label is reused for documentation paths. GitHub's other default labels stay as they are, for issues.
* A push to `main` that changes `labels.yml` updates the repository's labels. This sync uses `skip-delete`, because deleting a label removes it from every issue and pull request. Delete labels by hand, or rename them with `from_name`.
* The labeler reads `labeler.yml` from `main`, so a change to the rules applies only after it is merged. Its token cannot create labels, and the sync creates a new label only after the merge, so an unmerged rule could name a label that does not exist.
* A pull request from a fork gets a read-only token, so the labeler skips it. Label it by hand.

### Dependabot

* Dependabot updates the action pins, Gradle (the version catalog and the wrapper), the PostgreSQL image, the pre-commit hook revision and the npm packages of `services/discord`.
* Each ecosystem gets one grouped pull request a week. Releases younger than seven days are skipped, because they are the likeliest to be broken or malicious.
* Titles use the `chore` type with a scope, so they pass the title check. Dependabot opens its pull requests with the `dependencies` label. The rule for that label also matches `dependabot/` branches, because the labeler would otherwise remove it from updates that change none of its paths.
* Dependabot does not support mise, so update the tools in `mise.toml` by hand.

### Security scanning

* Use GitHub's default setup for CodeQL. It is a repository setting with no workflow file, and it analyzes Java without a build, so it needs no database. Default setup covers the code and the workflows, on pull requests, on pushes to `main` and weekly.
* zizmor checks the workflows and the Dependabot configuration for insecure patterns. It runs as an offline pre-commit hook, so it needs no token.
* An accepted zizmor finding gets an inline `# zizmor: ignore[<audit>]` comment with the reason.

### Consequences

* Good, because every pull request is linted, built and tested with the same tool versions as a local checkout.
* Good, because labels show which parts of the repository a pull request touches, and their definitions are reviewed and can be recreated.
* Good, because pinned versions get update pull requests, except the mise tools.
* Good, because insecure workflow patterns fail locally, before they are pushed.
* Bad, because the build job needs Docker and a database, so it is slower than a plain Gradle build.
* Bad, because a new path label goes in two files, and a label change cannot be previewed before it is merged.
* Bad, because a pull request from a fork is labeled by hand, and one with a merge conflict is labeled only after the conflict is resolved.
* Bad, because changes to the CodeQL default setup are not reviewed in pull requests.
* Bad, because the title check and the label sync run third-party actions, and the token of the label sync can write issues.

## More Information

* Files: [CI](../../.github/workflows/ci.yml), [title](../../.github/workflows/pr-title.yml) and [labels](../../.github/workflows/labels.yml) workflows, [label definitions](../../.github/labels.yml), [path rules](../../.github/labeler.yml), [Dependabot](../../.github/dependabot.yml) and [pre-commit](../../.pre-commit-config.yaml) configuration.
* To repeat the build job against a [throwaway database](../../services/guild/schema/README.md#full-check-in-a-throwaway-container), supply its settings explicitly and set `MISE_NO_ENV=1`.
* GitHub: [the default block on `pull_request_target`](https://docs.github.com/en/actions/reference/security/securely-using-pull_request_target#default-policy-for-pull_request_target), [secure use of Actions](https://docs.github.com/en/actions/reference/security/secure-use) and [code scanning setup](https://docs.github.com/en/code-security/how-tos/find-and-fix-code-vulnerabilities/configure-code-scanning/configure-code-scanning).
* [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/) and [zizmor](https://docs.zizmor.sh/).
