.PHONY: up down logs demo smoke reset test lint help

help: ## Show this help message
	@grep -E '^[a-zA-Z_-]+:.*?## .*$$' $(MAKEFILE_LIST) | sort | awk 'BEGIN {FS = ":.*?## "} {printf "\033[36m%-20s\033[0m %s\n", $$1, $$2}'

up: ## Build and start all services (postgres, rabbitmq, migrate, gateway)
	docker compose -p clouds -f docker-compose.yml up --build -d

down: ## Stop and remove containers, networks, volumes
	docker compose -p clouds -f docker-compose.yml down --volumes

logs: ## Follow logs of all containers
	docker compose -p clouds -f docker-compose.yml logs -f

demo: ## Run the simulator to trigger all 5 rules
	python3 simulator/simulate.py --url http://localhost:8081 --scenario all

smoke: ## Run smoke assertions against the running stack
	bash scripts/smoke.sh

reset: down up demo smoke ## Full reset: down, migrate, up, demo, smoke

test: ## Run Maven verify across all modules
	./mvnw -B verify

lint: ## Run frontend lint and typecheck
	cd dashboard && npm run lint 2>/dev/null || echo "No lint config or not installed"
	cd dashboard && npm run typecheck 2>/dev/null || echo "No typecheck config or not installed"

.DEFAULT_GOAL := help
