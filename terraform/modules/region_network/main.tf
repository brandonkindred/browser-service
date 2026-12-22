# The regional half of the network: what a second region needs on top of the
# global VPC created by modules/vpc.

resource "google_compute_subnetwork" "subnet" {
  name                     = "${var.name}-subnet"
  project                  = var.project_id
  region                   = var.region
  network                  = var.network_id
  ip_cidr_range            = var.subnet_cidr
  private_ip_google_access = true
}

# A named subnet, because Cloud NAT can't see a connector's hidden one.
resource "google_compute_subnetwork" "connector" {
  name                     = "${var.connector_name}-subnet"
  project                  = var.project_id
  region                   = var.region
  network                  = var.network_id
  ip_cidr_range            = var.connector_cidr
  private_ip_google_access = true
}

resource "google_vpc_access_connector" "connector" {
  name          = var.connector_name
  project       = var.project_id
  region        = var.region
  min_instances = 2
  max_instances = 3
  machine_type  = "e2-micro"

  subnet {
    name = google_compute_subnetwork.connector.name
  }
}

resource "google_compute_router" "router" {
  name    = "${var.name}-router"
  project = var.project_id
  region  = var.region
  network = var.network_id
}

resource "google_compute_address" "nat" {
  for_each = toset(var.nat_ip_keys)

  name         = "${var.name}-nat-${each.key}"
  project      = var.project_id
  region       = var.region
  address_type = "EXTERNAL"
}

resource "google_compute_router_nat" "nat" {
  name                               = "${var.name}-nat"
  project                            = var.project_id
  region                             = var.region
  router                             = google_compute_router.router.name
  nat_ip_allocate_option             = "MANUAL_ONLY"
  nat_ips                            = [for k in var.nat_ip_keys : google_compute_address.nat[k].self_link]
  source_subnetwork_ip_ranges_to_nat = "LIST_OF_SUBNETWORKS"

  # Only this module's subnets; the primary NAT covers its own region.
  dynamic "subnetwork" {
    for_each = [google_compute_subnetwork.subnet.id, google_compute_subnetwork.connector.id]
    content {
      name                    = subnetwork.value
      source_ip_ranges_to_nat = ["ALL_IP_RANGES"]
    }
  }

  enable_dynamic_port_allocation      = true
  enable_endpoint_independent_mapping = false
  min_ports_per_vm                    = 1024
  max_ports_per_vm                    = 32768
}
