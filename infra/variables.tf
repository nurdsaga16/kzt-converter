variable "image" {
  description = "The container image my service runs, tagged with a full commit SHA"
  type        = string
  default     = "ghcr.io/nurdsaga16/kzt-converter:8435d0b397dde3830108a924bb105d65e060fae5"
}

variable "internal_port" {
  description = "The port my service listens on inside the container - the contract's PORT"
  type        = number
  default     = 8080
}

variable "host_port" {
  description = "The port on my laptop: http://localhost:<host_port>/healthz"
  type        = number
  default     = 8080
}

variable "restart_policy" {
  description = "What Docker does when my service exits: no, on-failure, always or unless-stopped"
  type        = string
  default     = "no"
}
