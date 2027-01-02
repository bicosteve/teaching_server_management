# =============================================================================
# Teaching Server Management — developer & local-testing Makefile
# =============================================================================
#
# Primary path is Docker-for-everything: `make up` starts Postgres + the server
# with schema and seed data loaded automatically. You only need Docker.
#
# Quick start (first run):
#   make env      # create .env from the example (once)
#   make up       # build + start Postgres and the server
#   make health   # wait until the server answers
#   open http://localhost:8080/login
#   # log in as  admin / password   (also: teacher / password, student / password)
#
# Day to day:
#   make logs     # follow server logs
#   make down     # stop the stack (keeps the DB volume)
#   make reset    # stop + wipe the DB volume + rebuild from scratch
#
# Clients:
#   make client   # interactive admin TUI (Python)
#   make cron-dry # F18 SSH-recovery agent, dry run (no root, no changes)
#
# Tests:
#   make test         # server + client test suites
#   make test-server
#   make test-client
#
# Code documentation (generated):
#   make docs         # Python client (pdoc) + Java server (Javadoc) -> build/docs
#   make docs-client  # needs:  pip install -r client/requirements.txt pdoc
#   make docs-server  # runs Javadoc inside the running server container
#
# Host-run alternative (no Docker server; needs JDK 25 + local Postgres):
#   make run      # mvnw spring-boot:run on the host, reading .env
# -----------------------------------------------------------------------------

# --- Configuration -----------------------------------------------------------

SERVER_DIR  := server
CLIENT_DIR  := client
ENV_FILE    := .env
ENV_EXAMPLE := .env.example
COMPOSE     := docker compose
MVNW        := ./mvnw

# JDK 25 for the host-run (`make run`) and host test path. Override with
# JAVA_HOME=/path/to/jdk-25 on the command line if auto-detection fails.
JAVA_HOME ?= $(shell /usr/libexec/java_home -v 25 2>/dev/null)
export JAVA_HOME

# Source .env into host recipes (host-run server, host tests, psql helpers).
# `set -a` exports the sourced vars so the JVM/psql can resolve them.
LOAD_ENV = set -a; . "$(abspath $(ENV_FILE))"; set +a

# Base URL the clients and health check talk to.
BASE_URL ?= http://localhost:8080

.DEFAULT_GOAL := help

# --- Guards ------------------------------------------------------------------

.PHONY: check-env check-docker check-java

check-env:
	@if [ ! -f "$(ENV_FILE)" ]; then \
	  echo "ERROR: $(ENV_FILE) not found. Create it with:  make env"; \
	  exit 1; \
	fi

check-docker:
	@command -v docker >/dev/null 2>&1 || { \
	  echo "ERROR: docker not found. Install Docker Desktop and start it."; exit 1; }
	@docker info >/dev/null 2>&1 || { \
	  echo "ERROR: Docker daemon not running. Start Docker Desktop and retry."; exit 1; }

check-java:
	@if [ -z "$(JAVA_HOME)" ]; then \
	  echo "ERROR: JDK 25 not found via '/usr/libexec/java_home -v 25'."; \
	  echo "       Install it (brew install --cask temurin@25) or pass"; \
	  echo "       JAVA_HOME=/path/to/jdk-25 on the command line."; \
	  exit 1; \
	fi
	@echo "Using JAVA_HOME=$(JAVA_HOME)"

# --- Environment -------------------------------------------------------------

.PHONY: env

## env: create .env from .env.example (if missing)
env:
	@if [ -f "$(ENV_FILE)" ]; then \
	  echo "$(ENV_FILE) already exists — leaving it untouched."; \
	else \
	  cp "$(ENV_EXAMPLE)" "$(ENV_FILE)"; \
	  echo "Created $(ENV_FILE) from $(ENV_EXAMPLE)."; \
	  echo "NOTE: fill in / review the values before 'make up'."; \
	fi

# --- Full stack (Docker) -----------------------------------------------------

.PHONY: up up-build down stop logs ps reset restart

## up: build + start the full stack (Postgres + server) in the background
up: check-docker check-env
	$(COMPOSE) up --build -d
	@echo
	@echo "Stack starting. Watch logs with 'make logs', or wait with 'make health'."
	@echo "Then open $(BASE_URL)/login  (admin / password)."

## up-fg: start the stack in the foreground (Ctrl-C to stop)
up-fg: check-docker check-env
	$(COMPOSE) up --build

## down: stop and remove the stack (KEEPS the database volume)
down: check-docker
	$(COMPOSE) down

## stop: stop containers without removing them
stop: check-docker
	$(COMPOSE) stop

## restart: restart just the server container
restart: check-docker
	$(COMPOSE) restart server

## reset: stop, DELETE the DB volume, and rebuild from a clean slate
reset: check-docker
	$(COMPOSE) down -v
	$(COMPOSE) up --build -d
	@echo "Fresh stack started (schema + seed reloaded)."

## logs: follow the server logs
logs: check-docker
	$(COMPOSE) logs -f server

## logs-db: follow the database logs
logs-db: check-docker
	$(COMPOSE) logs -f db

## ps: show stack status
ps: check-docker
	$(COMPOSE) ps

# --- Health / readiness ------------------------------------------------------

.PHONY: health

## health: poll the server until the login page responds (up to ~90s)
health:
	@echo "Waiting for $(BASE_URL)/login ..."
	@for i in $$(seq 1 45); do \
	  code=$$(curl -s -o /dev/null -w '%{http_code}' "$(BASE_URL)/login" 2>/dev/null || echo 000); \
	  if [ "$$code" = "200" ]; then echo "Server is up (HTTP 200)."; exit 0; fi; \
	  printf '.'; sleep 2; \
	done; \
	echo; echo "Server did not become ready in time. Check 'make logs'."; exit 1

# --- Database (dockerized Postgres) ------------------------------------------
# In dev MODE the server entrypoint runs seed-users.sh + seed-courses.sh for
# you, and compose loads init-db.sql on first boot. These targets are for
# re-seeding or inspecting a running stack by hand.

.PHONY: db-shell db-seed db-reset-seed

## db-shell: open a psql shell inside the running db container
db-shell: check-docker check-env
	@$(LOAD_ENV); $(COMPOSE) exec db psql -U "$$POSTGRES_USER" -d "$$POSTGRES_DB"

## db-seed: (re)load the seed users + courses into the running db container
db-seed: check-docker check-env
	@$(LOAD_ENV); \
	$(COMPOSE) exec -T db psql -U "$$POSTGRES_USER" -d "$$POSTGRES_DB" < $(SERVER_DIR)/scripts/seed-users.sql; \
	$(COMPOSE) exec -T db psql -U "$$POSTGRES_USER" -d "$$POSTGRES_DB" < $(SERVER_DIR)/scripts/seed-courses.sql; \
	echo "Seed users + courses loaded."

# --- Clients -----------------------------------------------------------------

.PHONY: venv client dev sim cron-help cron-run

## venv: create the client virtualenv and install dependencies
venv:
	cd $(CLIENT_DIR) && python3 -m venv .venv && \
	  . .venv/bin/activate && pip install -q -r requirements.txt && \
	  echo "Client venv ready: $(CLIENT_DIR)/.venv"

## client: run the interactive admin TUI (needs the server up)
client:
	cd $(CLIENT_DIR) && \
	  { [ -d .venv ] && . .venv/bin/activate || true; } && \
	  python3 main.py --base-url $(BASE_URL)

## dev: ONE command — bring up the stack and auto-drain the approval queue
# Starts Postgres + server, waits for health, then runs the SIMULATED agent in
# the foreground: it completes APPROVED operations (teams, students, courses,
# folders, firewall) so the UI shows them as provisioned WITHOUT any real OS
# changes. Ctrl-C stops just the agent; the stack keeps running (make down).
# Destructive ops are skipped unless: make sim SIM_ARGS=--all
dev: up health sim

## sim: run the simulated draining agent only (needs the stack up)
# Pass flags via SIM_ARGS, e.g.: make sim SIM_ARGS="--all --interval 2"
sim:
	cd $(CLIENT_DIR) && \
	 { [ -d .venv ] && . .venv/bin/activate || true; } && \
	 python3 sim_agent.py --base-url $(BASE_URL) $(SIM_ARGS)

## cron-help: show the F18 SSH-recovery agent usage (no root, no changes)
cron-help:
	cd $(CLIENT_DIR) && \
	  { [ -d .venv ] && . .venv/bin/activate || true; } && \
	  python3 ssh_recovery_cron.py --help

## cron-run: run one F18 recovery tick using CONFIG=/path/to/agent.conf
# Reads faillock (needs root on a real host) and talks to the server. Provide a
# config file with base_url/username/password; see client/README.md.
cron-run:
	@[ -n "$(CONFIG)" ] || { echo "Usage: make cron-run CONFIG=/path/to/agent.conf"; exit 1; }
	cd $(CLIENT_DIR) && \
	  { [ -d .venv ] && . .venv/bin/activate || true; } && \
	  python3 ssh_recovery_cron.py --config "$(CONFIG)"

# --- Tests -------------------------------------------------------------------

.PHONY: test test-server test-client

## test: run both the server and client test suites
test: test-server test-client

## test-server: run the server test suite (host JDK 25 + .env)
test-server: check-java check-env
	cd $(SERVER_DIR) && $(LOAD_ENV); $(MVNW) test

## test-client: run the client test suite (pytest in the client venv)
test-client:
	cd $(CLIENT_DIR) && \
	  { [ -d .venv ] && . .venv/bin/activate || true; } && \
	  python3 -m pytest -q

# --- Host-run server (no Docker; JDK 25 + local Postgres) ---------------------

.PHONY: run compile package clean

## run: start the server on the host via mvnw (reads .env, needs JDK 25)
run: check-java check-env
	@echo "Starting server (spring-boot:run) on the host..."
	cd $(SERVER_DIR) && $(LOAD_ENV); $(MVNW) spring-boot:run

## compile: compile the server without running it
compile: check-java
	cd $(SERVER_DIR) && $(MVNW) -q -DskipTests compile

## package: build the runnable jar (skips tests)
package: check-java
	cd $(SERVER_DIR) && $(MVNW) -DskipTests package

## clean: remove the server build output
clean: check-java
	cd $(SERVER_DIR) && $(MVNW) clean

# --- Help --------------------------------------------------------------------

.PHONY: help

## help: list available targets
help:
	@echo "Teaching Server Management — make targets:"
	@echo
	@grep -E '^## ' $(MAKEFILE_LIST) | sed -E 's/^## /  /' | sort
	@echo
	@echo "First run:   make env && make up && make health   then open $(BASE_URL)/login"
	@echo "Log in as:   admin / password   (also teacher / password, student / password)"

# --- Code documentation ------------------------------------------------------

.PHONY: docs docs-client docs-server

DOCS_DIR := build/docs

## docs: generate the code documentation (Python client + Java server) into build/docs
docs: docs-client docs-server
	@echo
	@echo "Documentation written to $(DOCS_DIR)/client/index.html and $(DOCS_DIR)/server/index.html"

## docs-client: API documentation of the Python client (pdoc) into build/docs/client
docs-client:
	@command -v pdoc >/dev/null 2>&1 || { \
	  echo "ERROR: pdoc not found. Install it with:  pip install -r $(CLIENT_DIR)/requirements.txt pdoc"; exit 1; }
	rm -rf $(DOCS_DIR)/client
	cd $(CLIENT_DIR) && PYTHONPATH=. pdoc -o ../$(DOCS_DIR)/client --no-show-source config api operations ui \
	  $$(find config api operations ui -name '*.py' ! -name '__init__.py' | sed 's#/#.#g; s#\.py$$##' | sort)

## docs-server: Javadoc of the Java server into build/docs/server (needs the running stack: make up)
docs-server: check-docker check-env
	$(COMPOSE) exec -T server sh -c './mvnw -B -q dependency:build-classpath -Dmdep.outputFile=/tmp/classpath.txt \
	  && rm -rf target/javadoc \
	  && javadoc -quiet -Xdoclint:none -encoding UTF-8 -d target/javadoc -cp "$$(cat /tmp/classpath.txt)" \
	       -sourcepath src/main/java -subpackages cz.fit.tsm \
	       -windowtitle "Teaching Server Management" -doctitle "Teaching Server Management: server"'
	rm -rf $(DOCS_DIR)/server $(DOCS_DIR)/javadoc
	mkdir -p $(DOCS_DIR)
	$(COMPOSE) exec -T server tar -C target -cf - javadoc | tar -C $(DOCS_DIR) -xf -
	mv $(DOCS_DIR)/javadoc $(DOCS_DIR)/server
