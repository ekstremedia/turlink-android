# TurLink Android app: everyday commands. Run `make` or `make help` for the tour.
#
# Written for macOS GNU Make 3.81 and /bin/bash 3.2 (no .ONESHELL, no $(file ...)).

SHELL := /bin/bash
.DEFAULT_GOAL := help

AVD       ?= TurLink_Pixel_9_API36
BACKEND   ?= ../turlink
API_PORT  ?= 8140
EMU       := scripts/emu.sh
DEBUG_APK := app/build/outputs/apk/debug/app-debug.apk

export ANDROID_HOME     ?= $(HOME)/Android/Sdk
export ANDROID_SDK_ROOT ?= $(ANDROID_HOME)
JDK17 := $(firstword $(wildcard $(HOME)/.jdks/jdk-17*/Contents/Home))
export JAVA_HOME        ?= $(JDK17)
export PATH             := $(ANDROID_HOME)/cmdline-tools/latest/bin:$(ANDROID_HOME)/platform-tools:$(ANDROID_HOME)/emulator:$(JAVA_HOME)/bin:/opt/homebrew/bin:$(PATH)
export AVD
export API_PORT

.PHONY: help context doctor \
	dev dev-cold up down emulator-stop phone status hosts keyboard grant-location \
	verify test lint fmt check-scripts e2e e2e-stats \
	build-debug install-debug clean \
	shot ui logs crash anim-off anim-on route-walk location emu \
	tester tester-help

##@ Workspace & setup

context: ## Show directory, branch, pending changes, worktrees, and connected devices
	@echo "Workspace:  DEV (turlink-android)"
	@echo "Directory:  $$(pwd -P)"
	@echo "Branch:     $$(git symbolic-ref --short -q HEAD 2>/dev/null || git rev-parse --abbrev-ref HEAD 2>/dev/null || echo '(detached)')"
	@echo "Commit:     $$(git rev-parse --short HEAD 2>/dev/null || echo '(no commits yet)')"
	@echo "JAVA_HOME:  $(JAVA_HOME)"
	@echo "ANDROID:    $(ANDROID_HOME) (AVD=$(AVD))"
	@echo ""
	@echo "--- git status ---"
	@git status -sb 2>/dev/null || true
	@echo ""
	@echo "--- git worktrees ---"
	@git worktree list 2>/dev/null || true
	@echo ""
	@echo "--- adb devices ---"
	@adb devices -l 2>/dev/null || true

doctor: ## Check local build tools, emulator and backend without needing a release account
	@ok()   { printf '  ok    %s\n' "$$1"; }; \
	miss() { printf '  MISS  %s\n' "$$1"; bad=1; }; \
	idle() { printf '  --    %s\n' "$$1"; }; \
	warn() { printf '  !!    %s\n' "$$1"; }; \
	bad=0; echo "Tools"; \
	version=$$(node -v 2>/dev/null) && [[ "$$version" =~ ^v([0-9]+)\. ]] && [ "$${BASH_REMATCH[1]}" -ge 22 ] && ok "node $$version" || miss "node 22+ (found $${version:-none})"; \
	if [ -x "$(JAVA_HOME)/bin/java" ] && "$(JAVA_HOME)/bin/java" -version 2>&1 | grep -q 'version "17'; then ok "java 17 ($(JAVA_HOME))"; else miss "JDK 17 (expected under ~/.jdks/jdk-17*)"; fi; \
	command -v adb >/dev/null 2>&1 && ok "adb ($$(command -v adb))" || miss "adb ($(ANDROID_HOME)/platform-tools)"; \
	[ -x "$(ANDROID_HOME)/emulator/emulator" ] && ok "emulator" || miss "emulator ($(ANDROID_HOME)/emulator)"; \
	[ -d "$(ANDROID_HOME)/platforms/android-37.1" ] && ok "Android SDK platform 37.1" || miss "platforms;android-37.1"; \
	[ -d "$(ANDROID_HOME)/build-tools/36.0.0" ] && ok "Android Build Tools 36.0.0" || miss "build-tools;36.0.0"; \
	[ -d "$(ANDROID_HOME)/ndk/27.1.12297006" ] && ok "NDK 27.1.12297006" || miss "ndk;27.1.12297006"; \
	command -v unzip >/dev/null 2>&1 && ok "unzip" || miss "unzip (APK check)"; \
	"$(ANDROID_HOME)/emulator/emulator" -list-avds 2>/dev/null | grep -qx '$(AVD)' && ok "AVD $(AVD)" || miss "AVD $(AVD)"; \
	command -v maestro >/dev/null 2>&1 && ok "maestro $$(maestro --version 2>/dev/null | tail -1)" || warn "maestro not installed (brew install maestro)"; \
	command -v kotlin-lsp >/dev/null 2>&1 && ok "kotlin-lsp ($$(command -v kotlin-lsp))" || warn "kotlin-lsp not installed (brew install JetBrains/utils/kotlin-lsp)"; \
	echo "Running now"; \
	if adb devices 2>/dev/null | awk 'NR>1 && $$2=="device" {f=1} END {exit !f}'; then \
		ok "an emulator or phone is online"; \
		note=$$($(EMU) keyboard check 2>/dev/null); rc=$$?; \
		if [ $$rc = 0 ]; then ok "$$note"; elif [ $$rc = 1 ]; then warn "$$note"; else idle "$$note"; fi; \
	else idle "no emulator online (make dev)"; fi; \
	code=$$(curl -s -o /dev/null -m 2 -w '%{http_code}' http://127.0.0.1:$(API_PORT)/up 2>/dev/null || true); \
	if [ "$$code" = "200" ]; then ok "Local API answers 200 on :$(API_PORT)/up"; else idle "Local API is not answering on :$(API_PORT)/up (cd $(BACKEND) && make up)"; fi; \
	[ $$bad = 0 ] && echo "All required tools are ready." || { echo "Missing required tools above (MISS)."; exit 1; }

##@ Daily: run the app on the emulator or phone

# The debug APK embeds its API address. An explicit Gradle override still wins.
dev dev-cold up build-debug verify: export ORG_GRADLE_PROJECT_TURLINK_API_BASE_URL ?= http://10.0.2.2:$(API_PORT)/api

dev: ## Boot emulator (if needed), build & install debug APK, and launch TurLink
	@$(EMU) up --build

dev-cold: ## Cold-boot emulator without snapshot, build & install debug APK, and launch
	@$(EMU) up --cold --build

up: ## Ensure emulator and installed app are running (builds only if APK is not installed)
	@$(EMU) up $(UP_ARGS)

down: ## Force-stop TurLink on the emulator (leaves emulator booted)
	@$(EMU) down

emulator-stop: ## Shut down the running Android emulator cleanly
	@$(EMU) quit

phone: ## Build, forward the selected API port over USB, install debug APK on USB phone, and launch
	@ORG_GRADLE_PROJECT_TURLINK_API_BASE_URL="$${ORG_GRADLE_PROJECT_TURLINK_API_BASE_URL:-http://localhost:$(API_PORT)/api}" $(EMU) phone up --build

status: ## Show emulator, app version, focus, and port-forward status
	@$(EMU) status

hosts: ## Map turlink.test -> 10.0.2.2 in the emulator's Chrome
	@$(EMU) hosts

keyboard: ## Enable Mac physical keyboard forwarding for æ, ø, and å (once per AVD)
	@$(EMU) keyboard set $(LAYOUT)

grant-location: ## Grant ACCESS_FINE_LOCATION and ACCESS_COARSE_LOCATION on the emulator
	@$(EMU) perm grant ACCESS_COARSE_LOCATION
	@$(EMU) perm grant ACCESS_FINE_LOCATION

##@ Checks: run `make verify` before every commit

verify: ## Full pre-commit gate: script/i18n/CI checks + ktlint + Android lint + unit tests + debug APK
	node --test scripts/__tests__/*.test.mjs
	./gradlew ktlintCheck lintDebug testDebugUnitTest assembleDebug
	node scripts/check-registers.mjs

check-scripts: ## Run Node tests (4-language parity, CI and pull request rules, Firebase floor parser)
	node --test scripts/__tests__/*.test.mjs

test: ## Run Kotlin JUnit unit tests
	./gradlew testDebugUnitTest

lint: ## Run ktlintCheck and Android lintDebug
	./gradlew ktlintCheck lintDebug

fmt: ## Auto-format Kotlin and Gradle .kts files with ktlintFormat
	./gradlew ktlintFormat

# The offline flows disconnect the app by removing adb reverse. Use localhost on
# both sides so the emulator cannot bypass that forward through 10.0.2.2.
e2e: export API := http://localhost:$(API_PORT)
e2e: export TURLINK_API := http://localhost:$(API_PORT)
e2e: export ORG_GRADLE_PROJECT_TURLINK_API_BASE_URL := http://localhost:$(API_PORT)/api
e2e: ## Run the Maestro flows on the emulator: smoke, the account, the wipe, the recording, following a route, sharing, trimming a trip and finding marked routes (all but the first need the Docker backend)
	@$(EMU) up --build
	@$(EMU) anim off
	maestro test .maestro/smoke.yaml
	maestro test -e API_PORT="$(API_PORT)" .maestro/account.yaml
	maestro test .maestro/remove-everything.yaml
	./scripts/e2e-record.sh
	./scripts/e2e-follow.sh
	./scripts/e2e-sharing.sh
	./scripts/e2e-trim.sh
	./scripts/e2e-routes.sh

e2e-stats: dev ## Check the private calendar and exclusion on a local site with the statistics API
	./scripts/e2e-stats.sh

##@ Build & inspect

build-debug: ## Compile debug APK (arm64-v8a)
	./gradlew :app:assembleDebug

install-debug: build-debug ## Compile and install debug APK on the active device
	@$(EMU) install $(DEBUG_APK)

clean: ## Clean Gradle build outputs
	./gradlew clean

shot: ## Capture PNG screenshot from emulator (prints file path)
	@$(EMU) shot

ui: ## Dump visible UI nodes with tap coordinates and Compose testTags
	@$(EMU) ui

logs: ## Show app logcat. Options: make logs LOG_ARGS="--since 60 --lines 200"
	@$(EMU) logs $(LOG_ARGS)

crash: ## Print last fatal exception or native crash for no.turlink.app
	@$(EMU) crash

anim-off: ## Disable system animations on the emulator (stabilises UI dumps & Maestro)
	@$(EMU) anim off

anim-on: ## Re-enable system animations on the emulator
	@$(EMU) anim on

route-walk: ## Feed synthetic Jotunheimen hike as GPS fixes. SPEED=5 EVERY=2
	@$(EMU) route scripts/routes/walk-jotunheimen-synthetic.txt --speed $(or $(SPEED),5) $(if $(EVERY),--every $(EVERY))

location: ## Set one GPS fix: make location LAT=61.6365 LON=8.3135
	@[ -n "$(LAT)" ] && [ -n "$(LON)" ] || { echo 'Usage: make location LAT=61.6365 LON=8.3135'; exit 1; }
	@$(EMU) location $(LAT) $(LON)

emu: ## Pass any subcommand to scripts/emu.sh: make emu ARGS="tap --id lang-chip-nn"
	@$(EMU) $(ARGS)

##@ Release: ship to Firebase App Tester (maintainers only)

tester: ## Build signed release APK, bump & push versionCode, upload to Firebase testers. NOTES="..." required
	@[ -n "$$NOTES" ] || { echo 'NOTES is required (a few lines in Norwegian for the tester):'; \
		echo '  make tester NOTES="Første testbygg av TurLink for Android."'; exit 1; }
	@echo "This runs ./MakeBuild.sh: it bumps VERSION_CODE in version.properties, COMMITS and PUSHES"
	@echo "that bump on branch $$(git rev-parse --abbrev-ref HEAD), builds a signed release APK against"
	@echo "the configured API, and uploads it to the configured Firebase tester group."
	@read -p "Continue? [y/N] " a; [ "$$a" = y ] || { echo "Aborted."; exit 1; }
	@./MakeBuild.sh $${API:+--api "$$API"} --notes "$$NOTES"

tester-help: ## Show MakeBuild.sh and dist-android.sh documentation
	./MakeBuild.sh --help

##@ end
.SILENT: help

help:
	@B=''; D=''; C=''; Y=''; R=''; \
	if [ -t 1 ]; then B=$$(printf '\033[1m'); D=$$(printf '\033[2m'); C=$$(printf '\033[36m'); Y=$$(printf '\033[33m'); R=$$(printf '\033[0m'); fi; \
	printf '\n%sTurLink Android%s  %s(Kotlin + Jetpack Compose + MapLibre Native, branch %s)%s\n' "$$B" "$$R" "$$D" "$$(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo main)" "$$R"; \
	printf '%sUsage:%s make <target> [VAR=value]\n' "$$B" "$$R"; \
	printf '\n%sShip a phone build to Firebase App Tester%s\n' "$$B" "$$R"; \
	printf '  %smake tester NOTES="..."%s   bumps & pushes version.properties, signs release APK, uploads to Firebase\n' "$$C" "$$R"; \
	printf '\n%sDaily loop%s\n' "$$B" "$$R"; \
	printf '  1. %smake context%s       check workspace, branch, git status, and attached devices\n' "$$C" "$$R"; \
	printf '  2. %smake dev%s           boot $(AVD), build & install debug APK, launch app\n' "$$C" "$$R"; \
	printf '     %smake phone%s         same over USB (adb reverse :$(API_PORT) -> local API)\n' "$$C" "$$R"; \
	printf '  3. %smake verify%s        run all checks before committing (i18n/CI + ktlint + lint + JUnit + build)\n' "$$C" "$$R"; \
	awk -v b="$$B" -v c="$$C" -v r="$$R" 'BEGIN { FS = ":.*## " } \
		/^##@ end/ { exit } \
		/^##@ / { printf "\n%s%s%s\n", b, substr($$0, 5), r; next } \
		/^[a-zA-Z0-9_-]+:.*## / { printf "  %s%-16s%s %s\n", c, $$1, r, $$2 }' $(MAKEFILE_LIST); \
	printf '\n%sSettings%s\n' "$$B" "$$R"; \
	printf '  AVD=%s%s%s  BACKEND=%s%s%s  API_PORT=%s%s%s\n' "$$Y" "$(AVD)" "$$R" "$$Y" "$(BACKEND)" "$$R" "$$Y" "$(API_PORT)" "$$R"; \
	printf '  ANDROID_HOME=%s%s%s\n  JAVA_HOME=%s%s%s\n\n' "$$Y" "$(ANDROID_HOME)" "$$R" "$$Y" "$(JAVA_HOME)" "$$R"
