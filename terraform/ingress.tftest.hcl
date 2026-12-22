# Prod takes traffic only through the load balancer; dev stays directly
# reachable. Providers are mocked: no GCP credentials.

mock_provider "google" {}
mock_provider "google-beta" {}
mock_provider "random" {}

variables {
  project_id = "test-project"
  lb_domains = ["api.example.com"]
}

run "prod_is_load_balancer_only" {
  command = plan

  variables {
    environment = "prod"
  }

  assert {
    condition     = local.api_ingress == "internal-and-cloud-load-balancing" && !local.allow_public
    error_message = "prod must restrict ingress and drop the allUsers binding."
  }

  assert {
    condition     = local.disable_invoker_check
    error_message = "prod must let load balancer traffic past the invoker check."
  }
}

run "named_invokers_keep_the_iam_check" {
  command = plan

  variables {
    environment                     = "prod"
    browser_service_invoker_members = ["group:callers@example.com"]
  }

  assert {
    condition     = !local.disable_invoker_check
    error_message = "Naming invokers must keep the IAM check."
  }
}

run "dev_is_unchanged" {
  command = plan

  variables {
    environment = "dev"
  }

  assert {
    condition     = local.api_ingress == "all" && local.allow_public && !local.disable_invoker_check
    error_message = "dev must stay publicly reachable."
  }
}

run "prod_without_load_balancer_fails" {
  command = plan

  variables {
    environment = "prod"
    lb_domains  = []
  }

  expect_failures = [terraform_data.ingress_needs_lb]
}
