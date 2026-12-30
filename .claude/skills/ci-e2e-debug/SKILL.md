---
name: ci-e2e-debug
description: Download and inspect CI e2e test logs from GitHub Actions artifacts. Use when investigating e2e test failures in CI.
argument-hint: "<RUN_ID or GitHub Actions URL>"
---

# CI E2E Debug Skill

Download test log artifacts from a GitHub Actions CI run and inspect them for errors.

## Steps

1. **Find the artifact**: Use `gh api` to list the log artifacts of the given CI run, `e2e-logs-<case>`:
   ```bash
   gh api --paginate "repos/apache/skywalking-graalvm-distro/actions/runs/<RUN_ID>/artifacts?per_page=100" \
     --jq '.artifacts[] | select(.name | startswith("e2e-logs-")) | {id, name}'
   ```

2. **Download and extract**: Download the artifact zip and extract it:
   ```bash
   cd /tmp && rm -rf e2e-debug-logs && mkdir e2e-debug-logs && cd e2e-debug-logs
   gh api repos/apache/skywalking-graalvm-distro/actions/artifacts/<ARTIFACT_ID>/zip > artifact.zip
   unzip -o artifact.zip
   ```

3. **Inspect OAP logs**: Look for errors in the OAP server logs:
   ```bash
   # Find OAP log files: oap/std.log of a Compose case, skywalking-oap-*.log of one on kind
   find /tmp/e2e-debug-logs -path '*oap*/std.log' -o -name 'skywalking-oap-*.log'
   # Check for errors
   grep -E "ERROR|Exception|FATAL" <log_file> | head -30
   ```

4. **Inspect other component logs**: Check BanyanDB, UI, and other pod logs as needed.

5. **Report findings**: Summarize the root cause error from the logs.

## Notes
- The e2e framework writes the logs to `$SW_INFRA_E2E_LOG_DIR`, and the job's "Upload E2E logs" step uploads that
- A Compose case has a directory per service with its `std.log`; a case on kind has namespace and pod names
- OAP init pods may have different errors than the main OAP pod — check all of them
- Common errors: missing native-image metadata (`NoSuchMethodException`, `ClassNotFoundException`, `NoClassDefFoundError`, "No serializer found"), "no pre-compiled class", storage connection issues, module initialization errors. The image compiles no rule at run time, so a rule that does not compile fails the build, not a case
- This distro shares the e2e infrastructure with upstream apache/skywalking
