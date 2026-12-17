# Semaphore steps for the UI smoke tests (`make test-ui`). The epilogue targets skip cleanly when the tests
# never ran, so a failed setup doesn't hide behind an epilogue error. The IDE isn't cached yet: unpacked, it's
# about 4.8 GB, so each run downloads it.
E2E_IDE_VERSION := $(shell sed -n 's/^version=//p' testUi/ide.properties)
E2E_RESULTS_DIR ?= build/test-results/testUi
E2E_REPORTS_DIR ?= build/reports/e2e
E2E_ARCHIVE := e2e-linux-x64-$(E2E_IDE_VERSION).tgz

.PHONY: ci-e2e-install-deps
ci-e2e-install-deps:
	sudo apt-get update -qq -o Acquire::Retries=3
	sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq -o Acquire::Retries=3 --no-install-recommends $$(grep -v '^#' testUi/docker/apt-packages.txt)

.PHONY: ci-e2e-publish
ci-e2e-publish:
	@$(call publish-e2e-results,IntelliJ $(E2E_IDE_VERSION) E2E (linux x64),! -name '$(E2E_HARNESS_RESULTS)')
	@$(call publish-e2e-results,E2E harness tests,-name '$(E2E_HARNESS_RESULTS)')

# the harness's own unit tests get a report of their own, so the E2E report lists only UI scenarios
E2E_HARNESS_RESULTS := TEST-io.confluent.intellijplugin.e2e.harness.*.xml

# $(1): report name, $(2): extra find filter
define publish-e2e-results
files=$$(find $(E2E_RESULTS_DIR) -name 'TEST-*.xml' $(2) 2>/dev/null); \
if [ -n "$$files" ]; then \
	test-results publish $$files --name "$(1)" --force; \
else \
	echo "No \"$(1)\" results in $(E2E_RESULTS_DIR), skipping publish"; \
fi
endef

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
