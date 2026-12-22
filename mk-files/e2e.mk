# Semaphore steps for the UI smoke tests (`make test-ui`). The epilogue targets skip cleanly when the tests
# never ran, so a failed setup doesn't hide behind an epilogue error. The IDE isn't cached yet: unpacked, it's
# about 4.8 GB, so each run downloads it.
E2E_IDE_VERSION := $(shell sed -n 's/^version=//p' testUi/ide.properties)
E2E_RESULTS_DIR ?= build/test-results/testUi
E2E_REPORTS_DIR ?= build/reports/e2e
# the harness's own tests need no IDE, so CI runs and reports them with the unit tests, not in the E2E job
E2E_HARNESS_PACKAGE := io.confluent.intellijplugin.e2e.harness
E2E_ARCHIVE := e2e-linux-x64-$(E2E_IDE_VERSION).tgz
# heap dumps can hold the signed-in IDE's OAuth tokens, which the secret scan can't recognize; a test dir holding
# SecretScan.INCOMPLETE_MARKER was never cleared by the scan (GNU tar, as on the CI agent)
E2E_ARCHIVE_EXCLUDES := --exclude='*.hprof' --exclude-tag-all=SCAN-INCOMPLETE

.PHONY: ci-e2e-install-deps
ci-e2e-install-deps:
	sudo apt-get update -qq -o Acquire::Retries=3
	sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq -o Acquire::Retries=3 --no-install-recommends $$(grep -v '^#' testUi/docker/apt-packages.txt)

.PHONY: ci-e2e-publish
ci-e2e-publish:
	@files=$$(find $(E2E_RESULTS_DIR) -name "TEST-*.xml" 2>/dev/null); \
	if [ -n "$$files" ]; then \
		test-results publish $$files --name "IntelliJ $(E2E_IDE_VERSION) E2E (linux x64)" --force; \
	else \
		echo "No UI test results in $(E2E_RESULTS_DIR), skipping publish"; \
	fi

.PHONY: ci-e2e-archive
ci-e2e-archive:
	@if [ -d $(E2E_REPORTS_DIR) ]; then \
		find $(E2E_REPORTS_DIR) -name SCAN-INCOMPLETE | sed 's|/SCAN-INCOMPLETE$$| left out of the artifact: its secret scan never cleared it|'; \
		tar -czf $(E2E_ARCHIVE) $(E2E_ARCHIVE_EXCLUDES) -C $(dir $(E2E_REPORTS_DIR)) $(notdir $(E2E_REPORTS_DIR)); \
	else \
		echo "No UI test reports in $(E2E_REPORTS_DIR), skipping artifacts"; \
	fi

.PHONY: ci-e2e-artifacts
ci-e2e-artifacts: ci-e2e-archive
	@if [ -f $(E2E_ARCHIVE) ]; then \
		artifact push job $(E2E_ARCHIVE) --force && \
		artifact push workflow $(E2E_ARCHIVE) --force; \
	fi

# an IDE or Gradle daemon killed for memory leaves no trace in the job log, only in the kernel log
.PHONY: ci-e2e-diagnostics
ci-e2e-diagnostics:
	@free -m
	@sudo dmesg -T 2>/dev/null | grep -iE 'out of memory|killed process' | tail -n 5 || true
