terraform {
  required_providers {
    time = {
      source  = "hashicorp/time"
      version = ">= 0.9.0, < 1.0.0"
    }
  }
}

# Rotation happens on the first apply after this expires (RB-012).
resource "time_rotating" "db_password" {
  rotation_days = var.password_rotation_days
}

resource "random_password" "db" {
  keepers = { rotation = time_rotating.db_password.id }

  length  = 32
  special = true
  # Cloud SQL accepts most special chars but exclude ones that complicate
  # JDBC URLs and shell quoting downstream.
  override_special = "-_=+"
}

resource "google_sql_database_instance" "this" {
  name                = "${var.instance_name}-${var.environment}"
  region              = var.region
  database_version    = var.database_version
  project             = var.project_id
  deletion_protection = var.deletion_protection

  settings {
    tier              = var.tier
    disk_size         = var.disk_size_gb
    disk_type         = "PD_SSD"
    disk_autoresize   = true
    availability_type = var.availability_type

    # Cloud SQL has TWO deletion protections. The top-level
    # `deletion_protection` (Terraform-side) only blocks `terraform destroy`;
    # this `deletion_protection_enabled` is the server-side flag that also
    # blocks deletes from gcloud / the Cloud Console. Both follow the same
    # var so prod can't be wiped via either path.
    deletion_protection_enabled = var.deletion_protection

    backup_configuration {
      enabled                        = true
      point_in_time_recovery_enabled = true
      start_time                     = "03:00"

      backup_retention_settings {
        retained_backups = 7
        retention_unit   = "COUNT"
      }
    }

    # Sunday 08:00 UTC (early Sunday morning in the Americas), clear of the
    # backup window that opens at 03:00.
    maintenance_window {
      day          = 7
      hour         = 8
      update_track = "stable"
    }

    ip_configuration {
      ipv4_enabled                                  = false
      private_network                               = var.network_id
      enable_private_path_for_google_cloud_services = true
    }

    # Every connection is logged, so a reconnect after rotation can be seen.
    database_flags {
      name  = "log_connections"
      value = "on"
    }

    user_labels = var.labels
  }
}

# Cross-region replica for disaster recovery. Promoting it (RB-010) turns it into
# a standalone primary with its own backups.
resource "google_sql_database_instance" "replica" {
  count = var.replica_region != "" ? 1 : 0

  name                 = "${var.instance_name}-${var.environment}-dr"
  project              = var.project_id
  region               = var.replica_region
  database_version     = var.database_version
  deletion_protection  = var.deletion_protection
  instance_type        = var.replica_promoted ? "CLOUD_SQL_INSTANCE" : "READ_REPLICA_INSTANCE"
  master_instance_name = var.replica_promoted ? null : google_sql_database_instance.this.name

  settings {
    tier                        = var.tier
    disk_size                   = var.disk_size_gb
    disk_type                   = "PD_SSD"
    disk_autoresize             = true
    availability_type           = var.replica_promoted ? var.availability_type : "ZONAL"
    deletion_protection_enabled = var.deletion_protection

    database_flags {
      name  = "log_connections"
      value = "on"
    }

    dynamic "backup_configuration" {
      for_each = var.replica_promoted ? [1] : []
      content {
        enabled                        = true
        point_in_time_recovery_enabled = true
        start_time                     = "03:00"
      }
    }

    ip_configuration {
      ipv4_enabled                                  = false
      private_network                               = var.network_id
      enable_private_path_for_google_cloud_services = true
    }

    user_labels = var.labels
  }
}

resource "google_sql_database" "app" {
  name     = var.database_name
  instance = google_sql_database_instance.this.name
  project  = var.project_id
}

resource "google_sql_user" "app" {
  name     = var.database_user
  instance = google_sql_database_instance.this.name
  password = random_password.db.result
  project  = var.project_id
}

# A promoted replica no longer receives password changes from the old primary, so
# its copy of the user is managed here. The user already exists (it replicated),
# so the root module imports it.
resource "google_sql_user" "replica" {
  count = var.replica_region != "" && var.replica_promoted ? 1 : 0

  name     = var.database_user
  instance = google_sql_database_instance.replica[0].name
  password = random_password.db.result
  project  = var.project_id
}

# Store the generated password in Secret Manager so the Cloud Run service can
# mount it as an env var without leaking it through Terraform state outputs.
resource "google_secret_manager_secret" "db_password" {
  secret_id = "${var.instance_name}-${var.environment}-db-password"
  project   = var.project_id

  replication {
    auto {}
  }

  labels = var.labels
}

# Versions created before rotation have deletion_policy "DELETE" in state, so
# replacing one would destroy it. Forget it instead: it stays enabled.
removed {
  from = google_secret_manager_secret_version.db_password

  lifecycle {
    destroy = false
  }
}

resource "google_secret_manager_secret_version" "db_password_current" {
  secret      = google_secret_manager_secret.db_password.id
  secret_data = random_password.db.result

  # Earlier versions stay readable, for rollback and for instances still
  # holding one.
  deletion_policy = "ABANDON"

  # The API reads "latest", so publish only once the database accepts it.
  depends_on = [google_sql_user.app, google_sql_user.replica]

  lifecycle {
    create_before_destroy = true
  }
}

resource "google_secret_manager_secret_iam_member" "accessor" {
  secret_id = google_secret_manager_secret.db_password.id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${var.service_account_email}"
  project   = var.project_id
}
