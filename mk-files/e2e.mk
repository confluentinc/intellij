# Semaphore steps for the UI tests (`make test-ui`). The epilogue targets skip cleanly when the tests
# never ran, so a failed setup doesn't hide behind an epilogue error. The IDE isn't cached yet: unpacked, it's
# about 4.8 GB, so each run downloads it.
E2E_IDE_VERSION := $(shell sed -n 's/^version=//p' testUi/ide.properties)
E2E_RESULTS_DIR ?= build/test-results/testUi
E2E_REPORTS_DIR ?= build/reports/e2e
# the harness's own tests need no IDE, so CI runs and reports them with the unit tests, not in the E2E job
E2E_HARNESS_PACKAGE := io.confluent.intellijplugin.e2e.harness
# set by ui-tests.yml, to tell its results and artifacts from the smoke run's
E2E_RUN_LABEL ?=
E2E_ARCHIVE := e2e$(if $(E2E_RUN_LABEL),-$(E2E_RUN_LABEL))-linux-x64-$(E2E_IDE_VERSION).tgz

.PHONY: ci-e2e-install-deps
ci-e2e-install-deps:
	sudo apt-get update -qq -o Acquire::Retries=3
	sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq -o Acquire::Retries=3 --no-install-recommends $$(grep -v '^#' testUi/docker/apt-packages.txt)

.PHONY: ci-e2e-publish
ci-e2e-publish:
	@files=$$(find $(E2E_RESULTS_DIR) -name "TEST-*.xml" 2>/dev/null); \
	if [ -n "$$files" ]; then \
		test-results publish $$files --name "IntelliJ $(E2E_IDE_VERSION) E2E$(if $(E2E_RUN_LABEL), $(E2E_RUN_LABEL)) (linux x64)" --force; \
	else \
		echo "No UI test results in $(E2E_RESULTS_DIR), skipping publish"; \
	fi

.PHONY: ci-e2e-artifacts
ci-e2e-artifacts:
	@if [ -d $(E2E_REPORTS_DIR) ]; then \
		tar -czf $(E2E_ARCHIVE) -C $(dir $(E2E_REPORTS_DIR)) $(notdir $(E2E_REPORTS_DIR)) && \
		artifact push job $(E2E_ARCHIVE) --force && \
		artifact push workflow $(E2E_ARCHIVE) --force; \
	else \
		echo "No UI test reports in $(E2E_REPORTS_DIR), skipping artifacts"; \
	fi

# an IDE or Gradle daemon killed for memory leaves no trace in the job log, only in the kernel log
.PHONY: ci-e2e-diagnostics
ci-e2e-diagnostics:
	@free -m
	@sudo dmesg -T 2>/dev/null | grep -iE 'out of memory|killed process' | tail -n 5 || true
