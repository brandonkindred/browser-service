output "state_buckets" {
  description = "State bucket name per environment."
  value = merge(
    { prod = google_storage_bucket.prod.name },
    { for env, bucket in google_storage_bucket.nonprod : env => bucket.name },
  )
}
