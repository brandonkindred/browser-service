# Static egress IPs. Providers are mocked: no GCP credentials.

mock_provider "google" {}

variables {
  project_id     = "test-project"
  region         = "us-central1"
  vpc_name       = "test-vpc"
  subnet_cidr    = "10.10.0.0/20"
  connector_name = "bs-conn-test"
}

run "two_static_ips_by_default" {
  command = apply

  assert {
    condition     = length(google_compute_address.nat) == 2 && google_compute_router_nat.nat.nat_ip_allocate_option == "MANUAL_ONLY"
    error_message = "NAT must use at least two reserved addresses."
  }
}

run "draining_ips_stay_reserved" {
  command = apply

  variables {
    nat_ip_keys          = ["c", "d"]
    nat_draining_ip_keys = ["a", "b"]
  }

  assert {
    condition     = length(google_compute_address.nat) == 4
    error_message = "Draining addresses must not be released early."
  }
}

run "one_ip_is_rejected" {
  command = plan

  variables {
    nat_ip_keys = ["a"]
  }

  expect_failures = [var.nat_ip_keys]
}
