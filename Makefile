# Teaching Server Management - developer Makefile
#
# Runs the project without depending on the IntelliJ/IDE environment.
# Pins JDK 25 (Temurin) for Maven and loads variables from the root .env
# so the host-run Spring Boot server sees them (Spring does not read .env
# on its own - only Docker Compose does).

# --- Configuration ---------------------------------------------------------

# Resolve a JDK 25 via the macOS java_home helper. Override on the command
# line if needed, e.g.  make run JAVA_HOME=/path/to/jdk-25
JAVA_HOME ?= $(shell /usr/libexec/java_home -v 25 2>/dev/null)

SERVER_DIR := server
CLIENT_DIR := client
ENV_FILE   := .env
MVNW       := ./mvnw

# Export JAVA_HOME to every recipe so mvnw uses JDK 25 instead of the
# default host java (which may be an older version).
export JAVA_HOME

# Load .env for server targets. 'set -a' marks the sourced variables for
# export so the JVM/Spring can resolve ${SPRING_DATASOURCE_URL} etc.
LOAD_ENV = set -a; . "$(abspath $(ENV_FILE))"; set +a

.DEFAULT_GOAL := help

# --- Guards ----------------------------------------------------------------

.PHONY: check-java check-env

check-java:
	@if [ -z "$(JAVA_HOME)" ]; then \
		echo "ERROR: JDK 25 not found via '/usr/libexec/java_home -v 25'."; \
		echo "       Install it (e.g. 'brew install --cask temurin@25') or pass"; \
		echo "       JAVA_HOME=/path/to/jdk-25 on the command line."; \
		exit 1; \
	fi
	@echo "Using JAVA_HOME=$(JAVA_HOME)"

check-env:
	@if [ ! -f "$(ENV_FILE)" ]; then \
		echo "ERROR: $(ENV_FILE) not found. Copy it from the example:"; \
		echo "       cp .env.example .env   # then fill in the values"; \
		exit 1; \
	fi

# --- Server ----------------------------------------------------------------

.PHONY: run compile test package clean

## run: start the Spring Boot server on the host (JDK 25 + .env)
run: check-java check-env
	@echo "Starting server (spring-boot:run)..."
	cd $(SERVER_DIR) && $(LOAD_ENV); $(MVNW) spring-boot:run

## compile: compile the server without running it
compile: check-java
	cd $(SERVER_DIR) && $(MVNW) -q -DskipTests compile

## test: run the server test suite
# Loads .env so the full-context @SpringBootTest (contextLoads) can reach the
# database; the pure unit tests do not need it, but the suite runs as one.
test: check-java check-env
	cd $(SERVER_DIR) && $(LOAD_ENV); $(MVNW) test

## package: build the runnable jar (skips tests)
package: check-java
	cd $(SERVER_DIR) && $(MVNW) -DskipTests package

## clean: remove the server build output
clean: check-java
	cd $(SERVER_DIR) && $(MVNW) clean

# --- Database (local Postgres) ---------------------------------------------

.PHONY: db-init db-seed

## db-init: load the schema into the DB named in .env (SPRING_DATASOURCE_URL)
db-init: check-env
	@$(LOAD_ENV); \
	db=$$(printf '%s' "$$SPRING_DATASOURCE_URL" | sed -E 's#.*/([^/?]+).*#\1#'); \
	echo "Loading schema into database '$$db'..."; \
	psql -d "$$db" -f $(SERVER_DIR)/scripts/init-db.sql

## db-seed: load seed users and courses into the DB named in .env
db-seed: check-env
	@$(LOAD_ENV); \
	db=$$(printf '%s' "$$SPRING_DATASOURCE_URL" | sed -E 's#.*/([^/?]+).*#\1#'); \
	echo "Seeding database '$$db'..."; \
	psql -d "$$db" -f $(SERVER_DIR)/scripts/seed-users.sql; \
	psql -d "$$db" -f $(SERVER_DIR)/scripts/seed-courses.sql

# --- Client (Python TUI) ---------------------------------------------------

.PHONY: client client-install

## client-install: install the Python client dependencies
client-install:
	cd $(CLIENT_DIR) && pip install -r requirements.txt

## client: run the Python admin client
client:
	cd $(CLIENT_DIR) && python3 main.py

# --- Docker (optional full stack) ------------------------------------------

.PHONY: docker-up docker-down

## docker-up: start the full stack (db + server) via Docker Compose
docker-up: check-env
	docker compose up --build

## docker-down: stop and remove the Docker Compose stack
docker-down:
	docker compose down

# --- Help ------------------------------------------------------------------

.PHONY: help

## help: list available targets
help:
	@echo "Teaching Server Management - make targets:"
	@echo
	@grep -E '^## ' $(MAKEFILE_LIST) | sed -E 's/^## /  /' | sort
	@echo
	@echo "Most common:  make run"
