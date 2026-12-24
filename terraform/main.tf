locals {
  base_labels = merge(
    {
      app         = "browser-service"
      environment = var.environment
      managed-by  = "terraform"
    },
    var.labels,
  )

  # Prod accepts traffic only through the load balancer; other environments
  # stay directly reachable.
  is_prod      = terraform.workspace == "prod" || var.environment == "prod"
  api_ingress  = local.is_prod ? "internal-and-cloud-load-balancing" : "all"
  allow_public = coalesce(var.browser_service_allow_public, !local.is_prod)

  # The load balancer can't present a Google identity token, so without the
  # allUsers binding Cloud Run's invoker check would 403 everything it forwards.
  # Turn that check off only where ingress already limits callers to the load
  # balancer and the operator hasn't named specific invokers. The API still
  # authenticates every request itself.
  disable_invoker_check = (
    local.api_ingress == "internal-and-cloud-load-balancing" &&
    length(var.lb_domains) > 0 &&
    !local.allow_public &&
    length(var.browser_service_invoker_members) == 0
  )

  cors_env = length(var.browser_service_cors_allowed_origins) == 0 ? {} : {
    CORS_ALLOWED_ORIGINS = join(",", var.browser_service_cors_allowed_origins)
  }

  # Which X-Forwarded-For entry the API records as the client: the load balancer
  # adds one of its own after it.
  audit_env = {
    BROWSERSERVICE_AUDIT_TRUSTED_PROXY_HOPS = length(var.lb_domains) > 0 ? "2" : "1"
  }

  # Lets an older image, redeployed to roll back, start on a database that a
  # newer one has migrated.
  flyway_env = {
    QUARKUS_FLYWAY_IGNORE_FUTURE_MIGRATIONS = "true"
  }

  # Default network names include `environment` so multiple stacks can share a
  # project without collisions. tfvars can still override any of these.
  vpc_name    = coalesce(var.vpc_name, "browser-service-vpc-${var.environment}")
  subnet_name = coalesce(var.subnet_name, "browser-service-subnet-${var.environment}")
  # Serverless VPC Access connector names are capped at 25 chars, so this
  # default uses a short prefix. The `environment` variable is validated at
  # 12 chars, which keeps `bs-conn-<env>` (8 + env) safely under the limit.
  vpc_connector_name = coalesce(var.vpc_connector_name, "bs-conn-${var.environment}")
}

# Enable APIs the stack depends on. Idempotent; safe to leave on.
resource "google_project_service" "required" {
  for_each = toset([
    "compute.googleapis.com",
    "run.googleapis.com",
    "vpcaccess.googleapis.com",
    "sqladmin.googleapis.com",
    "secretmanager.googleapis.com",
    "servicenetworking.googleapis.com",
    "iam.googleapis.com",
    "artifactregistry.googleapis.com",
    "logging.googleapis.com",
    "monitoring.googleapis.com",
    "redis.googleapis.com",
    "pubsub.googleapis.com",
    "bigquery.googleapis.com",
  ])

  project            = var.project_id
  service            = each.value
  disable_on_destroy = false
}

# Two runtime service accounts so least-privilege holds: only the API SA
# needs Secret Manager access for the DB password (granted by the postgres
# module), while Selenium replicas run with a separate identity that has no
# privileged role bindings. If a Selenium container is compromised, DB
# credentials don't come along for free.
resource "google_service_account" "api_runtime" {
  project      = var.project_id
  account_id   = "bs-api-${var.environment}"
  display_name = "Browser Service API runtime (${var.environment})"

  depends_on = [google_project_service.required]
}

resource "google_service_account" "selenium_runtime" {
  project      = var.project_id
  account_id   = "bs-selenium-${var.environment}"
  display_name = "Browser Service Selenium runtime (${var.environment})"

  depends_on = [google_project_service.required]
}

module "vpc" {
  source = "./modules/vpc"

  project_id     = var.project_id
  region         = var.region
  vpc_name       = local.vpc_name
  subnet_name    = local.subnet_name
  connector_name = local.vpc_connector_name
  subnet_cidr    = var.subnet_cidr
  connector_cidr = var.connector_cidr

  nat_ip_keys          = var.nat_ip_keys
  nat_draining_ip_keys = var.nat_draining_ip_keys

  depends_on = [google_project_service.required]
}

module "postgres" {
  source = "./modules/postgres"

  project_id            = var.project_id
  region                = var.region
  environment           = var.environment
  network_id            = module.vpc.network_id
  database_name         = var.postgres_database_name
  database_user         = var.postgres_user
  database_version      = var.postgres_version
  tier                  = var.postgres_tier
  disk_size_gb          = var.postgres_disk_size_gb
  deletion_protection   = var.postgres_deletion_protection
  availability_type     = var.postgres_availability_type
  service_account_email = google_service_account.api_runtime.email
  labels                = local.base_labels
  replica_region        = var.dr_region
  replica_promoted      = var.dr_failover

  # The Cloud SQL instance can't be created until private services access
  # is established on the VPC. Depending on the whole module (rather than
  # threading the service-networking-connection id through a variable)
  # keeps the dependency a real Terraform graph edge.
  depends_on = [module.vpc]
}

# Shared state for the API: session registry and rate-limit buckets.
module "redis" {
  source = "./modules/redis"

  project_id              = var.project_id
  region                  = var.region
  environment             = var.environment
  network_id              = module.vpc.network_id
  service_account_email   = google_service_account.api_runtime.email
  max_active_sessions     = var.redis_max_active_sessions
  rate_limit_bucket_count = var.redis_rate_limit_bucket_count
  labels                  = local.base_labels

  # Needs private services access on the VPC, like Cloud SQL.
  depends_on = [google_project_service.required, module.vpc]
}

# API keys for the W3C WebDriver proxy (/wd/hub) — the endpoint Look-see and
# other RemoteWebDriver clients use. Stored in Secret Manager so the keys never
# appear as plain Cloud Run env vars; only the API runtime SA can read them.
resource "google_secret_manager_secret" "webdriver_api_keys" {
  count = var.webdriver_api_keys != "" ? 1 : 0

  project   = var.project_id
  secret_id = "${var.browser_service_service_name}-${var.environment}-webdriver-api-keys"
  labels    = local.base_labels

  replication {
    auto {}
  }

  depends_on = [google_project_service.required]
}

resource "google_secret_manager_secret_version" "webdriver_api_keys" {
  count = var.webdriver_api_keys != "" ? 1 : 0

  secret      = google_secret_manager_secret.webdriver_api_keys[0].id
  secret_data = var.webdriver_api_keys
}

resource "google_secret_manager_secret_iam_member" "webdriver_api_keys_accessor" {
  count = var.webdriver_api_keys != "" ? 1 : 0

  project   = var.project_id
  secret_id = google_secret_manager_secret.webdriver_api_keys[0].secret_id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${google_service_account.api_runtime.email}"
}

# Every browser request leaves through this proxy, which denies private,
# loopback, link-local and metadata destinations.
module "proxy" {
  source = "./modules/proxy"
  count  = var.enable_egress_proxy ? 1 : 0

  project_id                    = var.project_id
  region                        = var.region
  environment                   = var.environment
  name                          = "bs-proxy-${var.environment}"
  network_id                    = module.vpc.network_id
  subnet_id                     = module.vpc.subnet_id
  client_cidrs                  = [var.connector_cidr]
  browser_service_account_email = google_service_account.selenium_runtime.email
  allowed_domains               = var.egress_allowed_domains
  instance_count                = var.egress_proxy_instance_count
  labels                        = local.base_labels

  # Instances install packages through Cloud NAT at boot.
  depends_on = [google_project_service.required, module.vpc]
}

# Fan out N Selenium standalone-chrome Cloud Run services. Each is the same
# pattern as LookseeIaC/GCP/modules/selenium, just provisioned `count` times
# with a stable per-replica name.
module "selenium" {
  source = "./modules/selenium"
  count  = var.selenium_instance_count

  project_id            = var.project_id
  region                = var.region
  environment           = var.environment
  service_name          = "selenium-chrome-${var.environment}-${format("%02d", count.index)}"
  image                 = var.selenium_image
  service_account_email = google_service_account.selenium_runtime.email
  vpc_connector_name    = module.vpc.vpc_connector_name
  port                  = var.selenium_port
  memory_allocation     = var.selenium_memory_allocation
  cpu_allocation        = var.selenium_cpu_allocation
  min_instances         = var.selenium_min_instances
  max_instances         = var.selenium_max_instances
  ingress               = "internal"
  # Selenium speaks plain HTTP, not GCP id-token auth, so invoker auth would
  # block the Java client. The default `["allUsers"]` paired with
  # ingress=internal keeps the public internet out while letting in-VPC
  # callers reach the service. In orgs that block allUsers via
  # iam.allowedPolicyMemberDomains, set selenium_invoker_members = [].
  invoker_members = var.selenium_invoker_members
  labels          = local.base_labels

  chrome_policy_secret_name    = var.enable_egress_proxy ? module.proxy[0].chrome_policy_secret_name : ""
  chrome_policy_secret_version = var.enable_egress_proxy ? module.proxy[0].chrome_policy_secret_version : ""

  # The secret's IAM grant must exist before a revision mounts it.
  depends_on = [module.proxy]
}

# The API's copy of each replica's token, in the same order as the grid URLs.
resource "google_secret_manager_secret" "selenium_tokens" {
  project   = var.project_id
  secret_id = "browser-service-selenium-tokens-${var.environment}"
  labels    = local.base_labels

  replication {
    auto {}
  }

  depends_on = [google_project_service.required]
}

resource "google_secret_manager_secret_version" "selenium_tokens" {
  secret      = google_secret_manager_secret.selenium_tokens.id
  secret_data = join(",", module.selenium[*].auth_token)
}

resource "google_secret_manager_secret_iam_member" "selenium_tokens_accessor" {
  project   = var.project_id
  secret_id = google_secret_manager_secret.selenium_tokens.secret_id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${google_service_account.api_runtime.email}"
}

# Without a load balancer, LB-only ingress would leave the API unreachable from
# the internet. Fail the plan instead.
resource "terraform_data" "ingress_needs_lb" {
  lifecycle {
    precondition {
      condition     = local.api_ingress == "all" || length(var.lb_domains) > 0
      error_message = "prod restricts the API to load balancer traffic: set lb_domains."
    }
  }
}

# Public entry point. Skipped until lb_domains is set, because a managed
# certificate needs a domain.
module "lb" {
  source = "./modules/lb"
  count  = length(var.lb_domains) > 0 ? 1 : 0

  project_id             = var.project_id
  region                 = var.region
  name                   = "bs-${var.environment}"
  cloud_run_service_name = module.browser_service.service_name
  domains                = var.lb_domains
  blocked_region_codes   = var.lb_blocked_region_codes
  waf_preview            = var.lb_waf_preview

  internal_scanner_ip_ranges = var.lb_internal_scanner_ip_ranges
  dr_region                  = var.dr_region
  dr_service_name            = one(module.dr_browser_service[*].service_name)
  serve_from_dr              = var.dr_failover

  depends_on = [google_project_service.required]
}

module "browser_service" {
  source = "./modules/browser_service"

  project_id            = var.project_id
  region                = var.region
  service_name          = "${var.browser_service_service_name}-${var.environment}"
  image                 = var.browser_service_image
  service_account_email = google_service_account.api_runtime.email
  vpc_connector_name    = module.vpc.vpc_connector_name
  min_instances         = var.browser_service_min_instances
  max_instances         = var.browser_service_max_instances
  memory                = var.browser_service_memory
  cpu                   = var.browser_service_cpu
  ingress               = local.api_ingress
  allow_public          = local.allow_public
  disable_invoker_check = local.disable_invoker_check
  invoker_members       = var.browser_service_invoker_members

  database_url                  = "jdbc:postgresql://${module.postgres.private_ip_address}:5432/${module.postgres.database_name}"
  database_username             = module.postgres.database_user
  database_password_secret_name = module.postgres.password_secret_name

  redis_url                     = module.redis.redis_url
  redis_password_secret_name    = module.redis.auth_secret_name
  redis_password_secret_version = module.redis.auth_secret_version

  selenium_grid_urls             = [for s in module.selenium : s.grid_url]
  selenium_tokens_secret_name    = google_secret_manager_secret.selenium_tokens.secret_id
  selenium_tokens_secret_version = google_secret_manager_secret_version.selenium_tokens.version

  webdriver_api_keys_secret_name    = var.webdriver_api_keys != "" ? google_secret_manager_secret.webdriver_api_keys[0].secret_id : ""
  webdriver_api_keys_secret_version = var.webdriver_api_keys != "" ? google_secret_manager_secret_version.webdriver_api_keys[0].version : ""

  extra_env = merge(local.cors_env, local.audit_env, local.flyway_env)

  binary_authorization = var.enable_binary_authorization

  labels = local.base_labels

  # Make sure secret access IAM is in place before the service tries to read it.
  depends_on = [
    module.postgres,
    module.redis,
    google_secret_manager_secret_iam_member.webdriver_api_keys_accessor,
    google_secret_manager_secret_iam_member.selenium_tokens_accessor,
  ]
}

module "audit" {
  source = "./modules/audit"
  count  = var.enable_session_audit ? 1 : 0

  project_id    = var.project_id
  name          = "bs-${var.environment}"
  location      = var.region
  dataset_id    = var.environment == "prod" ? "audit_logs" : "audit_logs_${replace(var.environment, "-", "_")}"
  service_names = compact([module.browser_service.service_name, one(module.dr_browser_service[*].service_name)])
  labels        = local.base_labels

  depends_on = [google_project_service.required]
}

module "binauth" {
  source = "./modules/binauth"
  count  = var.enable_binary_authorization ? 1 : 0

  project_id        = var.project_id
  region            = var.region
  name              = "bs-release-${var.environment}"
  github_repository = var.github_repository
  enforce           = var.binary_authorization_enforce

  depends_on = [google_project_service.required]
}
