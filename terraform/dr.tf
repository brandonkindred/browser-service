# Warm standby in a second region. Created only when dr_region is set; see
# docs/runbooks/RB-010-regional-failover.md.

locals {
  dr_enabled = var.dr_region != ""
  dr_count   = local.dr_enabled ? 1 : 0
  dr_env     = "${var.environment}-dr"
}

module "dr_network" {
  source = "./modules/region_network"
  count  = local.dr_count

  project_id     = var.project_id
  region         = var.dr_region
  network_id     = module.vpc.network_id
  name           = "${local.vpc_name}-dr"
  connector_name = "bs-conn-${local.dr_env}"
  subnet_cidr    = var.dr_subnet_cidr
  connector_cidr = var.dr_connector_cidr
}

# Separate and empty: what it holds is ephemeral, so nothing is replicated.
module "dr_redis" {
  source = "./modules/redis"
  count  = local.dr_count

  project_id              = var.project_id
  region                  = var.dr_region
  environment             = local.dr_env
  network_id              = module.vpc.network_id
  service_account_email   = google_service_account.api_runtime.email
  max_active_sessions     = var.redis_max_active_sessions
  rate_limit_bucket_count = var.redis_rate_limit_bucket_count
  labels                  = local.base_labels

  depends_on = [google_project_service.required, module.vpc]
}

module "dr_proxy" {
  source = "./modules/proxy"
  count  = local.dr_enabled && var.enable_egress_proxy ? 1 : 0

  project_id                    = var.project_id
  region                        = var.dr_region
  environment                   = local.dr_env
  name                          = "bs-proxy-${local.dr_env}"
  network_id                    = module.vpc.network_id
  subnet_id                     = module.dr_network[0].subnet_id
  client_cidrs                  = [var.dr_connector_cidr]
  browser_service_account_email = google_service_account.selenium_runtime.email
  allowed_domains               = var.egress_allowed_domains
  instance_count                = var.egress_proxy_instance_count
  labels                        = local.base_labels

  depends_on = [google_project_service.required, module.dr_network]
}

module "dr_selenium" {
  source = "./modules/selenium"
  count  = local.dr_enabled ? var.selenium_instance_count : 0

  project_id            = var.project_id
  region                = var.dr_region
  environment           = var.environment
  service_name          = "selenium-chrome-${local.dr_env}-${format("%02d", count.index)}"
  image                 = var.selenium_image
  service_account_email = google_service_account.selenium_runtime.email
  vpc_connector_name    = module.dr_network[0].vpc_connector_name
  port                  = var.selenium_port
  memory_allocation     = var.selenium_memory_allocation
  cpu_allocation        = var.selenium_cpu_allocation
  min_instances         = var.dr_selenium_min_instances
  max_instances         = var.selenium_max_instances
  ingress               = "internal"
  invoker_members       = var.selenium_invoker_members
  labels                = local.base_labels

  chrome_policy_secret_name    = var.enable_egress_proxy ? module.dr_proxy[0].chrome_policy_secret_name : ""
  chrome_policy_secret_version = var.enable_egress_proxy ? module.dr_proxy[0].chrome_policy_secret_version : ""

  depends_on = [module.dr_proxy]
}

resource "google_secret_manager_secret" "dr_selenium_tokens" {
  count = local.dr_count

  project   = var.project_id
  secret_id = "browser-service-selenium-tokens-${local.dr_env}"
  labels    = local.base_labels

  replication {
    auto {}
  }

  depends_on = [google_project_service.required]
}

resource "google_secret_manager_secret_version" "dr_selenium_tokens" {
  count = local.dr_count

  secret      = google_secret_manager_secret.dr_selenium_tokens[0].id
  secret_data = join(",", module.dr_selenium[*].auth_token)
}

resource "google_secret_manager_secret_iam_member" "dr_selenium_tokens_accessor" {
  count = local.dr_count

  project   = var.project_id
  secret_id = google_secret_manager_secret.dr_selenium_tokens[0].secret_id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${google_service_account.api_runtime.email}"
}

module "dr_browser_service" {
  source = "./modules/browser_service"
  count  = local.dr_count

  project_id            = var.project_id
  region                = var.dr_region
  service_name          = "${var.browser_service_service_name}-${var.environment}"
  image                 = var.browser_service_image
  service_account_email = google_service_account.api_runtime.email
  vpc_connector_name    = module.dr_network[0].vpc_connector_name
  min_instances         = var.browser_service_min_instances
  max_instances         = var.browser_service_max_instances
  memory                = var.browser_service_memory
  cpu                   = var.browser_service_cpu
  ingress               = local.api_ingress
  allow_public          = local.allow_public
  disable_invoker_check = local.disable_invoker_check
  invoker_members       = var.browser_service_invoker_members

  database_url                  = "jdbc:postgresql://${module.postgres.replica_private_ip_address}:5432/${module.postgres.database_name}"
  database_username             = module.postgres.database_user
  database_password_secret_name = module.postgres.password_secret_name

  redis_url                     = module.dr_redis[0].redis_url
  redis_password_secret_name    = module.dr_redis[0].auth_secret_name
  redis_password_secret_version = module.dr_redis[0].auth_secret_version

  selenium_grid_urls             = [for s in module.dr_selenium : s.grid_url]
  selenium_tokens_secret_name    = google_secret_manager_secret.dr_selenium_tokens[0].secret_id
  selenium_tokens_secret_version = google_secret_manager_secret_version.dr_selenium_tokens[0].version

  webdriver_api_keys_secret_name    = var.webdriver_api_keys != "" ? google_secret_manager_secret.webdriver_api_keys[0].secret_id : ""
  webdriver_api_keys_secret_version = var.webdriver_api_keys != "" ? google_secret_manager_secret_version.webdriver_api_keys[0].version : ""

  # Until failover the database is read-only, so the API must not write at
  # startup. Its schema can also trail the image until the primary has migrated
  # and replicated, which must not fail startup.
  extra_env = merge(
    local.cors_env,
    local.audit_env,
    local.flyway_env,
    {
      BROWSERSERVICE_STANDBY          = tostring(!var.dr_failover)
      QUARKUS_FLYWAY_MIGRATE_AT_START = tostring(var.dr_failover)

      QUARKUS_HIBERNATE_ORM_DATABASE_GENERATION = var.dr_failover ? "validate" : "none"
    },
  )

  binary_authorization = var.enable_binary_authorization

  labels = local.base_labels

  depends_on = [
    module.postgres,
    module.dr_redis,
    google_secret_manager_secret_iam_member.webdriver_api_keys_accessor,
    google_secret_manager_secret_iam_member.dr_selenium_tokens_accessor,
  ]
}

# After promotion, adopt the database user that replication already created.
import {
  for_each = var.dr_failover ? toset(["replica"]) : toset([])
  to       = module.postgres.google_sql_user.replica[0]
  id       = "${var.project_id}/browser-service-pg-${var.environment}-dr/${var.postgres_user}"
}
