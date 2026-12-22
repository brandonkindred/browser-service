# Blocked requests by rule. "preview" counts what a preview rule would have
# blocked, which is what to review before enforcing.

locals {
  waf_outcomes = {
    blocked = { field = "enforcedSecurityPolicy", title = "Blocked requests/s by rule" }
    preview = { field = "previewSecurityPolicy", title = "Would block (preview) requests/s by rule" }
  }

  rule_legend = join("\n", concat(
    ["1000 geo block", "1500 ZAP user agent"],
    [for name, priority in local.injection_rules : "${priority} ${name}"],
    ["2004 methodenforcement-stable", "3000 rate limit, with Authorization", "3100 rate limit, anonymous"],
  ))
}

resource "google_logging_metric" "waf" {
  for_each = local.waf_outcomes

  project = var.project_id
  name    = "${var.name}-waf-${each.key}"
  filter  = "resource.type=\"http_load_balancer\" AND resource.labels.backend_service_name=\"${google_compute_backend_service.api.name}\" AND jsonPayload.${each.value.field}.outcome=\"DENY\""

  metric_descriptor {
    metric_kind = "DELTA"
    value_type  = "INT64"

    labels {
      key        = "rule"
      value_type = "STRING"
    }
  }

  label_extractors = {
    rule = "EXTRACT(jsonPayload.${each.value.field}.priority)"
  }
}

resource "google_monitoring_dashboard" "waf" {
  project = var.project_id

  dashboard_json = jsonencode({
    displayName = "${var.name} WAF"
    gridLayout = {
      columns = 2
      widgets = concat(
        [for key, outcome in local.waf_outcomes : {
          title = outcome.title
          xyChart = {
            dataSets = [{
              plotType = "LINE"
              timeSeriesQuery = {
                timeSeriesFilter = {
                  filter = "metric.type=\"logging.googleapis.com/user/${google_logging_metric.waf[key].name}\""
                  aggregation = {
                    alignmentPeriod    = "300s"
                    perSeriesAligner   = "ALIGN_RATE"
                    crossSeriesReducer = "REDUCE_SUM"
                    groupByFields      = ["metric.label.rule"]
                  }
                }
              }
            }]
          }
        }],
        [{
          title = "Rule priorities"
          text  = { content = local.rule_legend, format = "RAW" }
        }],
      )
    }
  })
}
