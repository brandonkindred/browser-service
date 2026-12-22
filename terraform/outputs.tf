output "browser_service_url" {
  description = "Cloud Run URL of the browser-service API. In prod, internet traffic to this URL is rejected: use a `lb_domains` name instead."
  value       = module.browser_service.service_url
}

output "browser_service_webdriver_url" {
  description = "W3C WebDriver endpoint (RemoteWebDriver hub URL); in prod use https://<lb domain>/wd/hub instead. Authenticate with HTTP Basic: username = caller subject, password = one of webdriver_api_keys. Feed this to Look-see's browser_service_webdriver_url."
  value       = "${module.browser_service.service_url}/wd/hub"
}

output "lb_ip_address" {
  description = "Load balancer IP to point lb_domains at. Null when no load balancer is created."
  value       = one(module.lb[*].ip_address)
}

output "egress_ip_addresses" {
  description = "Static public IPs that browser traffic leaves from (when the egress proxy is enabled)."
  value       = concat(module.vpc.nat_ip_addresses, flatten(module.dr_network[*].nat_ip_addresses))
}

output "egress_proxy_url" {
  description = "Internal URL of the browser egress proxy. Null when disabled."
  value       = one(module.proxy[*].proxy_url)
}

output "browser_service_name" {
  description = "Cloud Run service name for the browser-service API."
  value       = module.browser_service.service_name
}

output "selenium_grid_urls" {
  description = "Fully qualified Selenium URLs (scheme + host + /wd/hub) injected into SELENIUM_GRID_URLS on the API. Consumed verbatim by the engine."
  value       = [for s in module.selenium : s.grid_url]
}

output "selenium_service_urls" {
  description = "Full Cloud Run URLs of each Selenium replica (for debugging — not what gets fed into the API env var)."
  value       = [for s in module.selenium : s.service_url]
}

output "selenium_service_names" {
  description = "Cloud Run service names for each Selenium replica."
  value       = [for s in module.selenium : s.service_name]
}

output "vpc_network" {
  description = "Name of the VPC the stack runs in."
  value       = module.vpc.network_name
}

output "vpc_connector_name" {
  description = "Serverless VPC Access connector name (used by both the API and Selenium replicas)."
  value       = module.vpc.vpc_connector_name
}

output "postgres_instance" {
  description = "Cloud SQL Postgres instance name."
  value       = module.postgres.instance_name
}

output "postgres_connection_name" {
  description = "Cloud SQL connection name (project:region:instance) for the Auth Proxy."
  value       = module.postgres.connection_name
}

output "postgres_private_ip" {
  description = "Private IP of the Postgres instance (only reachable from inside the VPC)."
  value       = module.postgres.private_ip_address
  sensitive   = true
}

output "postgres_password_secret" {
  description = "Secret Manager secret holding the generated DB password."
  value       = module.postgres.password_secret_name
}

output "api_service_account" {
  description = "Service account email used by the browser-service API Cloud Run revision. Holds Secret Manager access for the DB password."
  value       = google_service_account.api_runtime.email
}

output "selenium_service_account" {
  description = "Service account email used by the Selenium Cloud Run replicas. No privileged role bindings — separate identity from the API for least privilege."
  value       = google_service_account.selenium_runtime.email
}

output "release_ci_variables" {
  description = "GitHub Actions repository variables for the image release job."
  value       = one(module.binauth[*].ci_variables)
}
