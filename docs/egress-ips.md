# browser-service egress IP addresses

Browsers run by browser-service reach your site from the addresses below. If your site restricts access by IP, allow **all** of them.

| Environment | Region | IP addresses |
|---|---|---|
| Production | `us-central1` | _Not yet published: assigned at the first production deployment_ |
| Production (disaster recovery) | `us-east4` | _Not yet published: assigned when the standby is deployed_ |

We announce changes before retiring an address.

<!-- Operators: fill the table from `terraform output egress_ip_addresses`. The
change procedure is in terraform/README.md, "Static egress IPs". -->
