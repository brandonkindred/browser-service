# Policy: the second region egresses from static IPs too.

mock_provider "google" {}

variables {
  project_id     = "test-project"
  region         = "us-east4"
  network_id     = "projects/test-project/global/networks/test-vpc"
  name           = "test-dr"
  connector_name = "bs-conn-test-dr"
  subnet_cidr    = "10.20.0.0/20"
  connector_cidr = "10.9.0.0/28"
}

run "static_egress" {
  command = plan

  assert {
    condition     = google_compute_router_nat.nat.nat_ip_allocate_option == "MANUAL_ONLY" && length(google_compute_address.nat) == 2
    error_message = "NAT must use two reserved addresses."
  }
}
