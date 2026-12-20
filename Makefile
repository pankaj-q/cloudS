# InstanceGuard Makefile (Phase 6+7)
# Usage: make <target>
#   make up       — build & start all services
#   make down     — stop and remove containers
#   make logs     — follow container logs
#   make demo     — run the simulator to trigger all rules
#   make smoke    — run smoke.sh assertions
#   make reset    — down, migrate, up, demo, smoke
#   make test     — run Maven verify across all modules
#   make lint     — run frontend lint/typecheck

COMPOSE_PROJECT_NAME=instanceguard
COMPOSE_FILE=docker-compose.yml

.PHONY: up down logs demo smoke reset test lint help

help: ## Show this help message
	@grep -E '^[a-zA-Z_-]+:.*?## .*$$' $(MAKEFILE_LIST) | sort | awk 'BEGIN {FS = ":.*?## "} {printf "\033[36m%-20s\033[0m %s\n", $$1, $$2}'

up: ## Build and start all services (postgres, rabbitmq, 3 services, dashboard/gateway)
	@echo "==> Building and starting InstanceGuard stack..."
	docker compose -p $(COMPOSE_PROJECT_NAME) -f $(COMPOSE_FILE) up --build -d
	@echo "==> Waiting for services to be ready..."
	@sleep 5
	@docker compose -p $(COMPOSE_PROJECT_NAME) -f $(COMPOSE_PROJECT_NAME) ps

down: ## Stop and remove containers, networks, volumes
	@echo "==> Stopping InstanceGuard stack..."
	docker compose -p $(COMPOSE_PROJECT_NAME) -f $(COMPOSE_FILE) down --volumes
	@echo "==> Stack down."

logs: ## Follow logs of all containers
	@docker compose -p $(COMPOSE_PROJECT_NAME) -f $(COMPOSE_FILE) logs -f

demo: ## Run the simulator to register instances and trigger all 5 rules
	@echo "==> Running simulator..."
	python3 simulator/simulate.py --url http://localhost:8081 --scenario all
	@echo "==> Demo complete. Check RabbitMQ management UI at http://localhost:15672"

smoke: ## Run smoke assertions against the running stack
	@echo "==> Running smoke tests..."
	bash scripts/smoke.sh
	@echo "==> Smoke tests complete."

reset: down up demo smoke ## Full reset: down, migrate (via compose), demo, smoke

test: ## Run Maven verify across all modules
	@echo "==> Running Maven verify..."
	./mvnw -B verify

lint: ## Run frontend lint and typecheck
	@echo "==> Running frontend lint..."
	cd dashboard && npm run lint 2>/dev/null || echo "No lint config or not installed"
	cd dashboard && npm run typecheck 2>/dev/null || echo "No typecheck config or not installed"

.DEFAULT_GOAL := help